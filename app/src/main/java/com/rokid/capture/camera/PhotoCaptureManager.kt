package com.rokid.capture.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.rokid.capture.app.CONSTANT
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
 * - OUTPUT_IMAGE_FORMAT_RGBA_8888：直接输出 RGBA，用 Bitmap.compress 转 JPEG
 *   （避免 YUV→NV21 的 rowStride/pixelStride 处理错误导致黑白图像）
 * - 时间戳节流：每 250ms 才真正编码一帧（精确 4fps，不依赖回调频率）
 * - setTargetFrameRate(6)：限制传感器帧率省电（6fps 留 50% 余量给 4fps 抓帧）
 * - 分辨率 480×640：匹配眼镜屏原生分辨率，sensor+ISP+JPEG 编码三处同步省电
 * - JPEG 质量 70：编码字节数减少约 12%，对 AI 视觉理解影响极小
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
        private const val SENSOR_TARGET_FPS = 6
        private const val JPEG_QUALITY = 70
    }

    private val _frameCount = MutableStateFlow(0)
    val frameCount: StateFlow<Int> = _frameCount

    private var imageAnalysis: ImageAnalysis? = null
    private var cameraProvider: ProcessCameraProvider? = null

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
                    .setTargetResolution(android.util.Size(CONSTANT.SCREEN_WIDTH_PX, CONSTANT.SCREEN_HEIGHT_PX))
                    // 关键：直接输出 RGBA_8888 而非默认 YUV_420_888，
                    // 用 Bitmap.compress 转 JPEG，彻底避免 YUV stride 处理错误（黑白图）
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)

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
                Log.d(TAG, "camera bound (RGBA_8888, targetFps=$SENSOR_TARGET_FPS)")
                if (cont.isActive) cont.resume(true)
            } catch (e: Exception) {
                Log.e(TAG, "bind failed", e)
                if (cont.isActive) cont.resume(false)
            }
        }, ContextCompat.getMainExecutor(context))
    }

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
                // image.imageInfo.timestamp 与 SystemClock.elapsedRealtime 同源（开机以来纳秒），
                // 换算为墙上时钟采集时刻，作为文件名时间戳（HHmmssSSS）
                val captureTimeMs = System.currentTimeMillis() -
                    SystemClock.elapsedRealtime() + image.imageInfo.timestamp / 1_000_000L
                val target = storage.nextImageFile(captureTimeMs)

                val width = image.width
                val height = image.height
                val plane = image.planes[0]
                val rowStride = plane.rowStride
                val buffer = plane.buffer

                // 同步拷贝像素数据（必须在 image.close() 前完成）
                val pixelBytes: ByteArray
                val bytesPerPixel = 4 // RGBA_8888
                if (rowStride == width * bytesPerPixel) {
                    // 无 padding，直接拷贝
                    pixelBytes = ByteArray(buffer.remaining())
                    buffer.get(pixelBytes)
                } else {
                    // 有 padding，逐行拷贝去除行尾多余字节
                    pixelBytes = ByteArray(width * height * bytesPerPixel)
                    val rowBytes = width * bytesPerPixel
                    for (row in 0 until height) {
                        buffer.position(row * rowStride)
                        buffer.get(pixelBytes, row * rowBytes, rowBytes)
                    }
                }

                scope.launch(Dispatchers.IO) {
                    val ok = encodeAndSave(pixelBytes, width, height, target)
                    if (ok) _frameCount.value = idx
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "analyze frame failed", e)
        } finally {
            image.close()
        }
    }

    /** RGBA 像素 → Bitmap → JPEG 编码并写入文件 */
    private fun encodeAndSave(
        pixelBytes: ByteArray, width: Int, height: Int, target: File
    ): Boolean {
        return try {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            bitmap.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(pixelBytes))
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            bitmap.recycle()
            FileOutputStream(target).use { it.write(out.toByteArray()) }
            Log.d(TAG, "saved frame ${target.name} ${width}x${height} ${out.size()}B")
            true
        } catch (e: Exception) {
            Log.e(TAG, "encode failed", e)
            false
        }
    }

    fun stopLoop() {
        lastCaptureNs = 0L
    }

    fun unbind() {
        cameraProvider?.unbindAll()
        cameraProvider = null
        imageAnalysis = null
    }
}
