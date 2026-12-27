package com.sleepmate.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

class ProtectionBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) return

        val reason = if (action == Intent.ACTION_MY_PACKAGE_REPLACED) "应用更新完成" else "设备启动完成"
        val reasonCode = if (action == Intent.ACTION_MY_PACKAGE_REPLACED) "package_replaced" else "boot_completed"
        SleepMateLog.addStructured(
            context,
            eventId = DiagnosticEventIds.BOOT_BROADCAST_RECEIVED,
            category = DiagnosticEventCategories.LIFECYCLE,
            message = "${reason}广播已收到；检查更新/开机前保护是否处于开启状态",
            arguments = mapOf("reason" to reasonCode, "action" to action)
        )
        try {
            ProtectionService.restoreIfEnabled(context)
            SleepMateLog.addStructured(
                context,
                eventId = DiagnosticEventIds.BOOT_RESTORE_REQUESTED,
                category = DiagnosticEventCategories.LIFECYCLE,
                message = "${reason}恢复请求已执行；仅在此前保护状态为开启时尝试恢复",
                arguments = mapOf("reason" to reasonCode, "action" to action)
            )
        } catch (e: Exception) {
            // Some Android/OEM versions may reject starting a foreground
            // service from the background. Keep the saved user choice unchanged;
            // MainActivity retries when the user next opens the app.
            SleepMateLog.addStructured(
                context,
                eventId = DiagnosticEventIds.BOOT_RESTORE_FAILED,
                category = DiagnosticEventCategories.LIFECYCLE,
                message = "${reason}后自动恢复失败：${e.javaClass.simpleName}: ${e.message}；保留原保护开启状态，等待用户打开应用重试",
                arguments = mapOf(
                    "reason" to reasonCode,
                    "action" to action,
                    "exception_class" to e.javaClass.simpleName,
                    "exception_message" to (e.message ?: "")
                )
            )
            ProtectionService.notifyRecoveryRequired(context, ProtectionNotice.RecoveryReason.OPEN_APP_TO_RECOVER)
            Log.w("SleepMate", "$reason recovery deferred: ${e.javaClass.simpleName}: ${e.message}", e)
        }
    }
}
