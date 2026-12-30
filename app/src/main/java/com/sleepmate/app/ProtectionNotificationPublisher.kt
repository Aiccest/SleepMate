package com.sleepmate.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat

/**
 * Android notification transport only.
 *
 * This class builds and transports notifications but does not own either service lifecycle.
 * ProtectionService owns notification 1001; BatteryAlarmService owns notification 1002.
 */
internal object ProtectionNotificationPublisher {
    private const val TAG = "SleepMate"

    fun createChannel(
        context: Context,
        channelId: String,
        channelName: String = "SleepMate 保护状态"
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                channelName,
                NotificationManager.IMPORTANCE_LOW
            )
            context.getSystemService(NotificationManager::class.java)
                .createNotificationChannel(channel)
        }
    }

    const val NOTIFICATION_ID = 1001
    const val BATTERY_NOTIFICATION_ID = 1002

    fun buildCombined(context: Context): Notification {
        val protectionEnabled = ProtectionService.isProtectionDesired(context)
        val protectionRunning = ProtectionService.running.value
        val protectionStatus = when {
            protectionRunning -> "运行中"
            protectionEnabled -> "待恢复"
            else -> "已关闭"
        }
        val statusText = "🛡️ 整机保护：$protectionStatus"
        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            context, 0, openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(context, ProtectionService.PROTECTION_NOTIFICATION_CHANNEL_ID)
            .setContentIntent(contentPendingIntent)
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setContentTitle("SleepMate 正在运行")
            .setContentText(statusText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(statusText))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    fun publishCombined(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!ProtectionService.isProtectionDesired(context)) {
            manager.cancel(NOTIFICATION_ID)
        } else {
            manager.notify(NOTIFICATION_ID, buildCombined(context))
        }
    }

    fun buildBatteryOnly(context: Context): Notification =
        build(context, "电量监测已开启", BatteryAlarmService.CHANNEL_ID)

    fun publishBattery(context: Context) {
        context.getSystemService(NotificationManager::class.java)
            .notify(BATTERY_NOTIFICATION_ID, buildBatteryOnly(context))
    }

    fun cancelBattery(context: Context) {
        context.getSystemService(NotificationManager::class.java)
            .cancel(BATTERY_NOTIFICATION_ID)
    }

    fun build(context: Context, message: String, channelId: String): Notification {
        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            context,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(context, channelId)
            .setContentIntent(contentPendingIntent)
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setContentTitle("SleepMate")
            .setContentText(message)
            .setWhen(System.currentTimeMillis())
            .setShowWhen(true)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    fun publish(
        context: Context,
        message: String,
        channelId: String,
        notificationId: Int
    ) {
        val publishStartedAt = SystemClock.elapsedRealtime()
        val manager = context.getSystemService(NotificationManager::class.java)
        // The service creates its channel once before foreground promotion.
        // Recreating it for every status update is redundant.
        val buildStartedAt = SystemClock.elapsedRealtime()
        val notification = build(context, message, channelId)
        Log.i(
            TAG,
            "通知发布阶段=对象构建完成；耗时=${SystemClock.elapsedRealtime() - buildStartedAt}ms"
        )
        val notifyStartedAt = SystemClock.elapsedRealtime()
        Log.i(TAG, "通知发布阶段=进入NotificationManager.notify")
        manager.notify(notificationId, notification)
        Log.i(
            TAG,
            "通知发布阶段=NotificationManager.notify返回；调用耗时=${SystemClock.elapsedRealtime() - notifyStartedAt}ms；总耗时=${SystemClock.elapsedRealtime() - publishStartedAt}ms"
        )
    }
}
