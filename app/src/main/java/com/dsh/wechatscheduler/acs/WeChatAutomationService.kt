package com.dsh.wechatscheduler.acs

import android.accessibilityservice.AccessibilityService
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
 *    这里用 350ms 的定时轮询检查当前界面，再决定走哪一步。
 * 2. **每一步都有超时**。卡住就报错退出，而不是无限等待。
 * 3. **只按「文字 / 可编辑性」找控件，尽量少用 viewId**。微信每个版本都会改 viewId，
 *    但「搜索」「发送」这些可见文字相对稳定。
 */
class WeChatAutomationService : AccessibilityService() {

    companion object {
        private const val TAG = "WeChatAcs"
        private const val TICK_MS = 350L
        private const val STEP_TIMEOUT_MS = 12_000L
        private const val JOB_TIMEOUT_MS = 80_000L
        private const val TITLE_TOP_LIMIT_PX = 420
        private const val MAX_BACK_PRESSES = 4
        private const val BACK_INTERVAL_MS = 1_200L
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
    @Volatile private var stepStartedAt: Long = 0L
    @Volatile private var jobStartedAt: Long = 0L
    @Volatile private var ticking: Boolean = false
    @Volatile private var finishing: Boolean = false

    /** 记录点开搜索后按了多少次「搜索」按钮，用于 PICK_CONTACT 阶段的退让策略 */
    private var pickAttempts = 0
    private var sendAttempts = 0

    /** 返回键退让（防止微信停在错误会话） */
    private var backCount = 0
    private var lastBackAt = 0L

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
        if (AutomationBus.job != null && !ticking) {
            begin()
        }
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
        backCount = 0
        lastBackAt = 0L
        step = Step.OPEN_SEARCH
        jobStartedAt = SystemClock.elapsedRealtime()
        stepStartedAt = jobStartedAt
        handler.post(ticker)
    }

    private fun advance(next: Step) {
        if (step != next) {
            Log.i(TAG, "步骤 ${step.name} -> ${next.name}")
            step = next
            stepStartedAt = SystemClock.elapsedRealtime()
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
        Log.w(TAG, "失败：$reason")
        AutomationBus.finish(false, reason)
    }

    private fun tick(job: SendJob) {
        val now = SystemClock.elapsedRealtime()
        if (now - jobStartedAt > JOB_TIMEOUT_MS) {
            fail("总超时（${JOB_TIMEOUT_MS / 1000}s），未能完成发送")
            return
        }
        if (now - stepStartedAt > STEP_TIMEOUT_MS) {
            fail("步骤「${stepLabel(step)}」超时，当前微信界面可能已改版")
            return
        }

        val root = rootInActiveWindow ?: return
        val rootPkg = root.packageName?.toString()

        // 微信还没到前台：继续等
        if (rootPkg != PermsWeChat.PKG) return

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
        // ① 已经在搜索页：微信搜索页有「搜索指定内容」标题，或输入框 hint 为「搜索」
        if (isSearchPage(nodes)) {
            advance(Step.INPUT_CONTACT)
            return
        }

        // ② 微信首页：点顶部搜索入口（可见文字通常是「搜索」）
        val searchNode = nodes.firstOrNull { n ->
            n.text?.toString() == "搜索" || n.contentDescription?.toString() == "搜索"
        }
        if (searchNode != null && clickSelfOrAncestor(searchNode)) {
            advance(Step.INPUT_CONTACT)
            return
        }

        // ③ 兜底：微信被系统恢复到「上次未退出的某个聊天」里，
        //    此时页面底部有输入框但没有搜索入口。必须按返回键退回会话列表，
        //    否则下一步会把联系人名直接打进那个错误会话里。
        if (nodes.any { it.isEditable && it.isVisibleToUser }) {
            val now = SystemClock.elapsedRealtime()
            if (backCount < MAX_BACK_PRESSES && now - lastBackAt > BACK_INTERVAL_MS) {
                performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                backCount++
                lastBackAt = now
                Log.i(TAG, "检测到位于聊天页，按返回键回到列表（第 $backCount 次）")
            }
        }
    }

    /** 是否处于微信搜索页。用来防止「把消息打进错误会话」这类高危误操作。 */
    private fun isSearchPage(nodes: List<AccessibilityNodeInfo>): Boolean {
        if (nodes.any { it.text?.toString() == "搜索指定内容" }) return true
        return nodes.any { n ->
            n.hintText?.toString()?.contains("搜索") == true
        }
    }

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
        // 1) 精确匹配联系人名，且处于可点击区域
        val exact = nodes.firstOrNull { n ->
            n.text?.toString() == contact && (n.isClickable || hasClickableAncestor(n))
        }
        if (exact != null && clickSelfOrAncestor(exact)) {
            advance(Step.VERIFY_CHAT)
            return
        }

        // 2) 前缀匹配（微信会把名字后面追加标记）
        val fuzzy = nodes.firstOrNull { n ->
            val t = n.text?.toString()
            t != null && t.startsWith(contact) && t.length <= contact.length + 12 &&
                (n.isClickable || hasClickableAncestor(n))
        }
        if (fuzzy != null && clickSelfOrAncestor(fuzzy)) {
            advance(Step.VERIFY_CHAT)
            return
        }

        // 3) 退让策略：等够 3 秒后点搜索结果里的第一个可点击条目
        pickAttempts++
        if (pickAttempts > 9) {
            val candidate = nodes.firstOrNull { n ->
                n.isClickable && (n.className?.toString()?.contains("LinearLayout") == true ||
                    n.className?.toString()?.contains("RelativeLayout") == true)
            }
            if (candidate != null && clickSelfOrAncestor(candidate)) {
                advance(Step.VERIFY_CHAT)
            } else {
                fail("在搜索结果里找不到联系人「$contact」")
            }
        }
    }

    private fun verifyChat(nodes: List<AccessibilityNodeInfo>, contact: String) {
        val edit = firstEditable(nodes)
        val inChat = edit != null && nodes.any { n ->
            n.text?.toString() == contact && topOf(n) < TITLE_TOP_LIMIT_PX
        }
        if (inChat) {
            advance(Step.INPUT_TEXT)
            return
        }
        // 某些机型标题被截断：只要出现输入框且不在搜索结果页，就认为进了会话
        if (edit != null && nodes.none { it.text?.toString() == "搜索指定内容" }) {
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
            val t = n.text?.toString()
            val d = n.contentDescription?.toString()
            t == "发送" || d == "发送"
        }
        if (sendNode != null && clickSelfOrAncestor(sendNode)) {
            succeed("已向「${AutomationBus.job?.contact ?: ""}」发送消息")
            return
        }
        sendAttempts++
        if (sendAttempts > 20) {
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
        if (depth > 40 || out.size > 600) return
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

    private fun hasClickableAncestor(node: AccessibilityNodeInfo): Boolean {
        var p = node.parent
        var guard = 0
        while (p != null && guard++ < 8) {
            if (p.isClickable) return true
            p = p.parent
        }
        return false
    }

    private fun clickSelfOrAncestor(node: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = node
        var guard = 0
        while (cur != null && guard++ < 10) {
            if (cur.isClickable) {
                return cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            cur = cur.parent
        }
        return false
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
}

/** 避免在 acs 包里重复引入 util.Perms 造成循环引用的小常量持有者。 */
internal object PermsWeChat {
    const val PKG = "com.tencent.mm"
}