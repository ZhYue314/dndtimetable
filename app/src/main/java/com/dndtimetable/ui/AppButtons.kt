package com.dndtimetable.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonElevation
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Button as M3Button
import androidx.compose.material3.OutlinedButton as M3OutlinedButton
import androidx.compose.material3.TextButton as M3TextButton

/**
 * 统一按钮圆角（视觉一致性）：课表色块/卡片用大 R 角（主题 Shapes.small = 14dp），
 * 而 M3 按钮与分段选项默认是胶囊全圆角——此处用**同名包装函数**把默认形状改为 14dp。
 *
 * com.dndtimetable.ui 各页面已删除对 m3 Button/OutlinedButton/TextButton 的直接导入，
 * 同包声明自动优先，调用处零改动；分段选项统一改用 [segItemShape]。
 * 需要保留胶囊时在调用处显式传 shape 即可（包装不拦截任何能力）。
 */
val buttonShape: Shape = RoundedCornerShape(14.dp)

@Composable
fun Button(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = buttonShape,
    colors: ButtonColors = ButtonDefaults.buttonColors(),
    elevation: ButtonElevation? = ButtonDefaults.buttonElevation(),
    border: BorderStroke? = null,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit
) = M3Button(
    onClick = onClick,
    modifier = modifier,
    enabled = enabled,
    shape = shape,
    colors = colors,
    elevation = elevation,
    border = border,
    contentPadding = contentPadding,
    interactionSource = interactionSource,
    content = content
)

@Composable
fun OutlinedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = buttonShape,
    colors: ButtonColors = ButtonDefaults.outlinedButtonColors(),
    elevation: ButtonElevation? = null,
    border: BorderStroke? = ButtonDefaults.outlinedButtonBorder(enabled),
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit
) = M3OutlinedButton(
    onClick = onClick,
    modifier = modifier,
    enabled = enabled,
    shape = shape,
    colors = colors,
    elevation = elevation,
    border = border,
    contentPadding = contentPadding,
    interactionSource = interactionSource,
    content = content
)

@Composable
fun TextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = buttonShape,
    colors: ButtonColors = ButtonDefaults.textButtonColors(),
    elevation: ButtonElevation? = null,
    border: BorderStroke? = null,
    contentPadding: PaddingValues = ButtonDefaults.TextButtonContentPadding,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit
) = M3TextButton(
    onClick = onClick,
    modifier = modifier,
    enabled = enabled,
    shape = shape,
    colors = colors,
    elevation = elevation,
    border = border,
    contentPadding = contentPadding,
    interactionSource = interactionSource,
    content = content
)

/** 分段选项（学期/星期/今日这类段按钮）单项形状：胶囊端帽 → 14dp 大 R 角，与按钮/色块统一。 */
@Composable
fun segItemShape(index: Int, count: Int): Shape =
    SegmentedButtonDefaults.itemShape(index, count, RoundedCornerShape(14.dp))

/**
 * 统一样式开关（替代 M3 胶囊开关）：大 R 角矩形轨道 + 方形圆角滑块，与按钮/色块的方块感一致。
 * M3 1.3.0 的 Switch 形状是内部令牌写死的胶囊、未开放参数，故用 toggleable + 动画滑块自绘；
 * 支持 checked/onCheckedChange/modifier/enabled，语义与触摸目标（≥48dp）与原生一致。
 */
@Composable
fun Switch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val track by animateColorAsState(
        targetValue = when {
            checked && enabled -> MaterialTheme.colorScheme.primary
            checked -> MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
            enabled -> MaterialTheme.colorScheme.surfaceContainerHighest
            else -> MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.12f)
        },
        label = "switchTrack"
    )
    val thumb by animateColorAsState(
        targetValue = when {
            !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
            checked -> MaterialTheme.colorScheme.onPrimary
            else -> MaterialTheme.colorScheme.outline
        },
        label = "switchThumb"
    )
    val pos by animateFloatAsState(if (checked) 1f else 0f, label = "switchPos")
    val trackW = 52.dp
    val thumbSize = 24.dp
    val pad = 4.dp
    val travel = trackW - thumbSize - pad * 2
    Box(
        modifier
            .minimumInteractiveComponentSize()
            .size(trackW, 32.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(track)
            .toggleable(value = checked, enabled = enabled, onValueChange = onCheckedChange),
        contentAlignment = Alignment.CenterStart
    ) {
        Box(
            Modifier
                .padding(start = pad)
                .offset { IntOffset((travel * pos).roundToPx(), 0) }
                .size(thumbSize)
                .clip(RoundedCornerShape(8.dp))
                .background(thumb)
        )
    }
}
