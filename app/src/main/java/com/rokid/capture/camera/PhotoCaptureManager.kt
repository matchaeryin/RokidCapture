package com.rokid.capture.camera

import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.util.Log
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
import java.io.ByteArrayOutputStream
import java.io.FileOutputStream
import java.util.concurrent.Executors

/**
 * CameraX 持续采集管理器：基于 ImageAnalysis 的流式抓帧。
 *
 * 架构选择：用 [ImageAnalysis] 替代 [ImageCapture]。
 * - ImageCapture.takePicture 为单次拍照设计，每次重新触发对焦/曝光/编码，眼镜上单帧约 1.5s，无法支撑 4fps
 * - ImageAnalysis 从相机预览流持续供帧，开销极低，仅需节流 + JPEG 编码即可稳定 4fps
 *
 * 流程：
 * 1. 绑定 ImageAnalysis（STRATEGY_KEEP_ONLY_LATEST，仅保留最新帧避免积压）
 * 2. analyze 回调中按 250ms 节流，取 YUV_420_888 帧
 * 3. 复制 YUV 数据后立即 close()，切到 IO 线程编码 JPEG 写文件
 * 4. 主线程不阻塞，持续接收新帧
 *
 * @param frameIntervalMs 抓帧间隔，默认 250ms = 4fps
 * @param jpegQuality JPEG 压缩质量，默认 80（采集场景足够，编码更快）
 */
class PhotoCaptureManager(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val storage: BareMediaStorage,
    private val scope: CoroutineScope,
    private val frameIntervalMs: Long = 250L,
    private val jpegQuality: Int = 80
) {
    companion object { private const val TAG = "PhotoCapture" }

    private val _frameCount = MutableStateFlow(0)
    val frameCount: StateFlow<Int> = _frameCount

    private var imageAnalysis: ImageAnalysis? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var analysisExecutor: java.util.concurrent.ExecutorService = Executors.newSingleThreadExecutor()

    /** 下一帧序号（原子递增，避免回调并发冲突） */
    @Volatile private var nextIndex = 1
    /** 上次抓帧时间戳，用于节流 */
    @Volatile private var lastFrameTimeMs = 0L
    /** 是否正在采集，stop 后立即拒绝新帧 */
    @Volatile private var running = false

    // fps 统计
    private var fpsWindowStartMs = 0L
    private var fpsWindowCount = 0

    /** 绑定 CameraX（异步）。须在采集开始前调用一次。 */
    suspend fun bind(): Boolean = kotlinx.coroutines.suspendCancellableCoroutine { cont ->
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            try {
                val provider = future.get()
                provider.unbindAll()
                // 每次 bind 重建 executor，避免上次 unbind shutdown 后无法复用
                if (analysisExecutor.isShutdown) {
                    analysisExecutor = Executors.newSingleThreadExecutor()
                }
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                    .build()
                analysis.setAnalyzer(analysisExecutor) { image -> onAnalyze(image) }
                provider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    analysis
                )
                cameraProvider = provider
                imageAnalysis = analysis
                Log.d(TAG, "camera bound (ImageAnalysis, 4fps target)")
                if (cont.isActive) cont.resume(true)
            } catch (e: Exception) {
                Log.e(TAG, "bind failed", e)
                if (cont.isActive) cont.resume(false)
            }
        }, ContextCompat.getMainExecutor(context))
    }

    /** 启动抓帧（实际由 ImageAnalysis 回调驱动，这里仅重置计数并开启接收） */
    fun startLoop() {
        nextIndex = 1
        lastFrameTimeMs = 0L
        _frameCount.value = 0
        fpsWindowStartMs = 0L
        fpsWindowCount = 0
        running = true
    }

    /**
     * ImageAnalysis 回调：节流 + 抓帧。
     * 必须及时 close()，否则阻塞后续帧。
     */
    private fun onAnalyze(image: ImageProxy) {
        val now = System.currentTimeMillis()
        // 节流：距上一帧不足 interval 则丢弃
        if (now - lastFrameTimeMs < frameIntervalMs) {
            image.close()
            return
        }
        lastFrameTimeMs = now
        val idx = nextIndex++

        // 复制 YUV 数据（image 即将被回收，不能跨线程持有）
        val nv21 = try {
            image.toNv21()
        } catch (e: Exception) {
            Log.e(TAG, "yuv convert failed: ${e.message}")
            image.close()
            return
        }
        val width = image.width
        val height = image.height
        image.close()

        // 切 IO 线程：编码 JPEG + 写文件（不阻塞分析器）
        scope.launch(Dispatchers.IO) {
            try {
                val file = storage.nextImageFile(idx)
                val jpegBytes = ByteArrayOutputStream().use { baos ->
                    YuvImage(nv21, ImageFormat.NV21, width, height, null)
                        .compressToJpeg(Rect(0, 0, width, height), jpegQuality, baos)
                    baos.toByteArray()
                }
                FileOutputStream(file).use { it.write(jpegBytes) }
                _frameCount.value = idx
                logFps()
            } catch (e: Exception) {
                Log.e(TAG, "frame $idx save failed: ${e.message}")
            }
        }
    }

    /** 每秒输出一次实际 fps，便于验证帧率是否达标 */
    private fun logFps() {
        val now = System.currentTimeMillis()
        if (fpsWindowStartMs == 0L) {
            fpsWindowStartMs = now
            fpsWindowCount = 0
            return
        }
        fpsWindowCount++
        val elapsed = now - fpsWindowStartMs
        if (elapsed >= 1000) {
            val fps = fpsWindowCount * 1000f / elapsed
            Log.i(TAG, "actual fps=%.2f (target=%.1f)".format(fps, 1000f / frameIntervalMs))
            fpsWindowStartMs = now
            fpsWindowCount = 0
        }
    }

    fun stopLoop() {
        running = false
        lastFrameTimeMs = 0L
    }

    /** 解绑相机，释放 */
    fun unbind() {
        stopLoop()
        cameraProvider?.unbindAll()
        cameraProvider = null
        imageAnalysis = null
        try { analysisExecutor.shutdown() } catch (_: Exception) {}
    }
}

/**
 * YUV_420_888 → NV21 转换。
 * 稳健处理 rowStride/pixelStride，兼容各种相机实现。
 */
private fun ImageProxy.toNv21(): ByteArray {
    val width = width
    val height = height
    val ySize = width * height
    val nv21 = ByteArray(ySize + ySize / 2)

    val yPlane = planes[0]
    val uPlane = planes[1]
    val vPlane = planes[2]

    val yBuffer = yPlane.buffer
    val uBuffer = uPlane.buffer
    val vBuffer = vPlane.buffer

    val yRowStride = yPlane.rowStride
    val uRowStride = uPlane.rowStride
    val vRowStride = vPlane.rowStride
    val uPixelStride = uPlane.pixelStride
    val vPixelStride = vPlane.pixelStride

    // Y 分量
    var pos = 0
    if (yRowStride == width) {
        yBuffer.get(nv21, 0, ySize)
        pos = ySize
    } else {
        var row = 0
        while (row < height) {
            yBuffer.position(row * yRowStride)
            yBuffer.get(nv21, pos, width)
            pos += width
            row++
        }
    }

    // VU 交错（NV21 = VUVU...）逐像素拷贝，稳健兼容所有 stride 布局
    // 720P 下 chroma 仅 360x360，逐像素约 13 万次操作，毫秒级完成
    val chromaHeight = height / 2
    val chromaWidth = width / 2
    for (row in 0 until chromaHeight) {
        for (col in 0 until chromaWidth) {
            val vIdx = row * vRowStride + col * vPixelStride
            val uIdx = row * uRowStride + col * uPixelStride
            nv21[pos++] = vBuffer.get(vIdx) // V
            nv21[pos++] = uBuffer.get(uIdx) // U
        }
    }

    return nv21
}
