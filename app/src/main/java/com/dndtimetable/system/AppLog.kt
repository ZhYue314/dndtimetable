package com.dndtimetable.system

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 可导出的调试日志：logcat 照常输出；档位开关（运行自检页「调试日志」）控制落盘——
 * 「开启」=详细全记（D/W/E + 操作日志），「关闭」= 一行都不落盘。用户导出文件发给开发者即可定位问题。
 * 单线程异步写，写失败静默（日志不能反过来拖垮应用）。
 * ponytail: 单文件 512KB 滚动一次（old），导出 = old + 当前；再讲究就上日志库。
 */
object AppLog {

    enum class Level {
        /** 完全关闭：任何日志（含操作日志）都不落盘（logcat 不受影响）。 */
        OFF,
        /** 只落 E。 */
        ERR,
        /** D/W/E + 操作日志全落。 */
        ALL
    }

    @Volatile
    var level: Level = Level.OFF
        private set

    private const val MAX_BYTES = 512_000L
    private const val ACTION_TAG = "ACTION"
    private const val MAX_MSG = 600
    private var file: File? = null
    private var old: File? = null
    private var header = ""
    private val io = Executors.newSingleThreadExecutor()

    /** Application.onCreate 最先调用；此前的日志只进 logcat。 */
    fun init(context: Context) {
        file = File(context.filesDir, "applog.txt")
        old = File(context.filesDir, "applog.old.txt")
        // 导出文件头：机型/系统版本/App 版本/ROM 族——单独发一份日志也能定位机型适配问题
        header = runCatching {
            val ver = context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?"
            "设备: ${Build.MANUFACTURER} ${Build.MODEL} | Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) | ROM: ${detectRomFamily().label} | 版本: $ver"
        }.getOrDefault("")
        val prefs = context.getSharedPreferences("applog", Context.MODE_PRIVATE)
        // 档位从未设置过 → 默认「详细」（操作/错误/调试全记）；用户在诊断页开关后以保存值为准。
        // 不做定时清理：文件有 512KB×2 滚动上限（写满自动滚出最旧内容），不会无限变大；
        // 需要清空时用运行自检页的「清空日志」按钮。
        level = runCatching {
            prefs.getString("level", null)?.let { Level.valueOf(it) } ?: Level.ALL
        }.getOrDefault(Level.OFF)
    }

    fun setLevel(context: Context, l: Level) {
        level = l
        runCatching {
            context.getSharedPreferences("applog", Context.MODE_PRIVATE)
                .edit().putString("level", l.name).apply()
        }
    }

    fun d(tag: String, msg: String) {
        Log.d(tag, msg)
        rec('D', tag, msg)
    }

    fun w(tag: String, msg: String, tr: Throwable? = null) {
        Log.w(tag, msg, tr)
        rec('W', tag, if (tr == null) msg else "$msg ($tr)")
    }

    fun e(tag: String, msg: String, tr: Throwable? = null) {
        Log.e(tag, msg, tr)
        rec('E', tag, if (tr == null) msg else "$msg ($tr)")
    }

    /**
     * 用户操作日志（进页面 / 点按钮 / 授权 / 改设置……）：档位「开启」时落盘，「关闭」时不落盘。
     * tag 固定 [ACTION_TAG] 便于 grep。
     */
    fun a(msg: String) {
        Log.i(ACTION_TAG, msg)
        rec('A', ACTION_TAG, msg.take(MAX_MSG), force = true)
    }

    private fun rec(lv: Char, tag: String, msg: String, force: Boolean = false) {
        val f = file ?: return
        if (level == Level.OFF) return   // 关闭 = 一行都不落盘（含操作日志）
        val need = level == Level.ALL || lv == 'E'
        if (!force && !need) return
        io.execute {
            runCatching {
                if (f.length() > MAX_BYTES) old?.let { o -> o.delete(); f.renameTo(o) }
                val ts = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
                f.appendText("$ts $lv/$tag: $msg\n")
            }
        }
    }

    /**
     * 导出为 Markdown：标题 + 设备/版本信息 + 导出时间与档位 + 日志代码块（```log 围栏）。
     * 结构化后对模型/渲染都更友好；无日志返回空串（调用方按空给"暂无日志"）。
     */
    fun exportText(): String = runCatching {
        val body = listOfNotNull(old?.takeIf { it.exists() }, file?.takeIf { it.exists() })
            .joinToString("") { it.readText() }
        if (body.isEmpty()) return@runCatching ""
        val exported = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val lv = when (level) { Level.OFF -> "关闭"; Level.ERR -> "仅错误"; Level.ALL -> "开启" }
        "# 免打扰课表导出日志\n\n- $header\n- 导出: $exported | 日志档位: $lv\n\n```log\n$body```\n"
    }.getOrDefault("")

    fun sizeBytes(): Long = runCatching {
        (old?.takeIf { it.exists() }?.length() ?: 0L) + (file?.takeIf { it.exists() }?.length() ?: 0L)
    }.getOrDefault(0L)

    fun clear() {
        io.execute { runCatching { old?.delete(); file?.delete() } }
    }
}
