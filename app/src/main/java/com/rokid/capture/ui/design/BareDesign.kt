package com.rokid.capture.ui.design

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rokid.capture.app.CONSTANT
import com.rokid.capture.ui.theme.NeonGreen
import com.rokid.capture.ui.theme.PitchBlack
import kotlinx.coroutines.delay

/**
 * 全屏 480×640，主内容与线框落在安全区 y=80～560；底部为结构化按键指引。
 *
 * @param leftHeader 左侧顶部状态栏（通常放电量指示）
 * @param rightHeader 右侧顶部状态栏（通常放采集指示 "采集中 ●"）
 */
@Composable
fun BareScreenLayout(
    title: String,
    keyGuide: BareKeyGuide,
    subtitle: String? = null,
    leftHeader: (@Composable () -> Unit)? = null,
    rightHeader: (@Composable () -> Unit)? = null,
    drawSafeAreaFrame: Boolean = true,
    drawContentFrame: Boolean = true,
    body: @Composable ColumnScope.() -> Unit,
) {
    val topPad = CONSTANT.SAFE_AREA_TOP_PX.dp
    val bottomPad = (CONSTANT.SCREEN_HEIGHT_PX - CONSTANT.SAFE_AREA_BOTTOM_PX).dp

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(PitchBlack),
    ) {
        if (drawSafeAreaFrame) {
            SafeAreaFrame(modifier = Modifier.fillMaxSize())
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    start = BareTokens.ScreenPadH,
                    end = BareTokens.ScreenPadH,
                    top = topPad + 4.dp,
                    bottom = bottomPad + 4.dp,
                ),
        ) {
            BareScreenHeader(
                title = title,
                subtitle = subtitle,
                left = leftHeader,
                right = rightHeader,
            )
            BareContentPanel(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                showFrame = drawContentFrame,
                content = body,
            )
            BareKeyLegendBar(guide = keyGuide)
        }
    }
}

@Composable
private fun BareScreenHeader(
    title: String,
    subtitle: String?,
    left: (@Composable () -> Unit)?,
    right: (@Composable () -> Unit)?,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(BareTokens.HeaderH),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 左侧槽位（电量指示）
        Box(modifier = Modifier.padding(end = 8.dp)) {
            left?.invoke()
        }
        // 中央标题
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = NeonGreen,
                fontSize = BareTokens.TitleSp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            subtitle?.let {
                Text(
                    text = it,
                    color = NeonGreen.copy(alpha = 0.75f),
                    fontSize = BareTokens.SubtitleSp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        // 右侧槽位（采集指示）
        Box(modifier = Modifier.padding(start = 8.dp)) {
            right?.invoke()
        }
    }
}

@Composable
fun BareContentPanel(
    modifier: Modifier = Modifier,
    showFrame: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(modifier = modifier.padding(vertical = 4.dp)) {
        if (showFrame) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawRect(
                    color = NeonGreen,
                    style = Stroke(width = BareTokens.STROKE_NORMAL),
                    topLeft = Offset(1f, 1f),
                    size = Size(size.width - 2f, size.height - 2f),
                )
            }
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(BareTokens.PanelPad),
            verticalArrangement = Arrangement.spacedBy(BareTokens.LineGap),
            content = content,
        )
    }
}

@Composable
fun SafeAreaFrame(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val top = CONSTANT.SAFE_AREA_TOP_PX.toFloat()
        val bottom = CONSTANT.SAFE_AREA_BOTTOM_PX.toFloat()
        drawRect(
            color = NeonGreen.copy(alpha = 0.45f),
            style = Stroke(width = BareTokens.STROKE_THIN),
            topLeft = Offset(0.5f, top),
            size = Size(size.width - 1f, bottom - top),
        )
    }
}

/**
 * 瞬时居中提示：显示一段时间后自动淡出。
 *
 * 用于"准备就绪"、"开始采集"、"采集完成"等需要佩戴者明确感知但不长期遮挡视野的状态切换提示。
 *
 * @param key 提示身份键，变化时触发显示；null 时不显示
 * @param text 主文案
 * @param hint 次要说明
 * @param visibleMs 显示时长，默认 3 秒后自动淡出
 */
@Composable
fun BareTransientPrompt(
    key: Any?,
    text: String,
    modifier: Modifier = Modifier,
    hint: String? = null,
    visibleMs: Long = 3_000L,
) {
    var visible by remember(key, text) { mutableStateOf(true) }
    LaunchedEffect(key, text) {
        visible = true
        if (key != null) {
            delay(visibleMs)
            visible = false
        }
    }
    AnimatedVisibility(visible = visible && key != null, enter = fadeIn(), exit = fadeOut()) {
        BareHeroText(text = text, modifier = modifier, hint = hint)
    }
}

/** 居中大字（主状态文案） */
@Composable
fun BareHeroText(
    text: String,
    modifier: Modifier = Modifier,
    hint: String? = null,
) {
    Column(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = text,
            color = NeonGreen,
            fontSize = BareTokens.HeroSp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
        hint?.let {
            Text(
                text = it,
                color = NeonGreen.copy(alpha = 0.7f),
                fontSize = BareTokens.BodySp,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
            )
        }
    }
}

/** 带标签的信息块（状态/路径等） */
@Composable
fun BareInfoBlock(
    label: String,
    lines: List<String>,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = label,
            color = NeonGreen,
            fontSize = BareTokens.BodySp,
            fontWeight = FontWeight.Medium,
        )
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp)
                .height(1.dp),
        ) {
            drawLine(
                NeonGreen.copy(alpha = 0.5f),
                Offset(0f, 0f),
                Offset(size.width, 0f),
                strokeWidth = BareTokens.STROKE_THIN,
            )
        }
        lines.filter { it.isNotBlank() }.forEach { line ->
            Text(
                text = line,
                color = NeonGreen,
                fontSize = BareTokens.BodySp,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                lineHeight = BareTokens.BodySp * 1.25f,
            )
        }
    }
}

/** 落盘路径展示块 */
@Composable
fun BareSavedPathBlock(path: String?) {
    BareInfoBlock(
        label = "落盘路径",
        lines = listOf(path?.takeIf { it.isNotBlank() } ?: "（采集停止后显示会话目录）"),
    )
}

/**
 * 顶部状态栏左侧电量指示。
 *
 * 显示百分比与电池条；按 [level] 等级着色：
 *   >20 绿 | 10~19 黄 | 5~9 红 | <5 红闪烁
 *
 * @param level 0~100，<0 视为未知显示 "?"
 * @param charging 是否充电中
 */
@Composable
fun BareBatteryIndicator(
    level: Int,
    charging: Boolean,
    modifier: Modifier = Modifier,
) {
    val color = when {
        level < 0 -> NeonGreen.copy(alpha = 0.5f)
        level < 5 -> Color.Red
        level < 10 -> Color(0xFFFF6B35)
        level < 20 -> Color(0xFFFFD23F)
        else -> NeonGreen
    }
    val displayText = if (level < 0) "?%" else "$level%"
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        // 电池条图标（简化为 14×7 矩形 + 头）
        Canvas(modifier = Modifier.size(16.dp, 8.dp)) {
            val w = size.width
            val h = size.height
            drawRect(
                color = color,
                style = Stroke(width = 1f),
                topLeft = Offset(0.5f, 0.5f),
                size = Size(w * 0.85f, h - 1f),
            )
            // 电池正极头
            drawRect(
                color = color,
                topLeft = Offset(w * 0.85f, h * 0.3f),
                size = Size(w * 0.15f, h * 0.4f),
            )
            // 内部填充比例
            if (level in 0..100) {
                val fillW = (w * 0.85f - 2f) * (level / 100f)
                drawRect(
                    color = color,
                    topLeft = Offset(1f, 1f),
                    size = Size(fillW, h - 2f),
                )
            }
        }
        Text(
            text = if (charging) "$displayText ⚡" else displayText,
            color = color,
            fontSize = BareTokens.CaptionSp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

/**
 * 边角极简状态指示：一个圆点 + 状态文字（如 "· 等待开始" / "· 正在录制"）。
 *
 * 面向真实用户的最小化 UI：不画框、无信息块，仅角落一行小字，
 * 录制中红点，其余状态绿点。
 *
 * @param text 状态文字
 * @param dotColor 圆点颜色，录制中传 Color.Red
 */
@Composable
fun BareStatusIndicator(
    text: String,
    modifier: Modifier = Modifier,
    dotColor: Color = NeonGreen,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(dotColor),
        )
        Text(
            text = text,
            color = NeonGreen,
            fontSize = BareTokens.CaptionSp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

/**
 * 顶部状态栏右侧采集指示（"采集中 ●"）。
 *
 * 仅在 [active] = true 时显示，红色圆点 + 文字，避免长期遮挡中央视野。
 */
@Composable
fun BareRecordingIndicator(
    active: Boolean,
    modifier: Modifier = Modifier,
    text: String = "采集中",
) {
    if (!active) return
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        // 红色录制圆点
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(Color.Red),
        )
        Text(
            text = text,
            color = NeonGreen,
            fontSize = BareTokens.CaptionSp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}
