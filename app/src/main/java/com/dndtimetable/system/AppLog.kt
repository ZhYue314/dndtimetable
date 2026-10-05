package com.dndtimetable.system

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 可导出的调试日志：logcat 照常输出；按档位（运行自检页「调试日志」）把同一条日志追加落盘，
 * 用户导出文件发给开发者即可定位问题。单线程异步写，写失败静默（日志不能反过来拖垮应用）。
 * 另有操作日志 [a]：**无条件落盘**（档位只管 D/W/E 调试日志）——「用户做了什么」
 * （进页面/点按钮/授权/改设置）是排障第一现场，任何时候都要留痕。
 * ponytail: 单文件 512KB 滚动一次（old），导出 = old + 当前；再讲究就上日志库。
 */
object AppLog {

    enum class Level {
        /** 不落盘（logcat 不受影响；操作日志 [a] 仍落盘）。 */
        OFF,
        /** 只落 E。 */
        ERR,
        /** D/W/E 全落。 */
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
    private val io = Executors.newSingleThreadExecutor()

    /** Application.onCreate 最先调用；此前的日志只进 logcat。 */
    fun init(context: Context) {
        file = File(context.filesDir, "applog.txt")
        old = File(context.filesDir, "applog.old.txt")
        val prefs = context.getSharedPreferences("applog", Context.MODE_PRIVATE)
        // 档位从未设置过 → 默认「详细」：新装用户从首次打开（引导/授权过程）就开始记录，
        // 供解析各 ROM 的授权方式与结果；帮助流程完成时会显式写成 OFF（见 configured），
        // 用户之后在诊断页调过档位则永远不再自动改。
        // 不做定时清理：文件有 512KB×2 滚动上限（写满自动滚出最旧内容），不会无限变大；
        // 需要清空时用运行自检页的「清空日志」按钮。
        level = runCatching {
            prefs.getString("level", null)?.let { Level.valueOf(it) } ?: Level.ALL
        }.getOrDefault(Level.OFF)
    }

    /** 档位是否被显式设置过（false = 还在用默认「详细」；帮助完成/老用户升级据此自动关闭详细日志）。 */
    fun configured(context: Context): Boolean = runCatching {
        context.getSharedPreferences("applog", Context.MODE_PRIVATE).contains("level")
    }.getOrDefault(true)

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
     * 用户操作日志（进页面 / 点按钮 / 授权 / 改设置……）：始终落盘，不受档位影响。
     * 导出日志即可还原「用户做了什么」；tag 固定 [ACTION_TAG] 便于 grep。
     */
    fun a(msg: String) {
        Log.i(ACTION_TAG, msg)
        rec('A', ACTION_TAG, msg.take(MAX_MSG), force = true)
    }

    private fun rec(lv: Char, tag: String, msg: String, force: Boolean = false) {
        val f = file ?: return
        val need = when (level) {
            Level.OFF -> false
            Level.ERR -> lv == 'E'
            Level.ALL -> true
        }
        if (!force && !need) return
        io.execute {
            runCatching {
                if (f.length() > MAX_BYTES) old?.let { o -> o.delete(); f.renameTo(o) }
                val ts = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
                f.appendText("$ts $lv/$tag: $msg\n")
            }
        }
    }

    /** 导出内容（old + 当前）；无日志返回空串。 */
    fun exportText(): String = runCatching {
        listOfNotNull(old?.takeIf { it.exists() }, file?.takeIf { it.exists() })
            .joinToString("") { it.readText() }
    }.getOrDefault("")

    fun sizeBytes(): Long = runCatching {
        (old?.takeIf { it.exists() }?.length() ?: 0L) + (file?.takeIf { it.exists() }?.length() ?: 0L)
    }.getOrDefault(0L)

    fun clear() {
        io.execute { runCatching { old?.delete(); file?.delete() } }
    }
}
