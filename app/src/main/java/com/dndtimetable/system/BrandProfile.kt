package com.dndtimetable.system

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast

/**
 * 按 ROM 族的保活引导（多机型适配 §11.2）。
 * 各厂商「自启动/省电」页组件路径随版本变化，一类 ROM 给多个候选，一律走 [launchPermPage] 逐个试。
 * 组件来源（交叉验证于多个开源保活库 + dontkillmyapp.com）：
 *  - auto_start_flutter / LegitKeepAlive / SmsForwarder / Disable-Battery-Optimizations / YCAppTool AliveSettingConst
 *  - dontkillmyapp.com（oppo/realme/vivo/xiaomi/samsung/huawei 用户路径）
 */
enum class RomFamily(
    val label: String,
    val keepAliveHint: String,
    /** 「自启动」页候选组件，按 ROM 版本先后排序 */
    val autostart: List<ComponentName>,
    /** 「省电/后台白名单」页候选组件，按 ROM 版本先后排序 */
    val battery: List<ComponentName>,
    /** 「自启动」开关是否就在应用详情页。ColorOS/OriginOS/MagicOS/EMUI 在专门的管理列表里，需组件直达优先。 */
    val autostartInAppDetail: Boolean = true
) {
    HYPEROS(
        "HyperOS（小米/红米）",
        "允许自启动 + 省电策略设为「不限制」；最近任务下拉锁定本 App（上滑清理=强停，会清掉保活通知与闹钟）",
        listOf(
            ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")
        ),
        listOf(
            ComponentName("com.miui.securitycenter", "com.miui.powercenter.PowerSettings"),
            ComponentName("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity")
        )
    ),
    COLOROS(
        "ColorOS（OPPO/一加/真我）",
        "允许自启动 + 允许后台运行（省电设置 → 应用电池管理）",
        listOf(
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
            ComponentName("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity")
        ),
        listOf(
            ComponentName("com.coloros.oppoguardelf", "com.coloros.powermanager.fuelgaue.PowerUsageModelActivity"),
            ComponentName("com.coloros.oppoguardelf", "com.coloros.powermanager.fuelgaue.PowerConsumptionActivity")
        ),
        autostartInAppDetail = false
    ),
    ORIGINOS(
        "OriginOS（vivo/iQOO）",
        "允许自启动 + 后台高耗电（设置 → 电池 → 后台耗电管理）",
        listOf(
            ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
            ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager")
        ),
        listOf(
            ComponentName("com.vivo.abe", "com.vivo.applicationbehaviorengine.ui.ExcessivePowerManagerActivity"),
            ComponentName("com.vivo.abeui", "com.vivo.abeui.highpower.ExcessivePowerManagerActivity"),
            ComponentName("com.iqoo.powersaving", "com.iqoo.powersaving.PowerSavingManagerActivity")
        ),
        autostartInAppDetail = false
    ),
    MAGICOS(
        "MagicOS（荣耀）",
        "允许自启动 + 耗电详情里允许后台活动",
        listOf(
            ComponentName("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            ComponentName("com.hihonor.systemmanager", "com.hihonor.systemmanager.optimize.process.ProtectActivity"),
            // 2020 年前的荣耀归属华为，用 EMUI 的组件名兜底
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity")
        ),
        listOf(
            ComponentName("com.hihonor.systemmanager", "com.hihonor.systemmanager.power.ui.DetailOfSoftConsumptionActivity"),
            ComponentName("com.hihonor.systemmanager", "com.hihonor.systemmanager.optimize.process.ProtectActivity")
        ),
        autostartInAppDetail = false
    ),
    HUAWEI(
        "EMUI（华为）",
        "允许自启动 + 加入电池白名单",
        listOf(
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity")
        ),
        listOf(
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity")
        ),
        autostartInAppDetail = false
    ),
    ONEUI("One UI（三星）", "电池「不受限制」", emptyList(), emptyList()),
    GENERIC("通用（其他/类原生）", "省电白名单 + 允许后台", emptyList(), emptyList())
}

/** 品牌 → ROM 族归属。荣耀在华为之前：2020 年前的荣耀 manufacturer=HUAWEI、brand=honor。 */
fun detectRomFamily(): RomFamily {
    val m = "${Build.MANUFACTURER} ${Build.BRAND}".lowercase()
    return when {
        "xiaomi" in m || "redmi" in m || "poco" in m -> RomFamily.HYPEROS
        "oppo" in m || "oneplus" in m || "realme" in m -> RomFamily.COLOROS
        "vivo" in m || "iqoo" in m -> RomFamily.ORIGINOS
        "honor" in m -> RomFamily.MAGICOS
        "huawei" in m -> RomFamily.HUAWEI
        "samsung" in m -> RomFamily.ONEUI
        else -> RomFamily.GENERIC
    }
}

/** 本 App 前台 Activity 计数：授权页跳转后靠它判断「是否真的切出了 App」。须在 Application.onCreate 安装。 */
object AppFg {
    var started = 0
        private set
    private val cb = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityStarted(activity: Activity) { started++ }
        override fun onActivityStopped(activity: Activity) { started-- }
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
        override fun onActivityResumed(activity: Activity) {}
        override fun onActivityPaused(activity: Activity) {}
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
        override fun onActivityDestroyed(activity: Activity) {}
    }
    fun install(app: Application) = app.registerActivityLifecycleCallbacks(cb)
}

// ponytail: 1s 判据——正常跳转本 App 1s 内必 onStop；秒退型 ROM 一两百毫秒就回到前台（实测日志 18~158ms）。
// 若某 ROM 打开设置页慢于 1s，会多开一个候选页（返回键即到前一个），届时调大这个值。
private const val BOUNCE_MS = 1000L

/**
 * 逐个尝试打开授权页。
 * `startActivity` 返回成功 ≠ 页面真的打开：MagicOS/OriginOS/ColorOS 实测会「接单后立刻 finish」，
 * 日志上表现为「去授权」后一两百毫秒就「回到前台」。所以每步等一拍看本 App 是否真的切到后台，
 * 没切就是秒退 → 试下一个候选；全部失败只记日志（按钮可反复点，不弹窗打扰）。
 */
fun launchPermPage(context: Context, tag: String, candidates: List<Pair<String, Intent>>) {
    val handler = Handler(Looper.getMainLooper())
    var i = 0
    fun step() {
        if (i >= candidates.size) {
            AppLog.a("权限页路径 $tag → 全部打不开")
            return
        }
        val (name, intent) = candidates[i++]
        if (runCatching { context.startActivity(intent) }.isFailure) {
            AppLog.a("权限页路径 $tag → $name 无响应")
            step()
            return
        }
        handler.postDelayed({
            if (AppFg.started == 0) AppLog.a("权限页路径 $tag → $name")
            else {
                AppLog.a("权限页路径 $tag → $name 秒退，换下一个")
                step()
            }
        }, BOUNCE_MS)
    }
    step()
}

/** 各 ROM 通用的兜底：应用详情页。 */
private fun appDetailsIntent(context: Context): Intent =
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
        .setData(Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

private fun componentIntent(cp: ComponentName): Intent =
    Intent().setComponent(cp).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

/**
 * 打开自启动设置：
 * ColorOS/OriginOS/MagicOS/EMUI 的开关在专门的管理列表里（应用详情页没有）→ 组件直达优先、应用详情兜底，
 * 进列表前先复制应用名，方便用户搜索；其余 ROM 应用详情页自带开关 → 详情页优先。
 */
fun openAutoStartSettings(context: Context) {
    AppLog.a("去授权: 自启动/后台保活")
    val family = detectRomFamily()
    val rom = family.autostart.mapIndexed { i, cp ->
        (if (i == 0) "ROM自启动列表" else "ROM自启动列表${i + 1}") to componentIntent(cp)
    }
    val detail = "应用详情" to appDetailsIntent(context)
    val steps = if (family.autostartInAppDetail) listOf(detail) + rom else rom + listOf(detail)
    if (!family.autostartInAppDetail && family.autostart.isNotEmpty()) copyAppNameForSearch(context)
    launchPermPage(context, "自启动", steps)
}

/** 兜底的「自启动管理」列表页里定位本应用用：复制应用名到剪贴板并提示。 */
private fun copyAppNameForSearch(context: Context) {
    runCatching {
        val name = context.applicationInfo.loadLabel(context.packageManager).toString()
        context.getSystemService(ClipboardManager::class.java)
            ?.setPrimaryClip(ClipData.newPlainText("app_name", name))
        Toast.makeText(context, "已复制「$name」，可在列表页搜索", Toast.LENGTH_SHORT).show()
    }
}

/**
 * 打开本应用的「省电/后台」设置，逐级降级（每步失败自动下一步，绝不崩溃）：
 * - HyperOS：`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` + `package:包名` 实测被 PowerDetailActivity
 *   （priority 999）拦截直达本应用「电量详情」页（真机验证）→ 放最前；
 * - 其余带专门省电页的 ROM：该 intent 会秒退（日志 18~50ms）→ 有组件的放最前，组件打不开再退回它；
 * - 最后一律兜底应用详情页（ColorOS「电池/省电策略」、vivo「电量」都在详情页里）。
 * 注意：无 `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` 权限时类原生会抛 SecurityException——正是降级信号。
 */
fun openBatterySettings(context: Context) {
    AppLog.a("去授权: 省电白名单")
    val family = detectRomFamily()
    val ignore = "电量详情" to Intent("android.settings.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS")
        .setData(Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val rom = family.battery.mapIndexed { i, cp ->
        (if (i == 0) "ROM省电页" else "ROM省电页${i + 1}") to componentIntent(cp)
    }
    val detail = "应用详情" to appDetailsIntent(context)
    val steps = if (family == RomFamily.HYPEROS) listOf(ignore) + rom + listOf(detail)
    else rom + listOf(ignore) + listOf(detail)
    launchPermPage(context, "省电", steps)
}
