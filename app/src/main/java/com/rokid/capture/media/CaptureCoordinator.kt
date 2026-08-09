package com.rokid.capture.media

import android.content.Context
import android.util.Log
import androidx.lifecycle.LifecycleOwner
import com.rokid.capture.audio.AudioCaptureManager
import com.rokid.capture.camera.PhotoCaptureManager
import com.rokid.capture.storage.BareMediaStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** 采集状态 */
sealed interface CaptureState {
    data object Idle : CaptureState
    data class Preparing(val message: String) : CaptureState
    data class Running(
        val frameCount: Int,
        val audioBytes: Long,
        val sessionDir: String
    ) : CaptureState
    data class Error(val message: String) : CaptureState
}

/**
 * 统一采集调度器：协调 PhotoCaptureManager（4fps 拍照）+ AudioCaptureManager（持续录音）。
 */
class CaptureCoordinator(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val scope: CoroutineScope
) {
    companion object { private const val TAG = "Coordinator" }

    private val storage = BareMediaStorage()
    private lateinit var photo: PhotoCaptureManager
    private lateinit var audio: AudioCaptureManager

    private val _state = MutableStateFlow<CaptureState>(CaptureState.Idle)
    val state: StateFlow<CaptureState> = _state

    private var currentSessionPath: String = ""

    fun init() {
        photo = PhotoCaptureManager(context, lifecycleOwner, storage, scope)
        audio = AudioCaptureManager(storage, scope)
        // 监听拍照/音频计数变化，更新 Running 状态
        scope.launch {
            combine(photo.frameCount, audio.audioBytes) { frames, bytes -> frames to bytes }
                .collect { (frames, bytes) ->
                    val s = _state.value
                    if (s is CaptureState.Running || s is CaptureState.Preparing) {
                        _state.value = CaptureState.Running(frames, bytes, currentSessionPath)
                    }
                }
        }
    }

    suspend fun start(): Boolean {
        if (_state.value is CaptureState.Running) return true
        _state.value = CaptureState.Preparing("绑定相机…")
        if (!photo.bind()) {
            _state.value = CaptureState.Error("相机绑定失败，请检查 CAMERA 权限")
            return false
        }
        val sessionDir = storage.startSession()
        currentSessionPath = sessionDir.absolutePath

        if (!audio.start()) {
            _state.value = CaptureState.Error("录音启动失败，请检查 RECORD_AUDIO 权限")
            photo.unbind()
            storage.endSession()
            return false
        }
        photo.startLoop()
        _state.value = CaptureState.Running(0, 0L, currentSessionPath)
        Log.i(TAG, "capture started: $currentSessionPath")
        return true
    }

    fun stop() {
        photo.stopLoop()
        audio.stop()
        photo.unbind()
        try { storage.finalizeAudioAsWav() } catch (e: Exception) {
            Log.e(TAG, "pcm->wav failed", e)
        }
        storage.endSession()
        _state.value = CaptureState.Idle
    }
}
