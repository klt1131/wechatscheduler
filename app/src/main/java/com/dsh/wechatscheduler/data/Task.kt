package com.dsh.wechatscheduler.data

import org.json.JSONObject

/**
 * 一条定时发送任务。
 *
 * - [repeatDaily] = true 时按 [hour]:[minute] 每天重复；
 * - [repeatDaily] = false 时只在 [oneShotAtMillis] 指定时刻执行一次。
 */
data class Task(
    val id: Long = System.currentTimeMillis(),
    var contact: String = "",
    var message: String = "",
    var hour: Int = 9,
    var minute: Int = 0,
    var repeatDaily: Boolean = true,
    var oneShotAtMillis: Long = 0L,
    var enabled: Boolean = true
) {
    val timeLabel: String
        get() = String.format("%02d:%02d", hour, minute)

    val preview: String
        get() = message.replace("\n", " ").take(42)

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("contact", contact)
        put("message", message)
        put("hour", hour)
        put("minute", minute)
        put("repeatDaily", repeatDaily)
        put("oneShotAtMillis", oneShotAtMillis)
        put("enabled", enabled)
    }

    companion object {
        fun fromJson(o: JSONObject): Task = Task(
            id = o.optLong("id", System.currentTimeMillis()),
            contact = o.optString("contact", ""),
            message = o.optString("message", ""),
            hour = o.optInt("hour", 9),
            minute = o.optInt("minute", 0),
            repeatDaily = o.optBoolean("repeatDaily", true),
            oneShotAtMillis = o.optLong("oneShotAtMillis", 0L),
            enabled = o.optBoolean("enabled", true)
        )
    }
}