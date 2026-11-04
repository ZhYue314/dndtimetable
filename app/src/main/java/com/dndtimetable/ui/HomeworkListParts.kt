@file:OptIn(ExperimentalFoundationApi::class)

package com.dndtimetable.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dndtimetable.domain.ArchivedHomework
import com.dndtimetable.domain.DemoHomeworkNames
import com.dndtimetable.domain.DemoNames
import com.dndtimetable.domain.HomeworkBucket
import com.dndtimetable.domain.HomeworkGroup
import com.dndtimetable.domain.HomeworkItem
import com.dndtimetable.domain.HomeworkList
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch
import kotlin.math.abs

/** 作业列表/详情加载时的旋转刷新图标（M93）：不加载时完全不动画，避免常驻重绘。 */
@Composable
internal fun SpinningRefreshIcon(spinning: Boolean, tint: Color) {
    if (!spinning) {
        Icon(Icons.Rounded.Refresh, contentDescription = "刷新", tint = tint, modifier = Modifier.size(20.dp))
        return
    }
    val spin = rememberInfiniteTransition(label = "refresh-spin")
    val angle by spin.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "refresh-angle"
    )
    Icon(
        Icons.Rounded.Refresh,
        contentDescription = "刷新中",
        tint = tint,
        modifier = Modifier.size(20.dp).rotate(angle)
    )
}

/**
 * 列表主体（M100）：状态分组（待提交/已完成/未完成）→ 课程分组（整门课，左滑归档）→ 历史（可恢复）。
 * 分组标题单层吸顶——当前浏览到哪个分组，哪个分组的标题就固定在顶部；下一分组标题滚动到顶部时替换它。
 */
@Composable
internal fun HomeworkListBody(
    header: @Composable () -> Unit,
    groups: List<HomeworkGroup>,
    expanded: Set<String>,
    loading: Boolean,
    nowMs: Long,
    listState: LazyListState,
    historyCourses: List<String>,
    historyItems: List<ArchivedHomework>,
    historyCounts: Map<String, Int>,
    historyAutoCourses: Set<String>,
    historyOpen: Boolean,
    /** 演示模式：课名/作业名显示层替换（null=关闭）；归档/恢复回调仍收真实名称。 */
    demo: DemoNames? = null,
    demoHomework: DemoHomeworkNames? = null,
    onToggle: (String) -> Unit,
    onToggleHistory: () -> Unit,
    onRefresh: () -> Unit,
    onOpenBrowser: () -> Unit,
    onOpenDetail: (HomeworkItem) -> Unit,
    onArchiveCourse: (String) -> Unit,
    onArchiveItem: (HomeworkItem) -> Unit,
    onRestoreCourse: (String) -> Unit,
    onRestoreItem: (ArchivedHomework) -> Unit,
    onManualizeAutoCourse: (String) -> Unit,
    onRestoreAll: () -> Unit
) {
    LazyColumn(
        Modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp)
    ) {
        item(key = "header") { header() }
        if (groups.isEmpty()) {
            item(key = "empty") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                    Text(
                        if (loading) "正在读取作业…" else "没读到作业列表",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 13.sp
                    )
                    if (!loading) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button({ onRefresh() }) { Text("重试") }
                            OutlinedButton({ onOpenBrowser() }) { Text("用浏览器打开") }
                        }
                    }
                }
            }
        } else {
            groups.forEach { group ->
                val open = group.key in expanded
                stickyHeader(key = "gh_${group.key}") {
                    if (group.isCourse) {
                        // 课程行右滑 = 整门课归档（该课作业在状态分组里也一起消失，进「历史」）
                        SwipeToArchive(onArchive = { onArchiveCourse(group.course) }) {
                            HomeworkGroupHeader(
                                group = group,
                                demo = demo,
                                expanded = open,
                                onToggle = { onToggle(group.key) },
                                hint = "右滑归档"
                            )
                        }
                    } else {
                        HomeworkGroupHeader(
                            group = group,
                            demo = demo,
                            expanded = open,
                            onToggle = { onToggle(group.key) }
                        )
                    }
                }
                item(key = "gc_${group.key}") {
                    AnimatedVisibility(
                        visible = open,
                        enter = expandVertically(animationSpec = tween(200)),
                        exit = shrinkVertically(animationSpec = tween(160))
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(bottom = 4.dp)
                        ) {
                            group.items.forEach { item ->
                                key(item.key) {
                                    if (group.bucket == HomeworkBucket.PENDING) {
                                        // 待提交卡片右滑 = 只归档这一条作业
                                        SwipeToArchive(onArchive = { onArchiveItem(item) }) {
                                            HomeworkRow(item, nowMs, onOpenDetail, demo, demoHomework)
                                        }
                                    } else {
                                        HomeworkRow(item, nowMs, onOpenDetail, demo, demoHomework)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        // 历史：归档的课程 + 归档的作业，点「恢复」回到上面的列表
        item(key = "history_header") {
            HistoryHeader(
                count = historyCourses.size + historyItems.size,
                expanded = historyOpen,
                onToggle = onToggleHistory,
                onRestoreAll = onRestoreAll
            )
        }
        item(key = "history_content") {
            AnimatedVisibility(
                visible = historyOpen,
                enter = expandVertically(animationSpec = tween(200)),
                exit = shrinkVertically(animationSpec = tween(160))
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(bottom = 8.dp)
                ) {
                    if (historyCourses.isEmpty() && historyItems.isEmpty()) {
                        Text("暂无归档", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    historyCourses.forEach { course ->
                        val n = historyCounts[course] ?: 0
                        val auto = course in historyAutoCourses
                        val row: @Composable () -> Unit = {
                            HistoryRow(
                                title = demo?.courseName(course) ?: course,
                                subtitle = when {
                                    auto -> "自动归档 · 没作业（7天查一次，右滑不再查）"
                                    n > 0 -> "课程 · 当前 $n 项"
                                    else -> "课程 · 手动归档（暂无作业）"
                                },
                                onRestore = { onRestoreCourse(course) }
                            )
                        }
                        if (auto) {
                            // M107：自动归档的课程再右滑 = 改成手动归档（之后不再抓取，也不复查）
                            SwipeToArchive(onArchive = { onManualizeAutoCourse(course) }, label = "手动归档") { row() }
                        } else {
                            row()
                        }
                    }
                    historyItems.forEach { a ->
                        HistoryRow(
                            title = (demoHomework?.title(a.course, a.title) ?: a.title).ifBlank { "（未命名作业）" },
                            subtitle = listOfNotNull(
                                demo?.courseName(a.course)?.takeIf { it.isNotBlank() },
                                "已归档作业"
                            ).joinToString(" · "),
                            onRestore = { onRestoreItem(a) }
                        )
                    }
                }
            }
        }
    }
}

/** 分组栏：标题在左，数量与展开指示（› 旋转）在右；作为吸附头时铺满整行背景。 */
@Composable
private fun HomeworkGroupHeader(
    group: HomeworkGroup,
    demo: DemoNames? = null,
    expanded: Boolean,
    onToggle: () -> Unit,
    hint: String = ""
) {
    val rotation by animateFloatAsState(if (expanded) 90f else 0f, label = "groupChevron")
    Row(
        Modifier.fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .clickable { onToggle() }
            .padding(horizontal = 2.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            if (group.isCourse) demo?.courseName(group.course) ?: group.title else group.title,
            Modifier.weight(1f),
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (hint.isNotBlank()) {
            Text(hint, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f))
            Spacer(Modifier.size(6.dp))
        }
        Text("${group.items.size} 项", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.size(6.dp))
        Text("›", fontSize = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.rotate(rotation))
    }
}

/**
 * M102：右滑归档容器——只有「明确横向拖够距离」才归档，竖着上下滑永远不会误触发。
 *
 * 与上一版（M3 SwipeToDismissBox）的区别：
 * - 不看速度：快速上/下滚动时手指带一点点横向速度，M3 会按 fling 直接判成「已滑走」，
 *   这就是「上下滑误归档」的根源；这里只认**位移**（横向拖过行宽 38% 松手才归档）；
 * - 先判方向：横向位移没超过 touchSlop 前不接管；一旦竖向位移更大就直接放弃，把事件留给列表滚动；
 * - 左滑不接管（左滑是翻页手势）。
 */
@Composable
private fun SwipeToArchive(
    onArchive: () -> Unit,
    label: String = "归档",
    content: @Composable () -> Unit
) {
    var rowWidthPx by remember { mutableIntStateOf(0) }
    var offsetX by remember { mutableFloatStateOf(0f) }
    var settleJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val settleScope = rememberCoroutineScope()
    val thresholdPx = rowWidthPx * 0.38f

    Box(Modifier.fillMaxWidth().onSizeChanged { rowWidthPx = it.width }) {
        // 左端「归档」药丸：随右滑距离渐显（只在拖动时出现，静止时完全不占视觉）
        Row(
            Modifier
                .align(Alignment.CenterStart)
                .padding(start = 18.dp)
                .graphicsLayer {
                    val p = if (thresholdPx > 0f) (offsetX / thresholdPx).coerceIn(0f, 1f) else 0f
                    alpha = p
                    translationX = -(1f - p) * 20.dp.toPx()
                }
                .clip(RoundedCornerShape(50))
                .background(MaterialTheme.colorScheme.errorContainer)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Rounded.Archive,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.size(17.dp)
            )
            Spacer(Modifier.size(6.dp))
            Text(
                label,
                color = MaterialTheme.colorScheme.onErrorContainer,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        Box(
            Modifier
                .fillMaxWidth()
                .graphicsLayer { translationX = offsetX }
                .pointerInput(rowWidthPx) {
                    if (rowWidthPx <= 0) return@pointerInput
                    val threshold = rowWidthPx * 0.38f
                    val touchSlop = viewConfiguration.touchSlop
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        var dx = 0f
                        var dy = 0f
                        var claimed = false
                        var abandoned = false
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            val delta = change.positionChangeIgnoreConsumed()
                            dx += delta.x
                            dy += delta.y
                            if (!claimed) {
                                // 竖向优先：先竖起来就交还列表滚动（上下滑不可能是归档）
                                if (abs(dy) > touchSlop && abs(dy) >= abs(dx)) {
                                    abandoned = true
                                    break
                                }
                                if (abs(dx) > touchSlop) {
                                    // 横向够明显、且明显比竖向大才接管；左滑交给翻页手势
                                    if (dx > 0f && abs(dx) > abs(dy) * 1.5f) {
                                        claimed = true
                                    } else {
                                        abandoned = true
                                        break
                                    }
                                }
                            } else {
                                change.consume()
                                offsetX = (offsetX + delta.x).coerceIn(0f, rowWidthPx.toFloat())
                            }
                        }
                        if (claimed && offsetX >= threshold) {
                            offsetX = 0f   // 这一行马上消失，先把位移归零，避免下一项继承
                            onArchive()
                        } else if (claimed) {
                            settleJob?.cancel()
                            settleJob = settleScope.launch {
                                androidx.compose.animation.core.animate(
                                    offsetX,
                                    0f,
                                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow)
                                ) { v, _ ->
                                    offsetX = v
                                }
                            }
                        } else if (abandoned) {
                            offsetX = 0f
                        }
                    }
                }
        ) {
            content()
        }
    }
}

/** 历史栏（最后一行）：点开看归档的课程/作业，可逐条恢复；有归档时右侧给「全部恢复」。 */
@Composable
private fun HistoryHeader(count: Int, expanded: Boolean, onToggle: () -> Unit, onRestoreAll: () -> Unit) {
    val rotation by animateFloatAsState(if (expanded) 90f else 0f, label = "historyChevron")
    Row(
        Modifier.fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .clickable { onToggle() }
            .padding(horizontal = 2.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("已归档", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.weight(1f))
        if (count > 0) {
            Text(
                "全部恢复",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { onRestoreAll() }
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            )
            Spacer(Modifier.size(4.dp))
        }
        Text("$count 项", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.size(6.dp))
        Text("›", fontSize = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.rotate(rotation))
    }
}

/** 历史条目：标题 + 说明 + 「恢复」。 */
@Composable
private fun HistoryRow(title: String, subtitle: String, onRestore: () -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (subtitle.isNotBlank()) {
                    Text(subtitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            TextButton(onRestore) { Text("恢复", fontSize = 13.sp) }
        }
    }
}

@Composable
private fun HomeworkRow(
    item: HomeworkItem,
    nowMs: Long,
    onOpen: (HomeworkItem) -> Unit,
    demo: DemoNames? = null,
    demoHomework: DemoHomeworkNames? = null
) {
    val rem = HomeworkList.remainingMinutes(item.leftTime, nowMs)
    val badge: Pair<String, Color>? = when {
        !item.finished && rem != null && rem < 0 -> "已截止" to MaterialTheme.colorScheme.onSurfaceVariant
        !item.finished -> "未交" to MaterialTheme.colorScheme.primary
        else -> null
    }
    Card(
        Modifier.fillMaxWidth().clickable { onOpen(item) },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    (demoHomework?.title(item.course, item.title) ?: item.title).ifBlank { "（未命名作业）" },
                    Modifier.weight(1f),
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (badge != null) {
                    Text(badge.first, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = badge.second)
                }
            }
            val sub = listOfNotNull(
                (demo?.courseName(item.course) ?: item.course).takeIf { it.isNotBlank() },
                item.status.takeIf { it.isNotBlank() }
            ).joinToString(" · ")
            if (sub.isNotBlank()) {
                Text(sub, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (item.leftTime.isNotBlank()) {
                val due = HomeworkList.dueText(item.leftTime, nowMs)
                Text(
                    if (due != null) "${item.leftTime} · 截止 $due" else item.leftTime,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** 底部面板标题（学习通 App 风格：灰字居中）。 */
@Composable
internal fun SheetTitle(text: String) {
    Text(
        text,
        Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 14.dp),
        textAlign = TextAlign.Center,
        fontSize = 15.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

/** 底部面板整行选项（上下细分隔线、居中、可点）。 */
@Composable
internal fun SheetRow(text: String, color: Color = Color.Unspecified, onClick: () -> Unit) {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
    Text(
        text,
        Modifier.fillMaxWidth().clickable { onClick() }.padding(vertical = 16.dp),
        textAlign = TextAlign.Center,
        fontSize = 17.sp,
        color = if (color == Color.Unspecified) MaterialTheme.colorScheme.onSurface else color
    )
}

private val TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm")

internal fun formatTime(epochMs: Long): String =
    runCatching {
        Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).format(TIME_FMT)
    }.getOrDefault("—")
