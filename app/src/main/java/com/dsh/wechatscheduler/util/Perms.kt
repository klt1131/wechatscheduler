package com.dsh.wechatscheduler.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat

object Perms {

    const val WECHAT_PKG = "com.tencent.mm"

    /** 无障碍服务是否已开启（按组件名匹配，避免误判）。 */
    fun isA11yEnabled(ctx: Context): Boolean {
        val expected = ctx.packageName + "/" + "com.dsh.wechatscheduler.acs.WeChatAutomationService"
        val enabled = Settings.Secure.getString(
            ctx.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
    }

    /** 能否安排精确闹钟（Android 12+ 需要用户单独授权）。 */
    fun canScheduleExactAlarm(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as android.app.AlarmManager
        return am.canScheduleExactAlarms()
    }

    fun notificationsEnabled(ctx: Context): Boolean =
        NotificationManagerCompat.from(ctx).areNotificationsEnabled()

    fun isIgnoringBatteryOptimizations(ctx: Context): Boolean {
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(ctx.packageName)
    }

    fun openAccessibilitySettings(activity: AppCompatActivity) {
        activity.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    fun openExactAlarmSettings(activity: AppCompatActivity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                activity.startActivity(
                    Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
                        .setData(Uri.parse("package:" + activity.packageName))
                )
            }.onFailure {
                activity.startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        } else {
            activity.startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    fun openBatterySettings(activity: AppCompatActivity) {
        runCatching {
            activity.startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                    .setData(Uri.parse("package:" + activity.packageName))
            )
        }.onFailure {
            activity.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    fun openNotificationSettings(activity: AppCompatActivity) {
        runCatching {
            activity.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)
            )
        }.onFailure {
            activity.startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    fun isWeChatInstalled(ctx: Context): Boolean =
        ctx.packageManager.getLaunchIntentForPackage(WECHAT_PKG) != null
}