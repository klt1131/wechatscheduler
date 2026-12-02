package com.dsh.wechatscheduler.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.dsh.wechatscheduler.data.Task
import com.dsh.wechatscheduler.data.TaskStore
import java.util.Calendar

object AlarmScheduler {

    private const val TAG = "AlarmScheduler"
    private const val REQ_BASE = 1000

    /** 计算下一次触发时刻（毫秒）。 */
    fun nextTrigger(task: Task, now: Long = System.currentTimeMillis()): Long {
        if (!task.repeatDaily) return task.oneShotAtMillis
        val cal = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, task.hour)
            set(Calendar.MINUTE, task.minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (cal.timeInMillis <= now) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return cal.timeInMillis
    }

    fun schedule(ctx: Context, task: Task) {
        if (!task.enabled) {
            cancel(ctx, task.id)
            return
        }
        val triggerAt = nextTrigger(task)
        if (triggerAt <= System.currentTimeMillis()) {
            Log.w(TAG, "任务 ${task.id} 的下次触发时刻已过期，跳过")
            return
        }
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = pendingIntent(ctx, task.id)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
                // 没有精确闹钟权限时退化为不精确，仍会触发（可能延迟几分钟）
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                Log.w(TAG, "无精确闹钟权限，已退化为非精确调度")
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            }
        } catch (e: SecurityException) {
            Log.e(TAG, "调度失败", e)
        }
    }

    fun cancel(ctx: Context, taskId: Long) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.cancel(pendingIntent(ctx, taskId))
    }

    fun rescheduleAll(ctx: Context) {
        val store = TaskStore(ctx)
        store.all().forEach { if (it.enabled) schedule(ctx, it) }
    }

    private fun pendingIntent(ctx: Context, taskId: Long): PendingIntent {
        val intent = Intent(ctx, SendAlarmReceiver::class.java).apply {
            putExtra(SendAlarmReceiver.EXTRA_TASK_ID, taskId)
            // 保证不同任务的 PendingIntent 不互相覆盖
            data = android.net.Uri.parse("wechatscheduler://task/" + taskId)
        }
        var flags = PendingIntent.FLAG_UPDATE_CURRENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags = flags or PendingIntent.FLAG_IMMUTABLE
        }
        return PendingIntent.getBroadcast(ctx, REQ_BASE + taskId.toInt(), intent, flags)
    }
}