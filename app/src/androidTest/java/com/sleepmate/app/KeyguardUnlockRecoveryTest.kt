package com.sleepmate.app

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KeyguardUnlockRecoveryTest {

    @Test
    fun realKeyguardUnlockReconcilesForegroundMonitor() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val protectionPreferences = context.getSharedPreferences(
            "sleepmate_protection_state",
            Context.MODE_PRIVATE
        )
        val diagnosticPreferences = context.getSharedPreferences(
            "sleepmate_diagnostic_settings",
            Context.MODE_PRIVATE
        )
        val selectedAppPreferences = context.getSharedPreferences(
            "sleepguard_media_apps",
            Context.MODE_PRIVATE
        )

        try {
            protectionPreferences.edit().putBoolean("protection_enabled", true).commit()
            diagnosticPreferences.edit()
                .putBoolean("logging_enabled", true)
                .putBoolean("key_logs_enabled", true)
                .commit()
            context.getSharedPreferences(
                "sleepmate_diagnostic_logs",
                Context.MODE_PRIVATE
            ).edit()
                .putString("entries", "")
                .putString("critical_entries", "")
                .commit()
            selectedAppPreferences.edit().remove("selected_packages").commit()

            // Instrumentation runs in the test process and is not itself a visible app
            // activity. Bring SleepMate to the foreground before requesting its FGS;
            // Android 15 correctly rejects background FGS starts.
            context.startActivity(
                Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            )
            assertTrue("SleepMate activity did not become visible", waitUntil(10_000) {
                device.currentPackageName == context.packageName
            })
            val startIntent = Intent(context, ProtectionService::class.java)
                .setAction(ProtectionService.ACTION_START)
            context.startForegroundService(startIntent)

            assertTrue(
                "ProtectionService did not complete foreground promotion; diagnostics=" +
                    readDiagnosticLogs(context) + "\\nlogcat=" + device.executeShellCommand("logcat -d -t 300"),
                waitUntil(15_000) {
                    readDiagnosticLogs(context).contains("onStartCommand已完成前台提升")
                }
            )
            assertTrue(
                "Initial foreground monitor did not start",
                waitUntil(10_000) {
                    readDiagnosticLogs(context).contains("前台应用监测循环已启动")
                }
            )
            val initialMonitorStartCount = countOccurrences(
                readDiagnosticLogs(context),
                "前台应用监测循环已启动"
            )
            assertEquals("Initial monitor start was not recorded exactly once", 1, initialMonitorStartCount)

            val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            val keyguardManager = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
            assertTrue("Emulator test PIN was not configured", keyguardManager.isDeviceSecure)
            if (powerManager.isInteractive) {
                device.pressKeyCode(KeyEvent.KEYCODE_POWER)
                assertTrue(
                    "Emulator screen did not turn off",
                    waitUntil(5_000) { !powerManager.isInteractive }
                )
            }

            // The keyguard is observable after the display wakes and the lock screen is shown.
            device.pressKeyCode(KeyEvent.KEYCODE_POWER)
            assertTrue(
                "Emulator screen did not wake",
                waitUntil(5_000) { powerManager.isInteractive }
            )
            assertTrue(
                "Emulator did not show the keyguard after waking",
                waitUntil(5_000) { keyguardManager.isKeyguardLocked }
            )
            val display = device.displayWidth to device.displayHeight
            device.swipe(
                display.first / 2,
                display.second * 4 / 5,
                display.first / 2,
                display.second / 5,
                24
            )
            // The workflow configures a test-only PIN before instrumentation starts.
            // Enter it through the real keyguard UI so USER_PRESENT is generated naturally.
            // ADB input is delivered to the visible PIN entry UI and exercises the
            // actual secure-keyguard unlock path (including USER_PRESENT).
            device.executeShellCommand("input text 1234 && input keyevent 66")

            assertTrue(
                "Emulator remained on the keyguard after entering the test PIN",
                waitUntil(5_000) { !keyguardManager.isKeyguardLocked }
            )
            assertTrue(
                "The real unlock did not trigger the service's unlock recovery path",
                waitUntil(10_000) {
                    readDiagnosticLogs(context).contains(
                        "生命周期恢复请求触发前台监测重新刷新；原因=用户解锁后重新确认所选应用"
                    )
                }
            )
            assertTrue(
                "The foreground monitor did not restart after the unlock recovery request",
                waitUntil(10_000) {
                    countOccurrences(
                        readDiagnosticLogs(context),
                        "前台应用监测循环已启动"
                    ) > initialMonitorStartCount
                }
            )
        } finally {
            protectionPreferences.edit().putBoolean("protection_enabled", false).commit()
            context.stopService(Intent(context, ProtectionService::class.java))
        }
    }

    private fun waitUntil(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return true
            Thread.sleep(100)
        }
        return condition()
    }

    private fun countOccurrences(text: String, needle: String): Int {
        var count = 0
        var fromIndex = 0
        while (true) {
            val index = text.indexOf(needle, fromIndex)
            if (index < 0) return count
            count++
            fromIndex = index + needle.length
        }
    }

    private fun readDiagnosticLogs(context: Context): String {
        val preferences = context.getSharedPreferences(
            "sleepmate_diagnostic_logs",
            Context.MODE_PRIVATE
        )
        return preferences.getString("entries", "").orEmpty() + "\n" +
            preferences.getString("critical_entries", "").orEmpty()
    }
}
