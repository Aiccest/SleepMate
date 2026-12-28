package com.sleepmate.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat

/**
 * Android notification transport only.
 *
 * Notice selection, deduplication, lifecycle serialization, and publication timing
 * remain owned by ProtectionService. This class does not keep notification state.
 */
internal object ProtectionNotificationPublisher {
    private const val TAG = "SleepMate"

    fun createChannel(context: Context, channelId: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                context.getString(R.string.notification_channel_protection),
                NotificationManager.IMPORTANCE_LOW
            )
            context.getSystemService(NotificationManager::class.java)
                .createNotificationChannel(channel)
        }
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channelStartedAt = SystemClock.elapsedRealtime()
            createChannel(context, channelId)
            SleepMateLog.addStructured(
                context,
                eventId = DiagnosticEventIds.NOTIFICATION_CHANNEL_CREATED,
                category = DiagnosticEventCategories.NOTIFICATION,
                message = "",
                arguments = mapOf("elapsed_ms" to (SystemClock.elapsedRealtime() - channelStartedAt))
            )
        }
        val buildStartedAt = SystemClock.elapsedRealtime()
        val notification = build(context, message, channelId)
        SleepMateLog.addStructured(
            context,
            eventId = DiagnosticEventIds.NOTIFICATION_OBJECT_BUILT,
            category = DiagnosticEventCategories.NOTIFICATION,
            message = "",
            arguments = mapOf("elapsed_ms" to (SystemClock.elapsedRealtime() - buildStartedAt))
        )
        val notifyStartedAt = SystemClock.elapsedRealtime()
        manager.notify(notificationId, notification)
        SleepMateLog.addStructured(
            context,
            eventId = DiagnosticEventIds.NOTIFICATION_MANAGER_RETURNED,
            category = DiagnosticEventCategories.NOTIFICATION,
            message = "",
            arguments = mapOf(
                "notify_elapsed_ms" to (SystemClock.elapsedRealtime() - notifyStartedAt),
                "total_elapsed_ms" to (SystemClock.elapsedRealtime() - publishStartedAt)
            )
        )
    }
}
