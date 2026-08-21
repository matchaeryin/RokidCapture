package com.rokid.capture.power

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 眼镜电量监听：基于系统粘性广播 ACTION_BATTERY_CHANGED，无需主动轮询。
 *
 * 暴露 [StateFlow] 给 UI 与采集调度器：
 * - UI：顶部状态栏显示百分比 + 颜色等级
 * - 调度器：电量 <5% 自动停止采集并归档
 *
 * 阈值（与用户确认一致）：
 *   >20%  正常（绿）
 *   20%   低电量提示（黄）
 *   10%   严重不足警告（红）
 *   5%    自动停止采集（红+闪烁）
 */
class BatteryMonitor(private val context: Context) {

    /** 0~100 百分比；未收到广播前为 -1 */
    private val _level = MutableStateFlow(-1)
    val level: StateFlow<Int> = _level

    /** 是否正在充电 */
    private val _isCharging = MutableStateFlow(false)
    val isCharging: StateFlow<Boolean> = _isCharging

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_BATTERY_CHANGED) return
            val pct = intent.batteryPercent()
            _level.value = pct
            _isCharging.value = intent.batteryStatus() == BatteryManager.BATTERY_STATUS_CHARGING ||
                    intent.batteryStatus() == BatteryManager.BATTERY_STATUS_FULL
        }
    }

    @Volatile private var registered = false

    fun start() {
        if (registered) return
        // 系统粘性广播：注册后立即收到最近一次状态
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        registered = true
    }

    fun stop() {
        if (!registered) return
        runCatching { context.unregisterReceiver(receiver) }
        registered = false
    }

    /** 等级分级，便于 UI 着色 */
    fun tier(): BatteryTier = when (_level.value) {
        in 0..4 -> BatteryTier.Critical
        in 5..9 -> BatteryTier.VeryLow
        in 10..19 -> BatteryTier.Low
        in 20..100 -> BatteryTier.Normal
        else -> BatteryTier.Unknown
    }

    /** 是否到达自动停止阈值 */
    fun shouldAutoStop(): Boolean = _level.value in 0..4

    enum class BatteryTier { Normal, Low, VeryLow, Critical, Unknown }

    private fun Intent.batteryPercent(): Int {
        val level = getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        return if (level >= 0 && scale > 0) (level * 100 / scale) else -1
    }

    private fun Intent.batteryStatus(): Int =
        getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
}
