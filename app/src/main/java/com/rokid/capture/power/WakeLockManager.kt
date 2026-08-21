package com.rokid.capture.power

import android.content.Context
import android.os.PowerManager
import androidx.core.content.ContextCompat

/**
 * 采集期间的 WakeLock 管理。
 *
 * - 采集开始时获取 PARTIAL_WAKE_LOCK，保证 CPU 不睡，避免丢帧/丢音
 * - 采集结束时立即释放，让 CPU 在空闲时进入低功耗
 *
 * 注：屏幕常亮由 Activity 的 FLAG_KEEP_SCREEN_ON 维持，WakeLock 仅保证 CPU。
 */
class WakeLockManager(context: Context) {

    private val powerManager = ContextCompat.getSystemService(
        context, PowerManager::class.java
    ) ?: throw IllegalStateException("PowerManager unavailable")

    private var wakeLock: PowerManager.WakeLock? = null

    fun acquireForCapture() {
        if (wakeLock?.isHeld == true) return
        val lock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "RokidCapture:capture"
        ).apply { setReferenceCounted(false) }
        lock.acquire()
        wakeLock = lock
    }

    fun release() {
        wakeLock?.let {
            if (it.isHeld) runCatching { it.release() }
        }
        wakeLock = null
    }
}
