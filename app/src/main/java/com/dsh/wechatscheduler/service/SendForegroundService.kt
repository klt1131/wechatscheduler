package com.dsh.wechatscheduler.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.dsh.wechatscheduler.MainActivity
import com.dsh.wechatscheduler.R
import com.dsh.wechatscheduler.acs.A11yBridge
import com.dsh.wechatscheduler.acs.AutomationBus
import com.dsh.wechatscheduler.acs.SendJob
import com.dsh.wechatscheduler.data.Task
import com.dsh.wechatscheduler.util.Perms

/**
 * 执行一条定时任务的入口：拉起微信 → 交给无障碍服务去点，
 * 自带超时与结果反馈（成功/失败都会落到通知栏）。
 */
class SendForegroundService : Service() {

    companion object {
        private const val TAG = "SendService"
        private const val CHANNEL_ID = "send_job"
        private const val NOTIF_ID = 1001
        private const val TIMEOUT_MS = 95_000L

        const val EXTRA_CONTACT = "contact"
        const val EXTRA_MESSAGE = "message"

        fun start(ctx: Context, task: Task) {
            val i = Intent(ctx, SendForegroundService::class.java).apply {
                putExtra(EXTRA_CONTACT, task.contact)
                putExtra(EXTRA_MESSAGE, task.message)
            }
            ContextCompat.startForegroundService(ctx, i)
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null
    private var finished = false
    private var contact: String = ""

    private val timeoutTask = Runnable {
        if (!finished) {
            finish(false, "超时未完成，请打开应用查看日志")
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        contact = intent?.getStringExtra(EXTRA_CONTACT) ?: ""
        val message = intent?.getStringExtra(EXTRA_MESSAGE) ?: ""

        startForeground(NOTIF_ID, buildNotification("准备中", "目标：$contact", ongoing = true))

        if (contact.isBlank() || message.isBlank()) {
            finish(false, "任务内容为空")
            return START_NOT_STICKY
        }

        if (!Perms.isA11yEnabled(this)) {
            finish(false, "无障碍服务未开启，无法自动操作微信")
            return START_NOT_STICKY
        }
        if (!Perms.isWeChatInstalled(this)) {
            finish(false, "未检测到微信，请先安装并登录")
            return START_NOT_STICKY
        }

        acquireWakeLock()

        AutomationBus.begin(SendJob(contact, message)) { ok, msg ->
            handler.post { finish(ok, msg) }
        }

        if (A11yBridge.service == null) {
            finish(false, "无障碍服务未运行，请到系统设置里重新开启")
            return START_NOT_STICKY
        }
        A11yBridge.service?.begin()

        // 拉起微信
        val launch = packageManager.getLaunchIntentForPackage(Perms.WECHAT_PKG)
        if (launch == null) {
            finish(false, "无法启动微信")
            return START_NOT_STICKY
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(launch) }
            .onFailure { finish(false, "启动微信失败：${it.message}") }

        handler.postDelayed(timeoutTask, TIMEOUT_MS)
        return START_NOT_STICKY
    }

    private fun acquireWakeLock() {
        if (wakeLock != null) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        // 亮屏 + 唤醒，保证无障碍能读到界面
        wakeLock = pm.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                PowerManager.ACQUIRE_CAUSES_WAKEUP or
                PowerManager.ON_AFTER_RELEASE,
            "WeChatScheduler:send"
        ).apply {
            setReferenceCounted(false)
            acquire(TIMEOUT_MS + 15_000L)
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private fun finish(ok: Boolean, message: String) {
        if (finished) return
        finished = true
        Log.i(TAG, "结束 ok=$ok msg=$message")

        handler.removeCallbacks(timeoutTask)
        AutomationBus.clear()
        releaseWakeLock()

        val title = if (ok) "已发送给 $contact" else "发送失败：$contact"
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(title, message, ongoing = false))

        stopForeground(android.app.Service.STOP_FOREGROUND_DETACH)
        stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacks(timeoutTask)
        releaseWakeLock()
        super.onDestroy()
    }

    // ---------------- 通知 ----------------

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        getString(R.string.notif_channel_name),
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        description = getString(R.string.notif_channel_desc)
                    }
                )
            }
        }
    }

    private fun buildNotification(title: String, text: String, ongoing: Boolean): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_app)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(ongoing)
            .setContentIntent(open)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }
}