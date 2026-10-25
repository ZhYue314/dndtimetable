package com.dndtimetable.ui

import androidx.compose.runtime.mutableStateOf

/**
 * 键盘（IME）高度状态（px）。
 *
 * 详情 WebView 是软件层渲染，如果像 imePadding 那样逐帧 resize，键盘动画会非常卡；
 * 如果完全不 resize，WebView 又无法正确定位输入法区域（文字/光标错位）。
 * 折中：动画期间不 resize（跟手），用 [imeTargetPx] 让页面与键盘动画**同时**开始滚动避让（M80），
 * 动画结束再把最终高度写入 [bottomPx] 做一次校准。
 */
object ImeSettledState {
    /** 键盘动画结束后的最终高度。 */
    val bottomPx = mutableStateOf(0)

    /** 键盘动画目标高度（开场估算，用于和键盘同时滚动；收起为 0）。 */
    val imeTargetPx = mutableStateOf(0)

    /** 上一次键盘最终高度（下次开场用作目标估算）。 */
    val lastImePx = mutableStateOf(0)

    /** 键盘动画时长（ms）：页面滚动/工具条展开据此与键盘同速（M83）。 */
    val imeAnimDurationMs = mutableStateOf(0)
}
