package com.dndtimetable

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.IntentCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsAnimationCompat
import androidx.core.view.WindowInsetsCompat
import com.dndtimetable.notify.StatusNotification
import com.dndtimetable.system.AppLog
import com.dndtimetable.ui.App
import com.dndtimetable.ui.ImeSettledState
import com.dndtimetable.ui.MainViewModel
import com.dndtimetable.ui.theme.DndTimetableTheme

class MainActivity : ComponentActivity() {

    private val vm: MainViewModel by viewModels()

    // 其他 App「分享」进来的内容（文件/文字/图片）：交给课表页走导入流程
    private var sharedFile by mutableStateOf<Uri?>(null)
    private var sharedText by mutableStateOf<String?>(null)
    private var sharedImage by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        installImeSettleListener()
        AppLog.a("启动 App")
        StatusNotification.ensureChannel(this)
        handleShare(intent)
        setContent {
            DndTimetableTheme {
                App(
                    this, vm,
                    sharedFile = sharedFile,
                    sharedText = sharedText,
                    sharedImage = sharedImage,
                    onShareConsumed = { sharedFile = null; sharedText = null; sharedImage = false }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShare(intent)
    }

    override fun onResume() {
        super.onResume()
        AppLog.a("回到前台")
        vm.refresh()   // 切回前台时刷新顶部卡片/状态（用户在快速设置改了静音/免打扰）
        // 部分 ROM（如澎湃）授予权限是异步落库，返回瞬间仍读到旧值：稍后再查一次
        window.decorView.postDelayed({ vm.refresh() }, 1000)
    }

    override fun onStop() {
        super.onStop()
        // 与"回到前台"对称：重建时间线用（进程后来在哪段时间被杀，边界就是最后一条退后台）
        AppLog.a("退到后台")
    }

    /**
     * 键盘动画结束后记录 IME 最终高度（供作业详情 WebView 只 resize 一次）。
     * 不在动画过程中回调，避免逐帧重排软件层渲染的 WebView（那会让输入法动画很慢）。
     */
    private var imeSettleRunnable: Runnable? = null

    /** 键盘动画上一帧高度：用于在**收起动画第一帧**就判断"正在收起"（M82） */
    private var lastProgressIme = 0

    private fun installImeSettleListener() {
        ViewCompat.setWindowInsetsAnimationCallback(
            window.decorView,
            object : WindowInsetsAnimationCompat.Callback(DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
                override fun onProgress(
                    insets: WindowInsetsCompat,
                    runningAnimations: MutableList<WindowInsetsAnimationCompat>
                ): WindowInsetsCompat {
                    val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
                    val prev = lastProgressIme
                    lastProgressIme = ime
                    // 记下本次键盘动画时长（M83：页面滚动/工具条展开与键盘同速）
                    for (a in runningAnimations) {
                        if (a.typeMask and WindowInsetsCompat.Type.ime() != 0) {
                            val d = a.durationMillis.toInt()
                            if (d > 0 && ImeSettledState.imeAnimDurationMs.value != d) {
                                ImeSettledState.imeAnimDurationMs.value = d
                            }
                            break
                        }
                    }
                    if (ime == 0) {
                        // 收起结束
                        if (ImeSettledState.imeTargetPx.value != 0) ImeSettledState.imeTargetPx.value = 0
                        scheduleImeSettle()
                    } else if (ime > prev + 1) {
                        // 弹出：动画一开始就用估算目标高度让页面同时滚动避让（M80）
                        if (ImeSettledState.imeTargetPx.value == 0) {
                            val estimate = if (ImeSettledState.lastImePx.value > 0) {
                                ImeSettledState.lastImePx.value
                            } else {
                                (resources.displayMetrics.heightPixels * 0.38f).toInt()
                            }
                            ImeSettledState.imeTargetPx.value = estimate
                        }
                        scheduleImeSettle()
                    } else if (ime < prev - 1) {
                        // 收起：第一帧就通知页面，让页面下滑与键盘下滑**同时**开始（M82）
                        if (ImeSettledState.imeTargetPx.value != 0) ImeSettledState.imeTargetPx.value = 0
                        scheduleImeSettle()
                    } else {
                        scheduleImeSettle()
                    }
                    return insets
                }

                override fun onEnd(animation: WindowInsetsAnimationCompat) {
                    if (animation.typeMask and WindowInsetsCompat.Type.ime() == 0) return
                    val ime = ViewCompat.getRootWindowInsets(window.decorView)
                        ?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
                    if (ime <= 0) ImeSettledState.imeTargetPx.value = 0
                    lastProgressIme = ime
                    scheduleImeSettle()
                }
            }
        )
    }

    /** 键盘动画静止 ~150ms 后记录最终高度（onEnd 个别 ROM 不回调时的兜底）。 */
    private fun scheduleImeSettle() {
        val runnable = imeSettleRunnable ?: Runnable {
            val imeBottom = ViewCompat.getRootWindowInsets(window.decorView)
                ?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
            ImeSettledState.bottomPx.value = imeBottom
            if (imeBottom > 0) {
                ImeSettledState.lastImePx.value = imeBottom
            } else {
                lastProgressIme = 0
            }
        }.also { imeSettleRunnable = it }
        window.decorView.removeCallbacks(runnable)
        window.decorView.postDelayed(runnable, 150)
    }

    /** 接收 ACTION_SEND：文件（xls/xlsx/csv）、文字（课表文字）、图片（引导走 AI）。 */
    private fun handleShare(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        AppLog.a("收到外部分享 type=${intent.type ?: "?"}")
        val uri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)
        when {
            uri != null -> sharedFile = uri
            !text.isNullOrBlank() -> sharedText = text
            intent.type.orEmpty().startsWith("image/") -> sharedImage = true
        }
    }
}
