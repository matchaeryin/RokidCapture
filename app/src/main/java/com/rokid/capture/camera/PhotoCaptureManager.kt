package com.rokid.capture.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.util.Log
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.rokid.capture.storage.BareMediaStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.coroutines.resume

/**
 * CameraX 视频流抓帧管理器：稳定 4fps（基于 ImageAnalysis）。
 *
 * 为何不用 ImageCapture：takePicture 每次触发完整曝光 + MAXIMIZE_QUALITY 多帧合成，
 * 单次约 1.3s，实测仅 0.65fps，远低于 4fps 目标。
 *
 * 本实现改为从持续视频流抓帧：
 * - ImageAnalysis + STRATEGY_KEEP_ONLY_LATEST：从视频流取最新帧，处理不过来自动丢弃
 * - 时间戳节流：每 250ms 才真正编码一帧（精确 4fps，不依赖回调频率）
 * - YUV_420_888 → JPEG：用 Android 原生 YuvImage 编码，质量 80
 * - setTargetFrameRate(8)：限制传感器帧率（默认 30fps），满足 4fps 抓取余量同时省电
 *
 * @param frameIntervalMs 抓帧间隔，默认 250ms = 4fps
 */
class PhotoCaptureManager(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val storage: BareMediaStorage,
    private val scope: CoroutineScope,
    private val frameIntervalMs: Long = 250L
) {
    companion object {
        private const val TAG = "PhotoCapture"
        /** 传感器目标帧率：4fps 抓取 ×2 余量，避免过度采样省电 */
        private const val SENSOR_TARGET_FPS = 8
        /** JPEG 编码质量（80 兼顾画质与体积/速度） */
        private const val JPEG_QUALITY = 80
    }

    private val _frameCount = MutableStateFlow(0)
    val frameCount: StateFlow<Int> = _frameCount

    private var imageAnalysis: ImageAnalysis? = null
    private var cameraProvider: ProcessCameraProvider? = null

    /** 上次抓帧时间戳，用于节流 */
    @Volatile
    private var lastCaptureNs: Long = 0L

    /** 绑定 CameraX（异步）。须在采集开始前调用一次。 */
    @OptIn(ExperimentalCamera2Interop::class)
    suspend fun bind(): Boolean = suspendCancellableCoroutine { cont ->
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            try {
                val provider = future.get()
                provider.unbindAll()

                val builder = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setTargetResolution(android.util.Size(720, 1280)) // 720P 足够 AI 视觉理解

                // 限制传感器帧率省电（Camera2Interop 扩展）
                Camera2Interop.Extender(builder).setCaptureRequestOption(
                    android.hardware.camera2.CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
                    android.util.Range(SENSOR_TARGET_FPS, SENSOR_TARGET_FPS)
                )

                val analysis = builder.build()
                analysis.setAnalyzer(ContextCompat.getMainExecutor(context), ::onAnalyzeFrame)

                provider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    analysis
                )
                cameraProvider = provider
                imageAnalysis = analysis
                Log.d(TAG, "camera bound (ImageAnalysis, targetFps=$SENSOR_TARGET_FPS)")
                if (cont.isActive) cont.resume(true)
            } catch (e: Exception) {
                Log.e(TAG, "bind failed", e)
                if (cont.isActive) cont.resume(false)
            }
        }, ContextCompat.getMainExecutor(context))
    }

    /** 启动采集（重置计数与节流时间戳） */
    fun startLoop() {
        _frameCount.value = 0
        lastCaptureNs = 0L
    }

    /** 每帧回调：基于时间戳节流到 4fps，命中的帧异步编码落盘 */
    @SuppressLint("UnsafeOptInUsageError")
    private fun onAnalyzeFrame(image: ImageProxy) {
        try {
            val now = System.nanoTime()
            if (now - lastCaptureNs >= frameIntervalMs * 1_000_000L) {
                lastCaptureNs = now
                val idx = _frameCount.value + 1
                val target = storage.nextImageFile(idx)
                // 关键：必须在 image.close() 前同步拷贝 buffer，否则异步协程读到的是已释放的 buffer
                val width = image.width
                val height = image.height
                val yBuf = image.planes[0].buffer
                val uBuf = image.planes[1].buffer
                val vBuf = image.planes[2].buffer
                val yBytes = ByteArray(yBuf.remaining()).also { yBuf.get(it) }
                val uBytes = ByteArray(uBuf.remaining()).also { uBuf.get(it) }
                val vBytes = ByteArray(vBuf.remaining()).also { vBuf.get(it) }
                // buffer 已拷贝，异步做 JPEG 编码 + 落盘（不阻塞相机管线）
                scope.launch(Dispatchers.IO) {
                    val ok = encodeAndSave(yBytes, uBytes, vBytes, width, height, target)
                    if (ok) _frameCount.value = idx
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "analyze frame failed", e)
        } finally {
            image.close()
        }
    }

    /** YUV_420_888 → JPEG 编码并写入文件（buffer 已在 analyzer 线程同步拷贝，此处可安全异步处理） */
    private fun encodeAndSave(
        yBytes: ByteArray, uBytes: ByteArray, vBytes: ByteArray,
        width: Int, height: Int, target: File
    ): Boolean {
        return try {
            // 组装 NV21：Y 全量 + VU 交错
            val ySize = yBytes.size
            val uvSize = minOf(uBytes.size, vBytes.size)
            val nv21 = ByteArray(ySize + uvSize * 2)
            System.arraycopy(yBytes, 0, nv21, 0, ySize)
            var pos = ySize
            var ui = 0
            var vi = 0
            // NV21 要求 VU 交错：V 在前，U 在后（CameraX planes[2]=V，planes[1]=U）
            while (ui < uvSize && vi < uvSize) {
                nv21[pos++] = vBytes[vi++]   // V
                nv21[pos++] = uBytes[ui++]   // U
            }
            val yuvImage = YuvImage(nv21, ImageFormat.NV21, width, height, null)
            val out = ByteArrayOutputStream()
            yuvImage.compressToJpeg(Rect(0, 0, width, height), JPEG_QUALITY, out)
            FileOutputStream(target).use { it.write(out.toByteArray()) }
            Log.d(TAG, "saved frame ${target.name} ${width}x${height} ${out.size()}B")
            true
        } catch (e: Exception) {
            Log.e(TAG, "encode failed", e)
            false
        }
    }

    fun stopLoop() {
        // ImageAnalysis 无独立循环任务，标记重置即可（实际停止由 unbind 负责）
        lastCaptureNs = 0L
    }

    /** 解绑相机，释放 */
    fun unbind() {
        cameraProvider?.unbindAll()
        cameraProvider = null
        imageAnalysis = null
    }
}
