package com.dndtimetable.scheduling

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.dndtimetable.system.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        // 开机重排是"重启后到点没静音"排障的关键时间点，必须留痕（A 级）
        AppLog.a("开机重排调度")
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                ScheduleHelper.scheduleNext(context)
            } finally {
                pending.finish()
            }
        }
    }
}
