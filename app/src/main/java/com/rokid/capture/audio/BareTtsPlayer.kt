package com.rokid.capture.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.ToneGenerator
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

/**
 * 语音播报：基于系统 TextToSpeech + ToneGenerator fallback。
 *
 * 眼镜扬声器是"双 AAC 近耳定向扬声器"，硬件可发声，但标准 TTS
 * 可能因 TTS 引擎未就绪 / 中文语音包缺失 / 音频路由异常而没声音。
 *
 * 诊断策略：
 * - 详细日志覆盖 init status、engine list、isLanguageAvailable、speak 返回值
 * - 启动时主动把 STREAM_MUSIC 音量调到 80%（避免音量为零）
 * - AudioAttributes 显式指定 USAGE_ASSISTANT + CONTENT_TYPE_SPEECH
 *   （让系统把播报路由到眼镜扬声器，而非默认 STREAM_MUSIC）
 * - ToneGenerator fallback：TTS 不可用时，用短促"嘟"声验证扬声器是否工作
 */
class BareTtsPlayer(context: Context) {

    companion object {
        private const val TAG = "BareTts"
        private const val UTTERANCE_START = "tts_start"
        private const val UTTERANCE_STOP = "tts_stop"
    }

    private val appContext = context.applicationContext
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val _ready = MutableStateFlow(false)
    val ready: StateFlow<Boolean> = _ready

    @Volatile private var pendingDone: (() -> Unit)? = null

    private var tts: TextToSpeech? = null
    private var toneGen: ToneGenerator? = null

    init {
        // 启动时主动调高 STREAM_MUSIC 音量到 80%（避免被静音）
        runCatching {
            val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val target = (max * 0.8f).toInt().coerceAtLeast(1)
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
            Log.i(TAG, "STREAM_MUSIC volume set to $target/$max")
        }

        // ToneGenerator fallback：直接走 STREAM_MUSIC 短促"嘟"声，不依赖 TTS 引擎
        runCatching {
            toneGen = ToneGenerator(AudioManager.STREAM_MUSIC, 80)
            Log.i(TAG, "ToneGenerator ready")
        }.onFailure { Log.w(TAG, "ToneGenerator init failed: $it") }

        // 异步初始化 TTS 引擎（首次约 500ms~1s）
        Log.i(TAG, "Initializing TTS engine...")
        tts = TextToSpeech(appContext) { status ->
            Log.i(TAG, "TTS init status=$status")
            if (status == TextToSpeech.SUCCESS) {
                // 显式指定 USAGE_ASSISTANT + CONTENT_TYPE_SPEECH，
                // 让系统把播报路由到眼镜扬声器，而非默认 STREAM_MUSIC
                runCatching {
                    val ttsAttrs = AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                    tts?.setAudioAttributes(ttsAttrs)
                    Log.i(TAG, "TTS audio attributes set to USAGE_ASSISTANT")
                }
                // 列出可用引擎，便于诊断
                runCatching {
                    val engines = tts?.engines
                    Log.i(TAG, "TTS engines: ${engines?.map { it.name }}")
                }
                // 检查中文语音数据是否可用
                val langResult = tts?.setLanguage(Locale.SIMPLIFIED_CHINESE)
                Log.i(TAG, "setLanguage(zh_CN) result=$langResult (0=AVAILABLE, -1=MISSING_DATA, -2=NOT_SUPPORTED)")
                if (langResult == TextToSpeech.LANG_AVAILABLE ||
                    langResult == TextToSpeech.LANG_COUNTRY_AVAILABLE ||
                    langResult == TextToSpeech.LANG_COUNTRY_VAR_AVAILABLE
                ) {
                    _ready.value = true
                    Log.i(TAG, "TTS ready, Chinese available")
                } else {
                    Log.w(TAG, "TTS engine ready but Chinese missing, will fallback to ToneGenerator")
                    // 引擎在但中文缺数据，仍然标记 ready 尝试播报（可能用英文 fallback）
                    _ready.value = true
                }
            } else {
                Log.w(TAG, "TTS init failed status=$status, using ToneGenerator fallback")
                _ready.value = false
            }
        }

        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                Log.d(TAG, "tts onStart: $utteranceId")
            }
            override fun onDone(utteranceId: String?) {
                Log.d(TAG, "tts onDone: $utteranceId")
                pendingDone?.invoke()
                pendingDone = null
            }
            override fun onError(utteranceId: String?) {
                Log.w(TAG, "tts onError: $utteranceId")
                pendingDone?.invoke()
                pendingDone = null
            }
        })
    }

    /**
     * 播报文本。若 TTS 不可用，fallback 用 ToneGenerator 播短"嘟"声。
     */
    fun speak(text: String, utteranceId: String = UTTERANCE_START, onDone: (() -> Unit)? = null) {
        pendingDone = onDone
        val result = tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        if (result == TextToSpeech.SUCCESS) {
            Log.d(TAG, "speak queued: '$text' (id=$utteranceId)")
        } else {
            Log.w(TAG, "speak failed result=$result, fallback to ToneGenerator")
            playFallbackBeep()
            pendingDone?.invoke()
            pendingDone = null
        }
    }

    /** 仅当 TTS 就绪时播报，否则用 ToneGenerator fallback + 立即回调 */
    fun speakIfReady(text: String, onDone: (() -> Unit)? = null) {
        if (_ready.value) {
            speak(text, onDone = onDone)
        } else {
            Log.w(TAG, "TTS not ready, fallback to ToneGenerator for '$text'")
            playFallbackBeep()
            onDone?.invoke()
        }
    }

    /** 用 ToneGenerator 播放短"嘟"声，验证眼镜扬声器是否可发声 */
    private fun playFallbackBeep() {
        runCatching {
            toneGen?.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
        }.onFailure { Log.w(TAG, "ToneGenerator beep failed: $it") }
    }

    fun destroy() {
        runCatching { tts?.stop() }
        runCatching { tts?.shutdown() }
        runCatching { toneGen?.release() }
        tts = null
        toneGen = null
        _ready.value = false
        pendingDone = null
    }
}
