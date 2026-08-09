package com.rokid.capture.ui.design

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rokid.capture.app.CONSTANT
import com.rokid.capture.ui.theme.NeonGreen
import com.rokid.capture.ui.theme.PitchBlack

/**
 * 全屏 480×640，主内容与线框落在安全区 y=80～560；底部为结构化按键指引。
 */
@Composable
fun BareScreenLayout(
    title: String,
    keyGuide: BareKeyGuide,
    subtitle: String? = null,
    drawSafeAreaFrame: Boolean = true,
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
            )
            BareContentPanel(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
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
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(BareTokens.HeaderH),
        verticalAlignment = Alignment.CenterVertically,
    ) {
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
    }
}

@Composable
fun BareContentPanel(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(modifier = modifier.padding(vertical = 4.dp)) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawRect(
                color = NeonGreen,
                style = Stroke(width = BareTokens.STROKE_NORMAL),
                topLeft = Offset(1f, 1f),
                size = Size(size.width - 2f, size.height - 2f),
            )
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(BareTokens.PanelPad),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(BareTokens.LineGap),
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

/** 居中大字（主状态文案） */
@Composable
fun BareHeroText(
    text: String,
    modifier: Modifier = Modifier,
    hint: String? = null,
) {
    Column(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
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
