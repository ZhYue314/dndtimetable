package com.dndtimetable.ui

import com.dndtimetable.data.db.Course
import com.dndtimetable.data.db.CourseDndRule
import com.dndtimetable.data.db.Semester
import com.dndtimetable.data.db.SpecialDate
import com.dndtimetable.system.UpdateChecker

data class HomeStatus(
    val dndGranted: Boolean,
    val silentNow: Boolean,
    val nextText: String?,
    val todayCourses: List<Course>,
    val tomorrowCourses: List<Course> = emptyList(),
    val currentCourse: String?,
    val hasSemester: Boolean,
    val loaded: Boolean = false,
    /** 刷新序号：refresh() 递增，使状态在权限等非 Flow 数据变化时也重发（StateFlow 按 equals 去重）。 */
    val refreshSeq: Int = 0
)

internal data class Snapshot(
    val c: List<Course>, val s: Semester?, val sp: List<SpecialDate>,
    val rules: List<CourseDndRule>, val pre: Int = 0, val post: Int = 0
)

/** 首页按钮是否应「开启」：按钮 = 本 App 静音会话开关——无会话→打开（按设置模式），有会话→关闭（自动判定保留/不保留）。 */
internal fun toggleShouldStart(sessionActive: Boolean): Boolean = !sessionActive

/** 应用内更新阶段。 */
enum class UpdatePhase { IDLE, CHECKING, READY, LATEST, FAILED, DOWNLOADING }

/** 更新弹窗的一个候选（0~2 个：正式/测试各一，按版本降序）。 */
data class UpdateOption(
    val version: String,
    /** 更新说明（弹窗展示；拉取失败为 null）。 */
    val notes: String? = null,
    /** 来源仓库（构造下载地址、补拉说明、日志用）。 */
    val repo: String = UpdateChecker.REPO,
    val isTest: Boolean = false,
    /** 清单给的 APK 大小/哈希（下载后校验，GitHub 源没有则为 null）。 */
    val size: Long? = null,
    val sha256: String? = null
)

/** 应用更新检查状态（启动延时静默查；有新版本弹更新窗，关于页「检查更新」行展示并触发下载安装）。 */
data class UpdateState(
    val phase: UpdatePhase = UpdatePhase.IDLE,
    /** 当前已安装版本（弹窗展示"当前版本"）。 */
    val current: String? = null,
    val options: List<UpdateOption> = emptyList(),
    /** 检查序号：每次 checkUpdate 递增。弹窗按它重置"本次已关闭"——手动点检查更新能重新弹。 */
    val checkSeq: Int = 0,
    /** 下载进度 0f..1f（仅 DOWNLOADING 阶段有意义；服务器没给总大小时为 null → 显示不确定进度条）。 */
    val progress: Float? = null
)

/**
 * 三项权限的 UI 快照：refresh()（每次 onResume / 授权返回必走）统一重查后下发。
 * 各权限页直接收集它，不再在组合里各自 checkSelfPermission——授权返回刷新有日志保证，状态必达。
 */
data class PermUi(val dnd: Boolean = false, val exact: Boolean = false, val notif: Boolean = false)
