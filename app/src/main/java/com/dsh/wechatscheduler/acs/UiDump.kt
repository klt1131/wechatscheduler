package com.dsh.wechatscheduler.acs

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 把当前窗口的无障碍节点树转成可读文本，用来定位「微信改版导致找不到控件」。
 *
 * 只在用户主动点「诊断」时调用，纯本地生成，不上传任何数据。
 */
object UiDump {

    fun dump(root: AccessibilityNodeInfo?): String {
        if (root == null) {
            return "rootInActiveWindow 为 null。\n" +
                "可能原因：无障碍服务没拿到窗口、当前界面禁止读屏、或微信还没到前台。"
        }
        val sb = StringBuilder(16 * 1024)
        sb.append("# 生成时间：")
            .append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date()))
            .append('\n')
        sb.append("# 顶层包名：").append(root.packageName ?: "null").append('\n')
        sb.append("# 格式：类名 | 文本 | 描述 | id | 标记 | 边界\n")
        sb.append("# ------------------------------------------------------------------\n")
        walk(root, sb, 0)
        return sb.toString()
    }

    private fun walk(node: AccessibilityNodeInfo, sb: StringBuilder, depth: Int) {
        if (depth > 60) return
        val r = Rect()
        node.getBoundsInScreen(r)

        val flags = StringBuilder()
        if (node.isClickable) flags.append("可点 ")
        if (node.isEditable) flags.append("可编辑 ")
        if (node.isScrollable) flags.append("可滚动 ")
        if (!node.isEnabled) flags.append("禁用 ")
        if (!node.isVisibleToUser) flags.append("不可见 ")

        sb.append(' '.repeat(depth * 2))
            .append(node.className?.toString()?.substringAfterLast('.') ?: "?")
            .append(" | ").append(node.text?.toString()?.replace('\n', ' ') ?: "")
            .append(" | ").append(node.contentDescription?.toString()?.replace('\n', ' ') ?: "")
            .append(" | ").append(node.viewIdResourceName?.substringAfterLast('/') ?: "")
            .append(" | ").append(flags.toString().trim())
            .append(" | [").append(r.left).append(',').append(r.top).append(',')
            .append(r.right).append(',').append(r.bottom).append("]\n")

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            walk(child, sb, depth + 1)
        }
    }
}
