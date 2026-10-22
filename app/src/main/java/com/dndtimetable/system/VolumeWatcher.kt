package com.dndtimetable.system

import com.dndtimetable.system.AppLog

import android.content.Context
import android.database.ContentObserver
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings

/**
 * 一次「自身改媒体音量/静音」的预期结果：窗口内观察到这个状态就认为回调是自己引发的，
 * 只刷新基线、不重断言（避免 mute → 回调检出变化 → 再 mute 的自我拉锯）。
 */
internal data class SelfOpExpectation(val volume: Int?, val muted: Boolean?, val untilMs: Long)

/** 观测到的音量/静音状态是否命中任一自身操作预期（纯逻辑，可 JVM 单测）。 */
internal fun matchesSelfOperation(
    expectations: List<SelfOpExpectation>,
    volume: Int,
    muted: Boolean,
    nowMs: Long
): Boolean = expectations.any { exp ->
    nowMs < exp.untilMs &&
        (exp.volume == null || exp.volume == volume) &&
        (exp.muted == null || exp.muted == muted)
}

/**
 * 课中音量变化的兜底：用户按音量键（或系统/其它应用改媒体音量）可能解除静音标记，
 * 而音量变化不会触发 `AudioDeviceCallback`（那只管音频路由）——此前这类"解除"无人接管，
 * 本节课会一直不屏蔽（评审 P1-4）。
 *
 * 只监听公开的 `Settings.System` 内容变化（不依赖隐藏广播），且**仅在会话激活期间注册**
 * （start() 注册、end()/会话结束时注销），把开销限制在课内；
 * 检测到音量值或静音状态相对基线发生变化时，交给 [SilentExecutor.reapplyMediaMute] 按当前路由重断言
 * （戴耳机时内部放行、不动耳机音量；不戴耳机时把扬声器重新屏蔽——课上锁死外放是预期行为）。
 *
 * 自身操作抑制：[SilentExecutor] 每次改媒体静音/音量前调用 [markSelfOperation] 并声明预期结果；
 * 随后回调若与预期一致 → 视为自己引发的，只刷新基线；**与预期不一致（如用户马上按音量键）
 * 仍然照常重断言**——既消掉自我拉锯，又不放过真实的用户操作。
 * 实测旧日志 68 次音量变化里 40 次紧邻自身 setStreamMute，即这类回声。
 */
object VolumeWatcher {

    /** 自身操作预期的有效期（覆盖系统回调与 250ms 重试读回；单独一次调音量远小于该窗口）。 */
    private const val SELF_OP_WINDOW_MS = 1_500L
    private const val MAX_EXPECTATIONS = 8

    private var observer: ContentObserver? = null
    private var appContext: Context? = null
    private var lastVolume = -1
    private var lastMuted = false
    private val expectationLock = Any()
    @Volatile private var expectations: List<SelfOpExpectation> = emptyList()

    /**
     * [SilentExecutor] 改媒体静音/音量前调用，声明这次操作预期改成的状态。
     * 之后窗口内观测到与该状态一致的回调 → 判定为自身操作，不再连环重断言。
     */
    fun markSelfOperation(expectedVolume: Int? = null, expectedMuted: Boolean? = null) {
        val now = SystemClock.elapsedRealtime()
        synchronized(expectationLock) {
            val alive = expectations.filter { it.untilMs > now }.takeLast(MAX_EXPECTATIONS - 1)
            expectations = alive + SelfOpExpectation(expectedVolume, expectedMuted, now + SELF_OP_WINDOW_MS)
        }
    }

    fun start(context: Context) {
        if (observer != null) return
        val app = context.applicationContext
        val audio = app.getSystemService(AudioManager::class.java)
        lastVolume = runCatching { audio.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(-1)
        lastMuted = runCatching { audio.isStreamMute(AudioManager.STREAM_MUSIC) }.getOrDefault(false)
        val o = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                runCatching { checkAndReassert(app) }
            }
        }
        runCatching { app.contentResolver.registerContentObserver(Settings.System.CONTENT_URI, true, o) }
        observer = o
        appContext = app
        AppLog.d("dndtimetable", "VolumeWatcher: 会话内开始监听音量变化（基线 vol=$lastVolume mute=$lastMuted）")
    }

    fun stop() {
        val o = observer ?: return
        val app = appContext
        observer = null
        appContext = null
        if (app != null) runCatching { app.contentResolver.unregisterContentObserver(o) }
        AppLog.d("dndtimetable", "VolumeWatcher: 停止监听音量变化")
    }

    private fun checkAndReassert(app: Context) {
        val store = DndStateStore(app)
        if (store.loadFilter() == null || store.isSessionStale()) {
            stop()   // 会话已结束：顺手注销，避免空转
            return
        }
        if (!store.loadAppliedMedia()) return
        val audio = app.getSystemService(AudioManager::class.java)
        val vol = runCatching { audio.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(lastVolume)
        val muted = runCatching { audio.isStreamMute(AudioManager.STREAM_MUSIC) }.getOrDefault(lastMuted)
        if (vol == lastVolume && muted == lastMuted) return   // 与音量无关的系统设置变化：忽略
        if (matchesSelfOperation(expectations, vol, muted, SystemClock.elapsedRealtime())) {
            // 自身操作触发的回声：刷新基线即可，不再重断言
            lastVolume = vol
            lastMuted = muted
            return
        }
        AppLog.w(
            "dndtimetable",
            "VolumeWatcher: 检出音量变化 vol=$lastVolume→$vol mute=$lastMuted→$muted，重断言媒体屏蔽"
        )
        lastVolume = vol
        lastMuted = muted
        SilentExecutor.reapplyMediaMute(app)
    }
}
