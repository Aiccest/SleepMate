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

        SleepMateLog.addStructured(
            context,
            eventId = DiagnosticEventIds.BOOT_BROADCAST_RECEIVED,
            category = DiagnosticEventCategories.LIFECYCLE,
            message = "",
            arguments = mapOf("action" to action)
        )
        try {
            ProtectionService.restoreIfEnabled(context)
            SleepMateLog.addStructured(
                context,
                eventId = DiagnosticEventIds.BOOT_RESTORE_REQUESTED,
                category = DiagnosticEventCategories.LIFECYCLE,
                message = "",
                arguments = mapOf("action" to action)
            )
        } catch (e: Exception) {
            // Some Android/OEM versions may reject starting a foreground
            // service from the background. Keep the saved user choice unchanged;
            // MainActivity retries when the user next opens the app.
            SleepMateLog.addStructured(
                context,
                eventId = DiagnosticEventIds.BOOT_RESTORE_FAILED,
                category = DiagnosticEventCategories.LIFECYCLE,
                message = "",
                arguments = mapOf(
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
