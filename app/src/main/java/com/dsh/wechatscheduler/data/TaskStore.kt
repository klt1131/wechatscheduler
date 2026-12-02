package com.dsh.wechatscheduler.data

import android.content.Context
import org.json.JSONArray

/**
 * 任务持久化：SharedPreferences 里存一个 JSON 数组。
 * 任务量很小（几十条），无需引入数据库。
 */
class TaskStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun all(): List<Task> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let { Task.fromJson(it) }
            }
        }.getOrDefault(emptyList())
    }

    fun find(id: Long): Task? = all().firstOrNull { it.id == id }

    fun upsert(task: Task) {
        val list = all().toMutableList()
        val idx = list.indexOfFirst { it.id == task.id }
        if (idx >= 0) list[idx] = task else list.add(task)
        save(list)
    }

    fun delete(id: Long) {
        save(all().filterNot { it.id == id })
    }

    fun setEnabled(id: Long, enabled: Boolean) {
        val list = all().toMutableList()
        val idx = list.indexOfFirst { it.id == id }
        if (idx >= 0) {
            list[idx].enabled = enabled
            save(list)
        }
    }

    private fun save(list: List<Task>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        prefs.edit().putString(KEY, arr.toString()).apply()
    }

    companion object {
        private const val PREFS = "wechat_scheduler_tasks"
        private const val KEY = "tasks_json"
    }
}