package com.dndtimetable.data

import android.content.Context
import com.dndtimetable.domain.HomeworkArchiveState

/**
 * 作业归档落盘（M100）：SharedPreferences 存 JSON 字符串。
 *
 * 单独一个文件（`homework_archive`），和作业缓存（`homework_cache.json`）分开：
 * 归档是用户手动操作，刷新/清缓存/退出登录都不清（恢复入口在作业页「历史」里）。
 */
object HomeworkArchiveStore {

    private const val PREFS = "homework_archive"
    private const val KEY = "state"

    fun load(context: Context): HomeworkArchiveState = runCatching {
        val text = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
        HomeworkArchiveState.decode(text)
    }.getOrDefault(HomeworkArchiveState())

    fun save(context: Context, state: HomeworkArchiveState) {
        runCatching {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY, state.encode()).apply()
        }
    }
}
