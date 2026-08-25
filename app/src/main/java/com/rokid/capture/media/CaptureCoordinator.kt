package com.rokid.capture.media

import android.content.Context
import android.util.Log
import androidx.lifecycle.LifecycleOwner
import com.rokid.capture.audio.AudioCaptureManager
import com.rokid.capture.audio.BareTtsPlayer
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
 * 同时管理电量监听（<5% 自动归档停止）、采集期 WakeLock 与语音播报。
 *
 * 语音播报的回声处理：
 * - start() 时先播报"开始采集"，TTS 完成回调里再启动 AudioRecord，
 *   避免扬声器的播报声被眼镜麦克风录进去
 * - stop() 时先停止录音+归档，再 fire-and-forget 播报"结束采集"，
 *   归档已完成，TTS 即使被 Activity 销毁打断也不影响数据安全
 */
class CaptureCoordinator(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val scope: CoroutineScope
) {
    companion object {
        private const val TAG = "Coordinator"
        const val BATTERY_AUTO_STOP_THRESHOLD = 5
        private const val TTS_START_TEXT = "开始采集"
        private const val TTS_STOP_TEXT = "结束采集"
    }

    private val storage = BareMediaStorage()
    private lateinit var photo: PhotoCaptureManager
    private lateinit var audio: AudioCaptureManager
    private val battery = BatteryMonitor(context)
    private val wakeLock = WakeLockManager(context)
    private val tts = BareTtsPlayer(context)

    private val _state = MutableStateFlow<CaptureState>(CaptureState.Idle)
    val state: StateFlow<CaptureState> = _state

    /** 电量 0~100，UI 用于顶部状态栏显示 */
    val batteryLevel: StateFlow<Int> = battery.level

    val isCharging: StateFlow<Boolean> = battery.isCharging

    private var currentSessionPath: String = ""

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

        // 先播报"开始采集"，TTS 完成回调里再启动 AudioRecord
        // （避免扬声器播报声被麦克风录进去造成回声污染）
        _state.value = CaptureState.Preparing("语音播报中…")
        tts.speakIfReady(TTS_START_TEXT) {
            // 此回调在 TTS 线程触发，启动录音需切回主线程
            scope.launch {
                // 竞态保护：TTS 播报期间若被 stop/destroy 取消，则不再启动录音
                if (_state.value !is CaptureState.Preparing) {
                    Log.w(TAG, "TTS done but state changed, abort start")
                    return@launch
                }
                if (audio.start()) {
                    photo.startLoop()
                    wakeLock.acquireForCapture()
                    _state.value = CaptureState.Running(0, 0L, currentSessionPath)
                    Log.i(TAG, "capture started: $currentSessionPath")
                } else {
                    _state.value = CaptureState.Error("录音启动失败，请检查 RECORD_AUDIO 权限")
                    photo.unbind()
                    storage.endSession()
                }
            }
        }
        // 若 TTS 未就绪，speakIfReady 会立即同步回调；否则异步等播报完成
        return true
    }

    fun stop() {
        doStop { _state.value = CaptureState.Idle }
    }

    /** ViewModel 销毁时调用，释放电量接收器、wakeLock 与 TTS */
    fun destroy() {
        battery.stop()
        wakeLock.release()
        tts.destroy()
    }

    /** 系统低电量触发的归档停止 */
    private fun autoStop(reason: String) {
        doStop {
            _state.value = CaptureState.AutoStopped(reason, currentSessionPath)
            // 自动停止也播报一句提示
            tts.speakIfReady("电量过低，已自动归档") {}
        }
    }

    private fun doStop(after: () -> Unit) {
        photo.stopLoop()
        audio.stop()
        photo.unbind()
        wakeLock.release()
        try { storage.finalizeAudioAsWav() } catch (e: Exception) {
            Log.e(TAG, "pcm->wav failed", e)
        }
        storage.endSession()
        after()
        // 归档已完成，fire-and-forget 播报"结束采集"
        // （即使 Activity 立刻 finish 也不影响数据安全）
        tts.speakIfReady(TTS_STOP_TEXT) {}
    }
}
