package com.rokid.capture.storage

import android.os.Environment
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * 采集数据本地归档（参考官方 GlassesBareDevSample 的 BareMediaStorage）。
 *
 * 目录结构（优先公共存储，便于 adb pull；不可写时回退应用专属目录）：
 *   /sdcard/Pictures/bare_capture/
 *     └─ session_yyyyMMdd_HHmmss/
 *          ├─ images/  frame_00001.jpg ...
 *          ├─ audio/   audio.wav（通道0降采样到 8kHz 的单通道语音）
 *          └─ meta.txt
 * 回退：/sdcard/Android/data/com.rokid.capture/files/Pictures/bare_capture/...
 */
class BareMediaStorage {

    private val rootDir: File by lazy { selectRootDir() }

    @Volatile private var sessionDir: File? = null
    @Volatile private var imagesDir: File? = null
    @Volatile private var audioDir: File? = null

    private val timeFormat = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)

    /** 选择可写根目录：优先 /sdcard/Pictures（与官方一致，便于 adb pull），回退应用专属 */
    private fun selectRootDir(): File = firstWritableDir(
        // 官方优先级：/sdcard 硬编码路径
        File("/sdcard/Pictures/bare_capture"),
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "bare_capture"),
        // 回退应用专属目录（无需 MANAGE_EXTERNAL_STORAGE 也能写）
        File(Environment.getExternalStorageDirectory(), "Android/data/com.rokid.capture/files/Pictures/bare_capture"),
        File("/data/data/com.rokid.capture/files/Pictures/bare_capture")
    )

    /** 与官方 BareMediaStorage 一致：遍历候选目录，返回第一个可写的 */
    private fun firstWritableDir(vararg candidates: File): File {
        for (dir in candidates) {
            runCatching {
                if (!dir.exists()) dir.mkdirs()
                if (dir.isDirectory && dir.canWrite()) return dir
            }
        }
        return candidates.last().also { it.mkdirs() }
    }

    /** 开始新会话，返回会话根目录 */
    fun startSession(): File {
        val dir = File(rootDir, "session_${timeFormat.format(System.currentTimeMillis())}").apply {
            if (!exists()) mkdirs()
        }
        imagesDir = File(dir, "images").apply { if (!exists()) mkdirs() }
        audioDir = File(dir, "audio").apply { if (!exists()) mkdirs() }
        sessionDir = dir
        return dir
    }

    /** 生成一帧图片的目标文件路径（由 CameraX ImageCapture 直接写入） */
    fun nextImageFile(frameIndex: Int): File {
        val dir = imagesDir ?: error("session not started")
        return File(dir, "frame_${frameIndex.toString().padStart(5, '0')}.jpg")
    }

    /** 单通道 8kHz PCM 落盘文件（采集时已抽取通道0并降采样） */
    fun audioPcmFile(): File {
        val dir = audioDir ?: error("session not started")
        return File(dir, "audio.pcm")
    }

    /**
     * 会话结束时把单通道 PCM 封装为 WAV。
     * @param sampleRate 采样率，落盘音频为 8000Hz（采集时已降采样）
     * @param channels 通道数，落盘为单通道（已抽取通道0）
     */
    fun finalizeAudioAsWav(
        sampleRate: Int = 8_000,
        channels: Int = 1,
        bitsPerSample: Int = 16
    ): File? {
        val pcm = audioPcmFile()
        if (!pcm.exists()) return null
        val wav = File(pcm.parentFile, "audio.wav")
        pcmToWav(pcm, wav, sampleRate, channels, bitsPerSample)
        pcm.delete()
        return wav
    }

    fun endSession() {
        sessionDir = null
        imagesDir = null
        audioDir = null
    }

    companion object {
        /** 将 PCM 文件封装为带 44 字节 RIFF/WAVE 头的 WAV 文件 */
        fun pcmToWav(pcm: File, wav: File, sampleRate: Int, channels: Int, bitsPerSample: Int) {
            val dataSize = pcm.length().toInt()
            val byteRate = sampleRate * channels * bitsPerSample / 8
            val blockAlign = channels * bitsPerSample / 8
            FileOutputStream(wav).use { out ->
                val h = ByteArray(44)
                h[0]='R'.code.toByte(); h[1]='I'.code.toByte(); h[2]='F'.code.toByte(); h[3]='F'.code.toByte()
                writeIntLE(h, 4, 36 + dataSize)
                h[8]='W'.code.toByte(); h[9]='A'.code.toByte(); h[10]='V'.code.toByte(); h[11]='E'.code.toByte()
                h[12]='f'.code.toByte(); h[13]='m'.code.toByte(); h[14]='t'.code.toByte(); h[15]=' '.code.toByte()
                writeIntLE(h, 16, 16)
                writeShortLE(h, 20, 1)
                writeShortLE(h, 22, channels)
                writeIntLE(h, 24, sampleRate)
                writeIntLE(h, 28, byteRate)
                writeShortLE(h, 32, blockAlign)
                writeShortLE(h, 34, bitsPerSample)
                h[36]='d'.code.toByte(); h[37]='a'.code.toByte(); h[38]='t'.code.toByte(); h[39]='a'.code.toByte()
                writeIntLE(h, 40, dataSize)
                out.write(h)
                pcm.inputStream().use { it.copyTo(out) }
            }
        }

        private fun writeIntLE(b: ByteArray, off: Int, v: Int) {
            b[off] = (v and 0xff).toByte()
            b[off + 1] = ((v shr 8) and 0xff).toByte()
            b[off + 2] = ((v shr 16) and 0xff).toByte()
            b[off + 3] = ((v shr 24) and 0xff).toByte()
        }

        private fun writeShortLE(b: ByteArray, off: Int, v: Int) {
            b[off] = (v and 0xff).toByte()
            b[off + 1] = ((v shr 8) and 0xff).toByte()
        }
    }
}
