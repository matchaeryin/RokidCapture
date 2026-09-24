package com.rokid.capture.app

/**
 * 眼镜硬件常量（与官方 GlassesBareDevSample 一致）。
 * 屏幕 480×640，安全区 y=80~560；音频 8 通道 16kHz。
 */
object CONSTANT {
    const val SCREEN_WIDTH_PX = 480
    const val SCREEN_HEIGHT_PX = 640
    const val SAFE_AREA_TOP_PX = 80
    const val SAFE_AREA_BOTTOM_PX = 560

    /** 拍摄分辨率 1080p（1920×1080，横向），独立于眼镜屏 UI 视口 */
    const val CAPTURE_WIDTH_PX = 1920
    const val CAPTURE_HEIGHT_PX = 1080

    const val AUDIO_SAMPLE_RATE = 16_000
    const val AUDIO_CHANNEL_MASK = 0x6000FC
}
