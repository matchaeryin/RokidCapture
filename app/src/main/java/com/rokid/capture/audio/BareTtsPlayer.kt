package com.rokid.capture.audio

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

/**
 * 语音播报：基于系统 TextToSpeech。
 *
 * 用于采集开始/结束时的语音反馈，比视觉提示更明确（眼镜屏视野小）。
 *
 * 回声处理策略：
 * - start() 时先播报"开始采集"，TTS 完成回调里再启动 AudioRecord
 *   （避免 TTS 声音被麦克风录进去）
 * - stop() 时先停止录音 + 归档，再 fire-and-forget 播报"结束采集"
 *   （归档已完成，TTS 被打断也不影响数据安全）
 */
class BareTtsPlayer(context: Context) {

    companion object {
        private const val TAG = "BareTts"
        private const val UTTERANCE_START = "tts_start"
        private const val UTTERANCE_STOP = "tts_stop"
    }

    private val _ready = MutableStateFlow(false)
    /** TTS 引擎是否就绪；APP 启动时预热 */
    val ready: StateFlow<Boolean> = _ready

    /** 当前播报的回调（一次只支持一个 utterance） */
    @Volatile private var pendingDone: (() -> Unit)? = null

    private var tts: TextToSpeech? = null

    init {
        // 异步初始化 TTS 引擎（首次约 500ms~1s），不影响 APP 启动
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                runCatching {
                    tts?.language = Locale.SIMPLIFIED_CHINESE
                }
                _ready.value = true
                Log.i(TAG, "TTS engine ready")
            } else {
                Log.w(TAG, "TTS init failed: $status")
            }
        }
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                Log.d(TAG, "tts done: $utteranceId")
                pendingDone?.invoke()
                pendingDone = null
            }
            override fun onError(utteranceId: String?) {
                Log.w(TAG, "tts error: $utteranceId")
                pendingDone?.invoke()
                pendingDone = null
            }
        })
    }

    /**
     * 播报文本，完成（或失败/打断）后回调 [onDone]。
     * 同一时刻只支持一个 pending 播报，新播报会覆盖旧的。
     */
    fun speak(text: String, utteranceId: String = UTTERANCE_START, onDone: (() -> Unit)? = null) {
        pendingDone = onDone
        val result = tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        if (result != TextToSpeech.SUCCESS) {
            // 引擎未就绪或失败：直接回调避免卡死
            Log.w(TAG, "speak failed: $result, invoking onDone immediately")
            pendingDone?.invoke()
            pendingDone = null
        }
    }

    /** 仅当 TTS 就绪时播报；否则直接回调 */
    fun speakIfReady(text: String, onDone: (() -> Unit)? = null) {
        if (_ready.value) speak(text, onDone = onDone)
        else onDone?.invoke()
    }

    fun destroy() {
        runCatching { tts?.stop() }
        runCatching { tts?.shutdown() }
        tts = null
        _ready.value = false
        pendingDone = null
    }
}
