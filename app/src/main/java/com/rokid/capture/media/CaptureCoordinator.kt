package com.rokid.capture.media

import android.content.Context
import android.util.Log
import androidx.lifecycle.LifecycleOwner
import com.rokid.capture.audio.AudioCaptureManager
import com.rokid.capture.camera.PhotoCaptureManager
import com.rokid.capture.power.BatteryMonitor
import com.rokid.capture.power.WakeLockManager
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
    /** 因电量过低自动停止（归档完成） */
    data class AutoStopped(val reason: String, val sessionDir: String) : CaptureState
    data class Error(val message: String) : CaptureState
}

/**
 * 统一采集调度器：协调 PhotoCaptureManager（4fps 拍照）+ AudioCaptureManager（持续录音）。
 * 同时管理电量监听（<5% 自动归档停止）与采集期 WakeLock。
 */
class CaptureCoordinator(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val scope: CoroutineScope
) {
    companion object {
        private const val TAG = "Coordinator"
        const val BATTERY_AUTO_STOP_THRESHOLD = 5
    }

    private val storage = BareMediaStorage()
    private lateinit var photo: PhotoCaptureManager
    private lateinit var audio: AudioCaptureManager
    private val battery = BatteryMonitor(context)
    private val wakeLock = WakeLockManager(context)

    private val _state = MutableStateFlow<CaptureState>(CaptureState.Idle)
    val state: StateFlow<CaptureState> = _state

    /** 电量 0~100，UI 用于顶部状态栏显示 */
    val batteryLevel: StateFlow<Int> = battery.level

    val isCharging: StateFlow<Boolean> = battery.isCharging

    private var currentSessionPath: String = ""

    /** 音频开始采集时刻（毫秒），用于 WAV 文件名起始时间戳 */
    private var audioStartTime: Long = 0L

    fun init() {
        photo = PhotoCaptureManager(context, lifecycleOwner, storage, scope)
        audio = AudioCaptureManager(storage, scope)
        battery.start()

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

        // 监听电量：Running 时若 <5% 自动归档停止
        scope.launch {
            battery.level.collect { lvl ->
                if (lvl in 0..BATTERY_AUTO_STOP_THRESHOLD - 1 &&
                    _state.value is CaptureState.Running
                ) {
                    Log.w(TAG, "battery $lvl% < $BATTERY_AUTO_STOP_THRESHOLD%, auto-stop capture")
                    autoStop("电量 $lvl%，自动归档停止")
                }
            }
        }
    }

    suspend fun start(): Boolean {
        if (_state.value is CaptureState.Running) return true

        // 启动前电量检查
        val lvl = battery.level.value
        if (lvl in 0..BATTERY_AUTO_STOP_THRESHOLD - 1) {
            _state.value = CaptureState.Error("电量 $lvl% 过低，无法开始采集")
            return false
        }

        _state.value = CaptureState.Preparing("绑定相机…")
        if (!photo.bind()) {
            _state.value = CaptureState.Error("相机绑定失败，请检查 CAMERA 权限")
            return false
        }
        val sessionDir = storage.startSession()
        currentSessionPath = sessionDir.absolutePath

        audioStartTime = System.currentTimeMillis()
        if (!audio.start()) {
            _state.value = CaptureState.Error("录音启动失败，请检查 RECORD_AUDIO 权限")
            photo.unbind()
            storage.endSession()
            return false
        }
        photo.startLoop()
        wakeLock.acquireForCapture()
        _state.value = CaptureState.Running(0, 0L, currentSessionPath)
        Log.i(TAG, "capture started: $currentSessionPath")
        return true
    }

    fun stop() {
        doStop { _state.value = CaptureState.Idle }
    }

    /** ViewModel 销毁时调用，释放电量接收器与 wakeLock */
    fun destroy() {
        battery.stop()
        wakeLock.release()
    }

    /** 系统低电量触发的归档停止 */
    private fun autoStop(reason: String) {
        doStop {
            _state.value = CaptureState.AutoStopped(reason, currentSessionPath)
        }
    }

    private fun doStop(after: () -> Unit) {
        photo.stopLoop()
        audio.stop()
        photo.unbind()
        wakeLock.release()
        try {
            storage.finalizeAudioAsWav(audioStartTime, System.currentTimeMillis())
        } catch (e: Exception) {
            Log.e(TAG, "pcm->wav failed", e)
        }
        storage.endSession()
        after()
    }
}
