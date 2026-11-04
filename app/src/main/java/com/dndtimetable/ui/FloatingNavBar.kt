package com.dndtimetable.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Assignment
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 悬浮底部导航：胶囊 + 项目同款 14dp 圆角方形选中块（覆盖图标与文字）。 */
@Composable
internal fun FloatingNavBar(selected: Screen, onSelect: (Screen) -> Unit, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth().height(58.dp),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 2.dp,
        shadowElevation = 8.dp
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val itemWidth = maxWidth / TopTabs.size
            val selectedIndex = TopTabs.indexOf(selected).coerceAtLeast(0)
            // 选中块单实例：切换 tab 时平滑滑到目标区间（底栏滑动切页也跟着滑）
            val indicatorOffset by animateDpAsState(
                targetValue = itemWidth * selectedIndex,
                animationSpec = tween(260, easing = FastOutSlowInEasing),
                label = "navIndicator"
            )
            // 四边留白一致（各 4dp）：选中块略小于胶囊，且不贴左/右/上/下任何一边
            Box(
                Modifier.offset(x = indicatorOffset)
                    .width(itemWidth)
                    .fillMaxHeight()
                    .padding(4.dp)
                    .background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(14.dp))
            )
            val latest = rememberUpdatedState(selected)
            Row(
                Modifier.fillMaxSize().pointerInput(itemWidth) {
                    // 底栏横向滑动切页：手指在哪个 tab 区间就切到哪个
                    detectHorizontalDragGestures(
                        onDragStart = {},
                        onDragEnd = {}
                    ) { change, _ ->
                        val idx = (change.position.x / itemWidth.toPx()).toInt()
                            .coerceIn(0, TopTabs.lastIndex)
                        val target = TopTabs[idx]
                        if (target != latest.value) onSelect(target)
                    }
                },
                verticalAlignment = Alignment.CenterVertically
            ) {
                TopTabs.forEach { tab ->
                    val sel = tab == selected
                    Box(
                        Modifier.weight(1f).fillMaxHeight().clickable { onSelect(tab) },
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(
                                tabIcon(tab), contentDescription = null,
                                modifier = Modifier.size(20.dp),
                                tint = if (sel) MaterialTheme.colorScheme.onSecondaryContainer
                                else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                tabLabel(tab), fontSize = 10.sp,
                                color = if (sel) MaterialTheme.colorScheme.onSecondaryContainer
                                else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

internal fun tabLabel(tab: Screen): String = when (tab) {
    Screen.Homework -> "作业"
    Screen.Home -> "首页"
    Screen.Courses -> "课表"
    else -> "设置"
}

internal fun tabIcon(tab: Screen): ImageVector = when (tab) {
    Screen.Homework -> Icons.AutoMirrored.Rounded.Assignment
    Screen.Home -> Icons.Rounded.Home
    Screen.Courses -> Icons.Rounded.DateRange
    else -> Icons.Rounded.Settings
}
