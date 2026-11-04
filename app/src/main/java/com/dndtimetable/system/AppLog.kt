package com.dndtimetable.system

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 可导出的调试日志：logcat 照常输出；档位开关（运行自检页「调试日志」）控制落盘——
 * 「开启」=详细全记（D/W/E + 操作日志），「关闭」= 一行都不落盘。用户导出文件发给开发者即可定位问题。
 * 单线程异步写，写失败静默（日志不能反过来拖垮应用）。
 *
 * 写入端去重：连续出现的**完全相同**日志（level/tag/消息全等、间隔 ≤2s）只写第一条，run 结束时
 * 补一条「连续重复 N 次（首末时间），已合并」——直接在落盘时减少重复量，且不合并参数不同的日志
 * （参数级聚合只放在导出摘要，完整原文始终可查）。ACTION 操作日志与 E 级错误不参与折叠。
 *
 * 级别约定（导出/过滤依赖它，别再拿 W 记普通过程信息）：
 * - D：正常流程细节（高频、量大；出问题定位用，导出摘要会按模板聚合）；
 * - W：降级 / 异常 / 需要人关注的用户干预（每次出现都值得看，摘要里逐条保留）；
 * - E：错误（异常、失败堆栈；档位「仅错误」只落 E）。
 *
 * ponytail: 单文件 512KB 滚动一次（old），导出 = old + 当前；再讲究就上日志库。
 * 导出支持两种视图：完整原文（[exportText]）与精简摘要（[exportDigestText]，见 [LogDigest]）。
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
    private val burstDeduper = LogBurstDeduper()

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
        io.execute { runCatching { burstDeduper.reset() } }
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
        if (level == Level.OFF) return   // 关闭档位：不落盘就不再截断分配（logcat 照常）
        rec('A', ACTION_TAG, msg.take(MAX_MSG), force = true)
    }

    private fun rec(lv: Char, tag: String, msg: String, force: Boolean = false) {
        val f = file ?: return
        if (level == Level.OFF) return   // 关闭 = 一行都不落盘（含操作日志）
        val need = level == Level.ALL || lv == 'E'
        if (!force && !need) return
        io.execute {
            runCatching {
                val now = System.currentTimeMillis()
                // ACTION/E 不折叠（操作时间线、错误逐条保留），但要把进行中的折叠 run 收尾
                val repeat: LogBurstDeduper.Repeat?
                val suppressed: Boolean
                if (lv == 'A' || lv == 'E') {
                    repeat = burstDeduper.flush()
                    suppressed = false
                } else {
                    val decision = burstDeduper.accept(now, lv, tag, msg)
                    repeat = decision.first
                    suppressed = decision.second
                }
                repeat?.let { writeRepeat(f, it) }
                if (!suppressed) writeLine(f, now, lv, tag, msg)
            }
        }
    }

    /** 追加一行日志（滚动检查 + 时间戳），只允许在 [io] 单线程里调用。 */
    private fun writeLine(f: File, tsMs: Long, lv: Char, tag: String, msg: String) {
        if (f.length() > MAX_BYTES) old?.let { o -> o.delete(); f.renameTo(o) }
        f.appendText("${tsText(tsMs)} $lv/$tag: $msg\n")
    }

    /** 连续重复 run 的收尾说明（首条已正常落盘，这里只补"还重复了多少次"与时间范围）。 */
    private fun writeRepeat(f: File, r: LogBurstDeduper.Repeat) {
        if (f.length() > MAX_BYTES) old?.let { o -> o.delete(); f.renameTo(o) }
        f.appendText(
            "${tsText(r.lastTs)} ${r.level}/${r.tag}: " +
                "【上一条相同日志连续重复 ${r.count - 1} 次（${tsText(r.firstTs)} ~ ${tsText(r.lastTs)}），已合并】\n"
        )
    }

    /** 落盘时间戳格式化器：SimpleDateFormat 非线程安全，这里只在 [io] 单线程里用，缓存一份避免每行 new。 */
    private val tsFormat = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    private fun tsText(tsMs: Long): String = tsFormat.format(Date(tsMs))

    /**
     * 导出为 Markdown（完整原文）：标题 + 设备/版本信息 + 导出时间/区间 + 日志代码块（```log 围栏）。
     * 排障第一手证据，不做任何压缩；无日志返回空串（调用方按空给"暂无日志"）。
     */
    fun exportText(): String = runCatching {
        val body = exportBody()
        if (body.isEmpty()) return@runCatching ""
        val exported = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val lv = levelLabel()
        "# 免打扰课表导出日志\n\n- $header\n- 导出: $exported | 日志档位: $lv\n" +
            rangeLine(body) + "- 说明: 完整原始日志（未压缩；old + 当前两段拼接）\n\n```log\n$body```\n"
    }.getOrDefault("")

    /**
     * 导出为 Markdown（精简摘要）：操作日志/异常逐条保留，其余按「天 + 消息模板」聚合，
     * 保留次数与首末时间（见 [LogDigest]）。用于体积敏感/需要快速通读的场景，完整排障仍用 [exportText]。
     */
    fun exportDigestText(): String = runCatching {
        val body = exportBody()
        if (body.isEmpty()) return@runCatching ""
        val digest = LogDigest.summarize(body)
        if (digest.isBlank()) return@runCatching ""
        val exported = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val lv = levelLabel()
        val bodyLines = body.count { it == '\n' }
        val digestLines = digest.count { it == '\n' }
        "# 免打扰课表导出日志（精简摘要）\n\n- $header\n- 导出: $exported | 日志档位: $lv\n" +
            rangeLine(body) +
            "- 原始: $bodyLines 行 / ${body.toByteArray().size} B → 精简: $digestLines 行\n" +
            "- 说明: 操作/异常逐条保留；同类系统日志按天聚合（保留次数与首末时间）；完整原文请用「导出日志」。\n\n" +
            "```text\n$digest```\n"
    }.getOrDefault("")

    /**
     * 取导出正文前先冲掉"连续重复折叠"的待写统计，并在同一写线程里读取 old+当前两文件：
     * 避免与滚动 rename / 异步落盘并发导致漏行或重复。
     * 写线程异常/超时则退回直接读——日志系统不能反过来卡住导出。
     */
    private fun exportBody(): String {
        val viaWriter = runCatching {
            io.submit<String> {
                flushPendingLocked()
                readBodyLocked()
            }.get(5, TimeUnit.SECONDS)
        }.getOrNull()
        if (viaWriter != null) return viaWriter
        return runCatching { readBodyLocked() }.getOrDefault("")
    }

    private fun flushPendingLocked() {
        burstDeduper.flush()?.let { r -> file?.let { writeRepeat(it, r) } }
    }

    private fun readBodyLocked(): String =
        listOfNotNull(old?.takeIf { it.exists() }, file?.takeIf { it.exists() })
            .joinToString("") { it.readText() }

    private fun levelLabel(): String = when (level) {
        Level.OFF -> "关闭"
        Level.ERR -> "仅错误"
        Level.ALL -> "开启"
    }

    /** 导出头部补「日志区间」：logcat 时间戳没有年份，跨段/滚动后靠这行快速定位现场范围。 */
    private fun rangeLine(body: String): String {
        val (first, last) = LogDigest.firstLastTimestamps(body) ?: return ""
        return "- 日志区间: $first ~ $last\n"
    }

    fun sizeBytes(): Long = runCatching {
        (old?.takeIf { it.exists() }?.length() ?: 0L) + (file?.takeIf { it.exists() }?.length() ?: 0L)
    }.getOrDefault(0L)

    fun clear() {
        io.execute { runCatching { burstDeduper.reset(); old?.delete(); file?.delete() } }
    }
}
