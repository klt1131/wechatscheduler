package com.dsh.wechatscheduler.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.dsh.wechatscheduler.data.TaskStore
import com.dsh.wechatscheduler.service.SendForegroundService

/**
 * 闹钟触发点：启动前台服务去执行自动化，并安排下一次（如果是每天重复）。
 */
class SendAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val taskId = intent.getLongExtra(EXTRA_TASK_ID, -1L)
        if (taskId <= 0) return

        val store = TaskStore(context)
        val task = store.find(taskId)
        if (task == null || !task.enabled) {
            Log.w(TAG, "任务 $taskId 不存在或已停用，忽略")
            return
        }

        // 先把下一次排好，避免发送过程失败导致任务链断掉
        if (task.repeatDaily) {
            AlarmScheduler.schedule(context, task)
        } else {
            store.setEnabled(taskId, false)
        }

        SendForegroundService.start(context, task)
    }

    companion object {
        private const val TAG = "SendAlarmReceiver"
        const val EXTRA_TASK_ID = "taskId"
    }
}