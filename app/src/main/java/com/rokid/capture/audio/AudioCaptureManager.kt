package com.rokid.capture.audio

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import com.rokid.capture.app.CONSTANT
import com.rokid.capture.storage.BareMediaStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.FileOutputStream

/**
 * 眼镜原始音频录音管理器（与官方 GlassesBareDevSample 一致）。
 *
 * - 标准 android.media.AudioRecord
 * - channelMask = 0x6000FC（8 通道，眼镜硬件推荐）
 * - 采样率 16000Hz，ENCODING_PCM_16BIT，AudioSource.MIC
 * - 8 通道 PCM 原样落盘，不做通道抽取
 *
 * 通道含义（来自专章）：
 *   0/1 算法处理后音频 | 2-5 麦克风原始 | 6/7 硬件回声
 *
 * 后续如需单通道语音，可在会话结束后从 8 通道 PCM 中抽取通道 0。
 */
class AudioCaptureManager(
    private val storage: BareMediaStorage,
    private val scope: CoroutineScope
) {
    companion object {
        private const val TAG = "AudioCapture"
    }

    private val _bytes = MutableStateFlow(0L)
    val audioBytes: StateFlow<Long> = _bytes

    private var recorder: AudioRecord? = null
    private var recordJob: Job? = null
    @Volatile private var sink: FileOutputStream? = null

    fun start(): Boolean {
        if (recordJob?.isActive == true) return true
        // 与官方 GlassesBareDevSample 一致：不设 setBufferSizeInBytes，
        // 由系统按 channelMask 自动计算默认 buffer
        val rec = try {
            AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.MIC)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(CONSTANT.AUDIO_SAMPLE_RATE)
                        .setChannelMask(CONSTANT.AUDIO_CHANNEL_MASK)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .build()
        } catch (e: Exception) {
            Log.e(TAG, "AudioRecord init failed", e)
            return false
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            Log.e(TAG, "AudioRecord not initialized, state=${rec.state}")
            rec.release()
            return false
        }
        recorder = rec
        sink = FileOutputStream(storage.audioPcmFile())
        _bytes.value = 0L
        rec.startRecording()
        // 与官方一致：1024 字节读取块，8 通道 PCM 原样落盘
        recordJob = scope.launch(Dispatchers.IO) {
            val buf = ByteArray(1024)
            while (isActive) {
                val n = rec.read(buf, 0, buf.size)
                if (n > 0) {
                    try {
                        sink?.write(buf, 0, n)
                        _bytes.value += n.toLong()
                    } catch (e: Exception) {
                        Log.e(TAG, "write pcm failed", e)
                    }
                }
            }
        }
        return true
    }

    fun stop() {
        recordJob?.cancel()
        recordJob = null
        try { recorder?.stop() } catch (_: Exception) {}
        recorder?.release()
        recorder = null
        try { sink?.close() } catch (_: Exception) {}
        sink = null
    }
}
