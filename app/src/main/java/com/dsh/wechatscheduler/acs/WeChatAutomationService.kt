package com.dsh.wechatscheduler.acs

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * 微信自动化状态机。
 *
 * 设计要点：
 * 1. **轮询优先，事件只作触发**。微信的 Window 事件时序不稳定，纯事件驱动容易漏步，
 *    这里用 400ms 的定时轮询检查当前界面，再决定走哪一步。
 * 2. **只有微信在前台才计时**。微信冷启动、被杀、闪屏都会消耗时间，
 *    这段时间不能算进「步骤超时」，否则一启动就误报超时（v1 的真正 bug）。
 * 3. **只按「文字 / 可编辑性 / 屏幕分区」找控件**。微信每个版本都会改 viewId，
 *    但「搜索」「发送」这些可见文字与顶部布局相对稳定。
 * 4. **点击失败用坐标手势兜底**。部分控件 isClickable=false 且祖先也不可点，
 *    此时 performAction 返回 false，必须用 dispatchGesture 按坐标点。
 */
class WeChatAutomationService : AccessibilityService() {

    companion object {
        private const val TAG = "WeChatAcs"
        private const val TICK_MS = 400L
        private const val STEP_TIMEOUT_MS = 20_000L
        private const val JOB_TIMEOUT_MS = 150_000L
        private const val MAX_BACK_PRESSES = 4
        private const val BACK_INTERVAL_MS = 1_200L
        private const val RELAUNCH_WAIT_MS = 4_000L
    }

    private enum class Step {
        OPEN_SEARCH,
        INPUT_CONTACT,
        PICK_CONTACT,
        VERIFY_CHAT,
        INPUT_TEXT,
        CLICK_SEND
    }

    private val handler = Handler(Looper.getMainLooper())

    @Volatile private var step: Step = Step.OPEN_SEARCH

    /** 本步骤内「微信在前台」的累计耗时（微信不在前台时不计时）。 */
    @Volatile private var stepForegroundMs: Long = 0L
    @Volatile private var lastTickAt: Long = 0L
    @Volatile private var jobStartedAt: Long = 0L
    @Volatile private var ticking: Boolean = false
    @Volatile private var finishing: Boolean = false

    private var pickAttempts = 0
    private var sendAttempts = 0
    private var openSearchAttempts = 0
    private var backCount = 0
    private var lastBackAt = 0L
    private var relaunchAt = 0L

    private val ticker = object : Runnable {
        override fun run() {
            val job = AutomationBus.job
            if (job == null) {
                ticking = false
                return
            }
            try {
                tick(job)
            } catch (t: Throwable) {
                Log.w(TAG, "轮询异常", t)
            }
            if (AutomationBus.job != null && ticking) {
                handler.postDelayed(this, TICK_MS)
            } else {
                ticking = false
            }
        }
    }

    // ---------------- 生命周期 ----------------

    override fun onServiceConnected() {
        super.onServiceConnected()
        A11yBridge.service = this
        Log.i(TAG, "无障碍服务已连接")
        if (AutomationBus.job != null) begin()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (AutomationBus.job != null && !ticking) begin()
        DiagCapture.maybeCapture(this, event) { rootInActiveWindow }
    }

    override fun onInterrupt() {
        handler.removeCallbacks(ticker)
        ticking = false
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        ticking = false
        if (A11yBridge.service === this) A11yBridge.service = null
        super.onDestroy()
    }

    // ---------------- 驱动 ----------------

    fun begin() {
        if (ticking) return
        ticking = true
        finishing = false
        pickAttempts = 0
        sendAttempts = 0
        openSearchAttempts = 0
        backCount = 0
        lastBackAt = 0L
        relaunchAt = 0L
        step = Step.OPEN_SEARCH
        jobStartedAt = SystemClock.elapsedRealtime()
        lastTickAt = jobStartedAt
        stepForegroundMs = 0L
        handler.post(ticker)
    }

    private fun advance(next: Step) {
        if (step != next) {
            Log.i(TAG, "步骤 ${step.name} -> ${next.name}（本步前台累计 ${stepForegroundMs}ms）")
            step = next
            stepForegroundMs = 0L
        }
    }

    private fun succeed(message: String) {
        if (finishing) return
        finishing = true
        ticking = false
        handler.removeCallbacks(ticker)
        Log.i(TAG, "成功：$message")
        AutomationBus.finish(true, message)
    }

    private fun fail(reason: String) {
        if (finishing) return
        finishing = true
        ticking = false
        handler.removeCallbacks(ticker)
        // 失败时把最后一帧界面结构存下来，用户可以在 App 里一键分享给开发者
        runCatching {
            val r = rootInActiveWindow
            if (r != null && r.packageName?.toString() == PKG) {
                DiagCapture.save(this, UiDump.dump(r))
            }
        }
        Log.w(TAG, "失败：$reason")
        AutomationBus.finish(false, reason)
    }

    private fun tick(job: SendJob) {
        val now = SystemClock.elapsedRealtime()
        val delta = (now - lastTickAt).coerceIn(0L, TICK_MS * 4)
        lastTickAt = now

        val root = rootInActiveWindow
        val rootPkg = root?.packageName?.toString()

        // 微信不在前台（含拿不到窗口）：整个步骤不推进也不计时，只做拉起/等待
        if (root == null || rootPkg != PKG) {
            if (now - jobStartedAt > JOB_TIMEOUT_MS) {
                fail("总超时（${JOB_TIMEOUT_MS / 1000}s）：微信始终没能到前台")
                return
            }
            ensureWeChatForeground(now)
            return
        }

        stepForegroundMs += delta

        if (now - jobStartedAt > JOB_TIMEOUT_MS) {
            fail("总超时（${JOB_TIMEOUT_MS / 1000}s），未能完成发送")
            return
        }
        if (stepForegroundMs > STEP_TIMEOUT_MS) {
            fail("步骤「${stepLabel(step)}」超时（微信前台 ${stepForegroundMs / 1000}s），当前微信界面可能已改版")
            return
        }

        val nodes = flatten(root)

        when (step) {
            Step.OPEN_SEARCH -> openSearch(nodes)
            Step.INPUT_CONTACT -> inputContact(nodes, job.contact)
            Step.PICK_CONTACT -> pickContact(nodes, job.contact)
            Step.VERIFY_CHAT -> verifyChat(nodes, job.contact)
            Step.INPUT_TEXT -> inputText(nodes, job.message)
            Step.CLICK_SEND -> clickSend(nodes)
        }
    }

    /** 微信没在前台时，主动拉起一次，之后交给系统。 */
    private fun ensureWeChatForeground(now: Long) {
        if (now - relaunchAt < RELAUNCH_WAIT_MS) return
        relaunchAt = now
        val launch = packageManager.getLaunchIntentForPackage(PKG) ?: return
        launch.addFlags(
            android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                android.content.Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
        )
        runCatching { startActivity(launch) }
            .onFailure { Log.w(TAG, "拉起微信失败：${it.message}") }
    }

    private fun stepLabel(s: Step): String = when (s) {
        Step.OPEN_SEARCH -> "打开搜索"
        Step.INPUT_CONTACT -> "输入联系人"
        Step.PICK_CONTACT -> "选择联系人"
        Step.VERIFY_CHAT -> "确认会话"
        Step.INPUT_TEXT -> "输入消息"
        Step.CLICK_SEND -> "点击发送"
    }

    // ---------------- 各步骤 ----------------

    private fun openSearch(nodes: List<AccessibilityNodeInfo>) {
        // ① 已经在搜索页
        if (isSearchPage(nodes)) {
            advance(Step.INPUT_CONTACT)
            return
        }

        // ② 点顶部搜索入口：文字「搜索」，或描述「搜索」，或位于顶部区域的搜索框
        val searchNode = nodes.firstOrNull { n ->
            val t = n.text?.toString()?.trim()
            val d = n.contentDescription?.toString()?.trim()
            t == "搜索" || d == "搜索" || t == "Search" || d == "Search"
        }
        if (searchNode != null && tap(searchNode)) {
            advance(Step.INPUT_CONTACT)
            return
        }

        // ③ 顶部区域的「搜索」占位（部分版本只给 hintText，且不在 text 里）
        val hintNode = nodes.firstOrNull { n ->
            n.isVisibleToUser && topOf(n) < screenHeight() / 4 &&
                n.hintText?.toString()?.contains("搜索") == true
        }
        if (hintNode != null && tap(hintNode)) {
            advance(Step.INPUT_CONTACT)
            return
        }

        // ④ 位于聊天页（有输入框）→ 按返回键退回会话列表
        if (nodes.any { it.isEditable && it.isVisibleToUser }) {
            pressBackThrottled("位于聊天页，返回会话列表")
            return
        }

        // ⑤ 位于搜索页但还没输入：直接尝试点可见的输入框
        val anyEdit = nodes.firstOrNull { it.isEditable && it.isVisibleToUser }
        if (anyEdit == null) {
            openSearchAttempts++
            // 连续 3 次仍然找不到入口：抓一次界面结构，方便事后定位
            if (openSearchAttempts == 3) {
                Log.w(TAG, "第 3 次找不到搜索入口，界面结构：\n" + UiDump.dump(rootInActiveWindow))
            }
        }
    }

    /** 是否处于微信搜索页。用来防止「把消息打进错误会话」这类高危误操作。 */
    private fun isSearchPage(nodes: List<AccessibilityNodeInfo>): Boolean {
        if (nodes.any { it.text?.toString() == "搜索指定内容" }) return true
        if (nodes.any { n ->
                val t = n.text?.toString()?.trim()
                val d = n.contentDescription?.toString()?.trim()
                ((t == "搜索" || d == "搜索") && topOf(n) < screenHeight() / 3) ||
                    n.hintText?.toString()?.contains("搜索") == true
            }
        ) {
            // 有搜索框且没有底部导航栏 → 多半已在搜索页
            val hasBottomTabs = nodes.any { n ->
                val t = n.text?.toString()?.trim()
                t == "微信" || t == "通讯录" || t == "发现" || t == "我"
            } && hasEditable(nodes)
            if (!hasBottomTabs) return true
        }
        return nodes.any { n ->
            n.isEditable && n.isVisibleToUser && topOf(n) < screenHeight() / 3
        }
    }

    private fun hasEditable(nodes: List<AccessibilityNodeInfo>) =
        nodes.any { it.isEditable && it.isVisibleToUser }

    private fun inputContact(nodes: List<AccessibilityNodeInfo>, contact: String) {
        // 安全阀：不在搜索页就绝不输入，宁可超时失败也不发错人
        if (!isSearchPage(nodes)) {
            Log.w(TAG, "尚未进入搜索页，暂不输入联系人")
            return
        }
        val edit = firstEditable(nodes) ?: return
        val current = edit.text?.toString() ?: ""
        if (current == contact) {
            advance(Step.PICK_CONTACT)
            return
        }
        if (setText(edit, contact)) {
            advance(Step.PICK_CONTACT)
        }
    }

    private fun pickContact(nodes: List<AccessibilityNodeInfo>, contact: String) {
        // 1) 精确匹配
        val exact = nodes.firstOrNull { n -> n.text?.toString()?.trim() == contact }
        if (exact != null && tap(exact)) {
            advance(Step.VERIFY_CHAT)
            return
        }

        // 2) 前缀匹配（微信会给名字加备注/后缀）
        val fuzzy = nodes.firstOrNull { n ->
            val t = n.text?.toString()?.trim()
            t != null && t.startsWith(contact) && t.length <= contact.length + 12
        }
        if (fuzzy != null && tap(fuzzy)) {
            advance(Step.VERIFY_CHAT)
            return
        }

        // 3) 退让：等够一定次数后点搜索结果里的第一个可点击条目
        pickAttempts++
        if (pickAttempts > 10) {
            val candidate = nodes.firstOrNull { n ->
                n.isClickable && n.isVisibleToUser &&
                    (n.className?.toString()?.contains("LinearLayout") == true ||
                        n.className?.toString()?.contains("RelativeLayout") == true)
            }
            if (candidate != null && tap(candidate)) {
                advance(Step.VERIFY_CHAT)
            } else {
                fail("在搜索结果里找不到联系人「$contact」。请确认微信里显示的名字完全一致（备注名也算）")
            }
        }
    }

    private fun verifyChat(nodes: List<AccessibilityNodeInfo>, contact: String) {
        val edit = firstEditable(nodes)
        if (edit != null && isSearchPage(nodes) == false) {
            advance(Step.INPUT_TEXT)
        }
    }

    private fun inputText(nodes: List<AccessibilityNodeInfo>, message: String) {
        val edit = firstEditable(nodes) ?: return
        if (edit.text?.toString() == message) {
            advance(Step.CLICK_SEND)
            return
        }
        if (setText(edit, message)) {
            advance(Step.CLICK_SEND)
        }
    }

    private fun clickSend(nodes: List<AccessibilityNodeInfo>) {
        val sendNode = nodes.firstOrNull { n ->
            val t = n.text?.toString()?.trim()
            val d = n.contentDescription?.toString()?.trim()
            t == "发送" || d == "发送" || t == "Send" || d == "Send"
        }
        if (sendNode != null && tap(sendNode)) {
            succeed("已向「${AutomationBus.job?.contact ?: ""}」发送消息")
            return
        }
        sendAttempts++
        if (sendAttempts > 25) {
            fail("找不到「发送」按钮，消息可能已输入但未发出")
        }
    }

    // ---------------- 节点工具 ----------------

    private fun flatten(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>(192)
        collect(root, out, 0)
        return out
    }

    private fun collect(node: AccessibilityNodeInfo, out: MutableList<AccessibilityNodeInfo>, depth: Int) {
        if (depth > 40 || out.size > 800) return
        out.add(node)
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collect(child, out, depth + 1)
        }
    }

    private fun firstEditable(nodes: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        nodes.firstOrNull { it.isEditable && it.isVisibleToUser }?.let { return it }
        return nodes.firstOrNull {
            it.className?.toString()?.contains("EditText") == true && it.isVisibleToUser
        }
    }

    /**
     * 点击：先试 performAction，失败则按坐标手势点击。
     * 微信很多行是 isClickable=false 的自定义 View，只靠 performAction 点不动。
     */
    private fun tap(node: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = node
        var guard = 0
        while (cur != null && guard++ < 10) {
            if (cur.isClickable) {
                if (cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                break
            }
            cur = cur.parent
        }
        return tapByGesture(node)
    }

    /** 用坐标手势点击节点中心。需要 accessibility_service_config 里开 canPerformGestures。 */
    private fun tapByGesture(node: AccessibilityNodeInfo): Boolean {
        val r = Rect()
        node.getBoundsInScreen(r)
        if (r.width() <= 0 || r.height() <= 0) return false
        val x = r.centerX().toFloat()
        val y = r.centerY().toFloat()
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }

    private fun pressBackThrottled(why: String) {
        val now = SystemClock.elapsedRealtime()
        if (backCount >= MAX_BACK_PRESSES || now - lastBackAt < BACK_INTERVAL_MS) return
        performGlobalAction(GLOBAL_ACTION_BACK)
        backCount++
        lastBackAt = now
        Log.i(TAG, "$why（第 $backCount 次）")
    }

    private fun setText(node: AccessibilityNodeInfo, text: String): Boolean {
        val args = Bundle()
        args.putCharSequence(
            AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text
        )
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun topOf(node: AccessibilityNodeInfo): Int {
        val r = Rect()
        node.getBoundsInScreen(r)
        return r.top
    }

    private fun screenHeight(): Int = resources.displayMetrics.heightPixels
}

/** 微信包名。 */
internal const val PKG = "com.tencent.mm"
