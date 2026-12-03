package com.dsh.wechatscheduler.acs

import android.content.Context
import android.view.accessibility.AccessibilityEvent
import java.io.File

/**
 * 「抓取微信界面结构」诊断开关。
 *
 * 打开后，无障碍服务在微信处于前台时把最近的节点树缓存在内存里，
 * 用户回到本 App 点一下就能看到并分享出去，用来定位微信改版问题。
 */
object DiagCapture {

    private const val PREF = "diag"
    private const val KEY_ON = "capture_on"
    private const val THROTTLE_MS = 1_500L
    private const val MAX_CHARS = 60_000

    @Volatile private var lastDump: String = ""
    @Volatile private var lastAt: Long = 0L
    @Volatile private var lastCaptureAt: Long = 0L

    fun setEnabled(ctx: Context, on: Boolean) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ON, on).apply()
    }

    fun isEnabled(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getBoolean(KEY_ON, false)

    fun lastDump(): String = lastDump

    fun lastAt(): Long = lastAt

    fun clear() {
        lastDump = ""
        lastAt = 0L
    }

    /** 服务里调用：微信窗口事件到达时按节流抓一次。 */
    fun maybeCapture(ctx: Context, event: AccessibilityEvent?, rootProvider: () -> android.view.accessibility.AccessibilityNodeInfo?) {
        if (!isEnabled(ctx)) return
        val pkg = event?.packageName?.toString()
        if (pkg != PKG) return
        val now = System.currentTimeMillis()
        if (now - lastCaptureAt < THROTTLE_MS) return
        lastCaptureAt = now
        save(ctx, UiDump.dump(rootProvider()))
    }

    /** 主动抓取一次并落盘，方便用户通过文件管理器取走。 */
    fun save(ctx: Context, text: String) {
        lastDump = if (text.length > MAX_CHARS) text.substring(0, MAX_CHARS) else text
        lastAt = System.currentTimeMillis()
        runCatching {
            val dir = ctx.getExternalFilesDir(null) ?: return@runCatching
            File(dir, "wechat-ui-dump.txt").writeText(lastDump)
        }
    }

    fun dumpFilePath(ctx: Context): String? =
        ctx.getExternalFilesDir(null)?.let { File(it, "wechat-ui-dump.txt").absolutePath }
}
