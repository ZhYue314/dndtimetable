package com.dndtimetable.scheduling

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.dndtimetable.system.AppLog
import com.dndtimetable.system.SilentExecutor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 应用内更新安装完成后重排调度。
 *
 * 系统在 App 更新后会强停旧进程；不同 ROM 对闹钟是否随包替换丢失的处理不一致，
 * 且 `BOOT_COMPLETED` 不会在更新后重放。补一个 `MY_PACKAGE_REPLACED` 接收器属于
 * 低成本兜底：更新完成、用户还没打开 App 时也能把下一次上课闹钟排回来。
 */
class PackageReplacedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        AppLog.a("更新完成，重排调度与还原残留状态")
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                // 更新前若正处于静音会话中，安装会杀掉进程导致还原中断：先补自愈，再重排
                runCatching { SilentExecutor.healPendingEnd(context) }
                ScheduleHelper.scheduleNext(context)
            } catch (e: Exception) {
                AppLog.e("dndtimetable", "更新后重排调度失败", e)
            } finally {
                pending.finish()
            }
        }
    }
}
