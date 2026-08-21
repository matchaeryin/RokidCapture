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
 * - 实时抽取通道 0（算法处理后音频）并降采样到 8kHz 单通道落盘
 *
 * 通道含义（来自专章）：
 *   0/1 算法处理后音频 | 2-5 麦克风原始 | 6/7 硬件回声
 *
 * 落盘策略（省电省空间）：
 *   - 硬件按 8ch/16kHz 读取（眼镜硬件要求，单声道配置可能初始化失败）
 *   - 每帧（16 字节）只取通道 0 的 2 字节
 *   - 每隔一帧取一帧实现 16kHz→8kHz 降采样
 *   - 落盘数据量 = 原始 8ch/16kHz 的 1/16（256KB/s → 16KB/s）
 *   - 读缓冲 1024B → 16KB，read 调用频率从 ~250/秒降到 ~16/秒
 */
class AudioCaptureManager(
    private val storage: BareMediaStorage,
    private val scope: CoroutineScope
) {
    companion object {
        private const val TAG = "AudioCapture"
        private const val READ_BUFFER_BYTES = 16 * 1024 // 16KB（1024 帧）
        private const val FRAME_BYTES = 16 // 8 通道 × 2 字节
        private const val DOWNSAMPLE_STRIDE = 2 // 16kHz → 8kHz，每隔一帧取一帧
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
        // 省电读取循环：16KB 块读 + 实时通道0抽取 + 16kHz→8kHz 降采样
        recordJob = scope.launch(Dispatchers.IO) {
            val buf = ByteArray(READ_BUFFER_BYTES)
            // 每次最多 1024 帧 → 抽取后最多 512 个 16bit 样本 = 1024 字节
            val downsampled = ByteArray(READ_BUFFER_BYTES / FRAME_BYTES / DOWNSAMPLE_STRIDE * 2)
            while (isActive) {
                val n = rec.read(buf, 0, buf.size)
                if (n <= 0) continue
                // n 必须是 FRAME_BYTES 整数倍（AudioRecord 按 frame 对齐）
                val frames = n / FRAME_BYTES
                var outPos = 0
                var srcPos = 0
                // DOWNSAMPLE_STRIDE=2：每隔一帧取一帧（取偶数索引帧）
                for (frameIdx in 0 until frames step DOWNSAMPLE_STRIDE) {
                    // 通道 0 的 2 字节位于该帧起始处
                    downsampled[outPos++] = buf[srcPos]
                    downsampled[outPos++] = buf[srcPos + 1]
                    srcPos += FRAME_BYTES * DOWNSAMPLE_STRIDE
                }
                if (outPos > 0) {
                    try {
                        sink?.write(downsampled, 0, outPos)
                        _bytes.value += outPos.toLong()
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
