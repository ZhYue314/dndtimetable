package com.dndtimetable.ui

import androidx.compose.runtime.mutableStateOf

/**
 * 键盘（IME）动画结束后的最终高度（px）。
 *
 * 详情 WebView 是软件层渲染，如果像 imePadding 那样逐帧 resize，键盘动画会非常卡；
 * 如果完全不 resize，WebView 又无法正确定位输入法区域（文字/光标错位）。
 * 折中：动画期间不 resize（跟手），等键盘动画结束由 MainActivity 的 WindowInsetsAnimation 回调
 * 写入最终高度，这里只 resize 一次 → 动画快、动画结束后光标位置正确。
 */
object ImeSettledState {
    val bottomPx = mutableStateOf(0)
}
