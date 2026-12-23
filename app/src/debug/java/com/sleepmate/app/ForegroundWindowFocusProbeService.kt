package com.sleepmate.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import android.util.Log

/**
 * Debug-only probe for observing Android's reported interactive-window focus.
 *
 * It records window package names and the platform isFocused/isActive flags only.
 * It does not inspect view text, labels, or application content and is not used by
 * ProtectionService or any production foreground decision.
 */
class ForegroundWindowFocusProbeService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        serviceInfo = serviceInfo.apply {
            eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                AccessibilityEvent.TYPE_WINDOWS_CHANGED
            feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            notificationTimeout = 100
        }
        record("connected", null)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        record("eventType=${event.eventType}", event.packageName?.toString())
    }

    override fun onInterrupt() {
        record("interrupted", null)
    }

    private fun record(event: String, eventPackage: String?) {
        val windows = try {
            getWindows().map { window ->
                try {
                    val root = window.root
                    val packageName = try {
                        root?.packageName?.toString() ?: "unknown"
                    } finally {
                        root?.recycle()
                    }
                    WindowState(
                        id = window.id,
                        type = window.type,
                        packageName = packageName,
                        focused = window.isFocused,
                        active = window.isActive
                    )
                } finally {
                    window.recycle()
                }
            }
        } catch (error: Exception) {
            Log.w(TAG, "Unable to read interactive windows", error)
            SleepMateLog.addCritical(
                this,
                "窗口焦点验证：读取窗口失败；错误=${error.javaClass.simpleName}"
            )
            return
        }

        val focusedPackages = windows.filter { it.focused }
            .map { it.packageName }.distinct().sorted()
        val activePackages = windows.filter { it.active }
            .map { it.packageName }.distinct().sorted()
        val windowSummary = windows.joinToString(";") {
            "${it.packageName},id=${it.id},type=${it.type},focused=${it.focused},active=${it.active}"
        }
        val message = "窗口焦点验证：event=$event；eventPackage=${eventPackage ?: "unknown"}；" +
            "focusedPackages=$focusedPackages；activePackages=$activePackages；windows=[$windowSummary]"
        Log.i(TAG, message)
        SleepMateLog.addCritical(this, message)
    }

    private data class WindowState(
        val id: Int,
        val type: Int,
        val packageName: String,
        val focused: Boolean,
        val active: Boolean
    )

    private companion object {
        const val TAG = "WindowFocusProbe"
    }
}
