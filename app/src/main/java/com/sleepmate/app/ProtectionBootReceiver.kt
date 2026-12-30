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
        SleepMateLog.add(context, "${reason}广播已收到；检查更新/开机前保护是否处于开启状态")
        try {
            ProtectionService.restoreIfEnabled(context)
            SleepMateLog.add(context, "${reason}整机保护恢复请求已执行；仅在此前保护状态为开启时尝试恢复")
        } catch (e: Exception) {
            SleepMateLog.add(context, "${reason}后整机保护自动恢复失败：${e.javaClass.simpleName}: ${e.message}；保留原保护开启状态")
            Log.w("SleepMate", "$reason protection recovery deferred", e)
            ProtectionService.notifyRecoveryRequired(context, ProtectionNotice.RecoveryReason.OPEN_APP_TO_RECOVER)
        }

        // Battery monitoring has an independent desired state and recovery path.
        try {
            BatteryAlarmService.restoreIfEnabled(context)
            SleepMateLog.add(context, "${reason}电量监测恢复请求已执行；仅在电量报警配置启用时恢复")
        } catch (e: Exception) {
            SleepMateLog.add(context, "${reason}后电量监测自动恢复失败：${e.javaClass.simpleName}: ${e.message}")
            Log.w("SleepMate", "$reason battery-monitor recovery deferred", e)
        }
    }
}
