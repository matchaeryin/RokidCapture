package com.rokid.capture.camera

import android.content.Context
import android.util.Log
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.rokid.capture.storage.BareMediaStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import kotlin.coroutines.resume

/**
 * CameraX 拍照管理器：每秒 4 帧静态拍照。
 *
 * 实现遵循 Rokid Glasses 裸机开发「拍照（CameraX）」专章：
 * - 仅绑定 ImageCapture（单色绿线屏不适合实时取景预览，无需 Preview）
 * - ProcessCameraProvider 异步绑定到 LifecycleOwner（勿主线程同步 get()，否则 ANR）
 * - CAPTURE_MODE_MAXIMIZE_QUALITY + setJpegQuality(100)
 * - DEFAULT_BACK_CAMERA
 *
 * 4fps 实现：协程每 250ms 触发一次 takePicture，上次未完成则跳过该帧（避免排队堆积）。
 *
 * @param frameIntervalMs 拍照间隔，默认 250ms = 4fps
 */
class PhotoCaptureManager(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val storage: BareMediaStorage,
    private val scope: CoroutineScope,
    private val frameIntervalMs: Long = 250L
) {
    companion object { private const val TAG = "PhotoCapture" }

    private val _frameCount = MutableStateFlow(0)
    val frameCount: StateFlow<Int> = _frameCount

    private var imageCapture: ImageCapture? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var photoJob: Job? = null

    @Volatile
    private var capturing = false

    /** 绑定 CameraX（异步）。须在采集开始前调用一次。 */
    suspend fun bind(): Boolean = suspendCancellableCoroutine { cont ->
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            try {
                val provider = future.get()
                provider.unbindAll()
                val ic = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                    .setJpegQuality(100)
                    .build()
                provider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    ic
                )
                cameraProvider = provider
                imageCapture = ic
                Log.d(TAG, "camera bound")
                if (cont.isActive) cont.resume(true)
            } catch (e: Exception) {
                Log.e(TAG, "bind failed", e)
                if (cont.isActive) cont.resume(false)
            }
        }, ContextCompat.getMainExecutor(context))
    }

    /** 启动 4fps 循环拍照 */
    fun startLoop() {
        if (photoJob?.isActive == true) return
        _frameCount.value = 0
        photoJob = scope.launch {
            while (isActive) {
                if (!capturing) {
                    captureOne()
                }
                delay(frameIntervalMs)
            }
        }
    }

    /** 单次拍照：上次未完成则跳过 */
    private suspend fun captureOne() {
        val ic = imageCapture ?: return
        val idx = _frameCount.value + 1
        val file = storage.nextImageFile(idx)
        capturing = true
        val ok = suspendCancellableCoroutine<Boolean> { cont ->
            val options = ImageCapture.OutputFileOptions.Builder(file).build()
            ic.takePicture(
                options,
                ContextCompat.getMainExecutor(context),
                object : ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                        Log.d(TAG, "saved frame $idx -> ${file.name}")
                        if (cont.isActive) cont.resume(true)
                    }
                    override fun onError(exception: ImageCaptureException) {
                        Log.e(TAG, "frame $idx failed: ${exception.message}")
                        if (cont.isActive) cont.resume(false)
                    }
                }
            )
        }
        capturing = false
        if (ok) _frameCount.value = idx
    }

    fun stopLoop() {
        photoJob?.cancel()
        photoJob = null
    }

    /** 解绑相机，释放 */
    fun unbind() {
        stopLoop()
        cameraProvider?.unbindAll()
        cameraProvider = null
        imageCapture = null
    }
}
