package com.sleepmate.app

import android.app.AppOpsManager
import android.app.NotificationManager
import android.app.Application
import android.app.LocaleManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.LocaleList
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape
import kotlin.math.roundToInt
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale

data class InstalledMonitorApp(
    val packageName: String,
    val label: String,
    val icon: Bitmap
)

private enum class Screen {
    HOME, SETTINGS, MONITOR_APPS, STRATEGY, ABOUT, LOGS, THEME, LANGUAGE, RECOGNITION_EXPERIMENT
}

private enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK
}

private object ThemePreferences {
    private const val PREFS = "sleepmate_appearance"
    private const val KEY_THEME_MODE = "theme_mode"

    fun getMode(context: Context): ThemeMode {
        return try {
            val value = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_THEME_MODE, ThemeMode.SYSTEM.name)
            try {
                ThemeMode.valueOf(value ?: ThemeMode.SYSTEM.name)
            } catch (_: IllegalArgumentException) {
                ThemeMode.SYSTEM
            }
        } catch (error: Exception) {
            SleepMateLog.addStructuredCritical(context, eventId = DiagnosticEventIds.MAIN_ACTIVITY_OPERATION_FAILED, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("operation" to "theme_preference_read", "exception_class" to error.javaClass.simpleName, "exception_message" to (error.message ?: "")))
            ThemeMode.SYSTEM
        }
    }

    fun saveMode(context: Context, mode: ThemeMode): Boolean {
        val preferences = try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        } catch (error: Exception) {
            SleepMateLog.addStructuredCritical(context, eventId = DiagnosticEventIds.MAIN_ACTIVITY_OPERATION_FAILED, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("operation" to "theme_preferences_open", "exception_class" to error.javaClass.simpleName, "exception_message" to (error.message ?: "")))
            return false
        }
        val hadStoredValue = try {
            preferences.contains(KEY_THEME_MODE)
        } catch (error: Exception) {
            SleepMateLog.addStructuredCritical(context, eventId = DiagnosticEventIds.MAIN_ACTIVITY_OPERATION_FAILED, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("operation" to "theme_preference_inspect", "exception_class" to error.javaClass.simpleName, "exception_message" to (error.message ?: "")))
            return false
        }
        val previousValue = try {
            preferences.getString(KEY_THEME_MODE, ThemeMode.SYSTEM.name)
        } catch (error: Exception) {
            // Permit an explicit theme choice to replace a wrong-typed/corrupt value.
            SleepMateLog.addStructuredCritical(context, eventId = DiagnosticEventIds.MAIN_ACTIVITY_OPERATION_FAILED, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("operation" to "theme_preference_invalid", "exception_class" to error.javaClass.simpleName, "exception_message" to (error.message ?: "")))
            ThemeMode.SYSTEM.name
        }

        fun restorePreviousValue() {
            try {
                val rollback = preferences.edit()
                if (hadStoredValue) rollback.putString(KEY_THEME_MODE, previousValue)
                else rollback.remove(KEY_THEME_MODE)
                rollback.apply()
            } catch (_: Exception) {
                // Preserve the original persistence failure.
            }
        }

        return try {
            val committed = preferences.edit()
                .putString(KEY_THEME_MODE, mode.name)
                .commit()
            if (committed) true else {
                restorePreviousValue()
                SleepMateLog.addStructuredCritical(context, eventId = DiagnosticEventIds.MAIN_ACTIVITY_OPERATION_FAILED, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("operation" to "theme_preference_commit"))
                false
            }
        } catch (error: Exception) {
            restorePreviousValue()
            SleepMateLog.addStructuredCritical(context, eventId = DiagnosticEventIds.MAIN_ACTIVITY_OPERATION_FAILED, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("operation" to "theme_preference_save", "exception_class" to error.javaClass.simpleName, "exception_message" to (error.message ?: "")))
            false
        }
    }
}

private object AppLanguagePreferences {
    private const val PREFS = "sleepmate_language"
    private const val KEY_LANGUAGE_TAG = "application_language"

    fun getLanguage(context: Context): String {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.getSystemService(LocaleManager::class.java)
                    ?.applicationLocales
                    ?.toLanguageTags()
                    .orEmpty()
            } else {
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(KEY_LANGUAGE_TAG, "")
                    .orEmpty()
            }
        } catch (_: Exception) {
            ""
        }
    }

    fun setLanguage(context: Context, languageTag: String): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val manager = context.getSystemService(LocaleManager::class.java) ?: return false
                manager.applicationLocales = LocaleList.forLanguageTags(languageTag)
                true
            } else {
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_LANGUAGE_TAG, languageTag)
                    .commit()
            }
        } catch (_: Exception) {
            false
        }
    }

    fun wrapContext(base: Context): Context {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return base
        val languageTag = getLanguage(base)
        if (languageTag.isBlank()) return base

        val locale = Locale.forLanguageTag(languageTag)
        Locale.setDefault(locale)
        val configuration = android.content.res.Configuration(base.resources.configuration)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            configuration.setLocales(LocaleList(locale))
        } else {
            @Suppress("DEPRECATION")
            configuration.locale = locale
        }
        return base.createConfigurationContext(configuration)
    }
}

class SleepMateApplication : Application() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(AppLanguagePreferences.wrapContext(base))
    }
}

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguagePreferences.wrapContext(newBase))
    }
    var adminActive by mutableStateOf(false)
    var usageAccessGranted by mutableStateOf(false)
    var overlayPermissionGranted by mutableStateOf(false)
    var notificationsGranted by mutableStateOf(true)
    var cameraGranted by mutableStateOf(false)
    var installedMonitorApps by mutableStateOf<List<InstalledMonitorApp>>(emptyList())
    var appsLoading by mutableStateOf(false)
    private var appLoadJob: Job? = null
    private val appListRefreshRequests = AppListRefreshRequests()
    // Icons removed from the published app list stay owned until Activity teardown,
    // avoiding recycling a Bitmap that Compose may still be drawing from the previous frame.
    private val retiredAppIconBitmaps = ArrayList<Bitmap>()
    var onSystemHomePressed: (() -> Unit)? = null

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        onSystemHomePressed?.invoke()
    }

    private val cameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        cameraGranted = granted
        SleepMateLog.addStructured(this, eventId = DiagnosticEventIds.MAIN_ACTIVITY_STATE_SNAPSHOT, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("operation" to "camera_permission_result", "granted" to granted))
        refreshPermissions()
    }
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        notificationsGranted = granted
        SleepMateLog.addStructured(this, eventId = DiagnosticEventIds.MAIN_ACTIVITY_STATE_SNAPSHOT, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("operation" to "notification_permission_result", "granted" to granted, "sdk" to Build.VERSION.SDK_INT, "rationale" to shouldShowRequestPermissionRationale(android.Manifest.permission.POST_NOTIFICATIONS)))
        refreshPermissions()
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Submit recovery before synchronous permission/system-service snapshots.
        // The service owns its own runtime permission checks; UI refresh is not a
        // prerequisite for restoring the user's already-enabled protection.
        restoreProtectionSafely("activity_created")
        refreshPermissions()
        setContent { SleepMateApp(this) }
    }

    private fun restoreProtectionSafely(reason: String) {
        try {
            ProtectionService.restoreIfEnabled(this)
        } catch (error: Exception) {
            // Automatic recovery is best-effort. A platform/OEM rejection must
            // not crash the UI or overwrite the user's persisted desired state.
            SleepMateLog.addStructured(this, eventId = DiagnosticEventIds.MAIN_ACTIVITY_OPERATION_FAILED, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("operation" to "protection_recovery", "reason" to reason, "exception_class" to error.javaClass.simpleName, "exception_message" to (error.message ?: "")))
            ProtectionService.notifyRecoveryRequired(this, ProtectionNotice.RecoveryReason.SYSTEM_REJECTED_START)
        }
    }

    override fun onDestroy() {
        appListRefreshRequests.clear()
        appLoadJob?.cancel()
        appLoadJob = null
        try {
            super.onDestroy()
        } finally {
            // Compose has been disposed with the Activity. Release both currently
            // published icons and icons retired by earlier app-list refreshes.
            retiredAppIconBitmaps.forEach { bitmap ->
                try {
                    bitmap.takeIf { !it.isRecycled }?.recycle()
                } catch (_: Exception) {
                    // Continue releasing the remaining launcher icons.
                }
            }
            installedMonitorApps.forEach { app ->
                try {
                    app.icon.takeIf { !it.isRecycled }?.recycle()
                } catch (_: Exception) {
                    // Continue releasing the remaining launcher icons.
                }
            }
            retiredAppIconBitmaps.clear()
            installedMonitorApps = emptyList()
        }
    }

    override fun onResume() {
        super.onResume()
        // Reconcile protection first so permission and package-list refresh work
        // cannot postpone a missing foreground service's restart request.
        restoreProtectionSafely("activity_resumed")
        // Package/icon enumeration is needed on return from external settings,
        // not during the initial permission snapshot or every protection start.
        refreshPermissions(refreshAppList = true)
    }

    private fun isProtectionNotificationChannelEnabled(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
        return try {
            val channel = getSystemService(NotificationManager::class.java)
                .getNotificationChannel(ProtectionService.PROTECTION_NOTIFICATION_CHANNEL_ID)
            channel == null || channel.importance != NotificationManager.IMPORTANCE_NONE
        } catch (error: Exception) {
            SleepMateLog.addStructured(this, eventId = DiagnosticEventIds.MAIN_ACTIVITY_OPERATION_FAILED, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("operation" to "notification_channel_query", "exception_class" to error.javaClass.simpleName, "exception_message" to (error.message ?: "")))
            false
        }
    }

    fun requestCamera() = cameraPermission.launch(android.Manifest.permission.CAMERA)

    fun refreshPermissions(refreshAppList: Boolean = false) {
        cameraGranted = checkSelfPermission(android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val previousNotificationsGranted = notificationsGranted
        val appNotificationsEnabled = try {
            androidx.core.app.NotificationManagerCompat.from(this).areNotificationsEnabled()
        } catch (e: Exception) {
            SleepMateLog.addStructured(this, eventId = DiagnosticEventIds.MAIN_ACTIVITY_OPERATION_FAILED, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("operation" to "notification_state_query", "exception_class" to e.javaClass.simpleName, "exception_message" to (e.message ?: "")))
            false
        }
        val postNotificationsPermissionGranted = Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val protectionChannelEnabled = isProtectionNotificationChannelEnabled()
        notificationsGranted = appNotificationsEnabled &&
            postNotificationsPermissionGranted &&
            protectionChannelEnabled
        if (previousNotificationsGranted != notificationsGranted) {
            SleepMateLog.addStructured(this, eventId = DiagnosticEventIds.MAIN_ACTIVITY_STATE_SNAPSHOT, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("operation" to "notification_availability_changed", "previous_state" to previousNotificationsGranted, "current_state" to notificationsGranted, "sdk" to Build.VERSION.SDK_INT))
        }
        SleepMateLog.addStructured(this, eventId = DiagnosticEventIds.MAIN_ACTIVITY_STATE_SNAPSHOT, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("operation" to "permission_snapshot", "sdk" to Build.VERSION.SDK_INT, "post_notifications_permission" to postNotificationsPermissionGranted, "app_notifications_enabled" to appNotificationsEnabled, "protection_channel_enabled" to protectionChannelEnabled, "displayed_granted" to notificationsGranted))
        val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        adminActive = dpm.isAdminActive(ComponentName(this, SleepGuardAdminReceiver::class.java))
        val ops = getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        usageAccessGranted = try {
            ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), packageName) == AppOpsManager.MODE_ALLOWED
        } catch (_: Exception) { false }
        overlayPermissionGranted = Settings.canDrawOverlays(this)
        if (refreshAppList) loadLaunchableApps()
    }

    @Suppress("DEPRECATION")
    private fun loadLaunchableApps() {
        if (appsLoading) {
            // Preserve refresh requests received during a slow package/icon query.
            // Repeated requests coalesce into one follow-up query after publication.
            appListRefreshRequests.markPending()
            return
        }
        appLoadJob?.cancel()
        appLoadJob = lifecycleScope.launch {
            appsLoading = true
            // Keep ownership until the completed list is published to Activity state.
            // withContext can finish its IO block and still report cancellation before
            // returning the result to this coroutine.
            var pendingApps: List<InstalledMonitorApp>? = null
            try {
                val apps = withContext(Dispatchers.IO) {
                    val ownedApps = ArrayList<InstalledMonitorApp>()
                    try {
                        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                        packageManager.queryIntentActivities(launcherIntent, 0)
                            // Keep one launcher Activity per package before allocating native icon bitmaps.
                            .distinctBy { it.activityInfo?.packageName }
                            .forEach { info ->
                                // Package/icon loading is synchronous inside this IO block.
                                // Observe cancellation between packages instead of finishing
                                // an obsolete full scan after Activity recreation.
                                currentCoroutineContext().ensureActive()
                                val appPackage = info.activityInfo?.packageName ?: return@forEach
                                if (appPackage == packageName) return@forEach
                                var ownedBitmap: Bitmap? = null
                                try {
                                    val drawable = info.loadIcon(packageManager)
                                    val width = 96
                                    val bitmap = Bitmap.createBitmap(width, width, Bitmap.Config.ARGB_8888)
                                    ownedBitmap = bitmap
                                    val canvas = Canvas(bitmap)
                                    drawable.setBounds(0, 0, width, width)
                                    drawable.draw(canvas)
                                    val appLabel = info.loadLabel(packageManager)?.toString()?.ifBlank { appPackage } ?: appPackage
                                    ownedApps += InstalledMonitorApp(
                                        packageName = appPackage,
                                        label = appLabel,
                                        icon = bitmap
                                    )
                                    ownedBitmap = null
                                } catch (error: Throwable) {
                                    try {
                                        ownedBitmap?.takeIf { !it.isRecycled }?.recycle()
                                    } catch (_: Exception) {
                                        // Preserve the original icon-loading failure.
                                    }
                                    if (error is CancellationException || error is Error) throw error
                                }
                            }
                        val sortedApps = ownedApps.sortedBy { it.label.lowercase() }
                        pendingApps = sortedApps
                        // Ownership has moved to pendingApps; the outer finally block
                        // now handles cancellation before publication to Compose state.
                        ownedApps.clear()
                        sortedApps
                    } catch (error: Throwable) {
                        ownedApps.forEach { app ->
                            try {
                                app.icon.takeIf { !it.isRecycled }?.recycle()
                            } catch (_: Exception) {
                                // Continue releasing the remaining icons.
                            }
                        }
                        throw error
                    }
                }
                // Reuse existing icons for packages that remain in the list. A refresh
                // must not orphan the previous list's native Bitmaps or replace every
                // icon with a second allocation for the same installed application.
                val previousByPackage = installedMonitorApps.associateBy { it.packageName }.toMutableMap()
                val publishedApps = ArrayList<InstalledMonitorApp>(apps.size)
                apps.forEach { loadedApp ->
                    val previousApp = previousByPackage.remove(loadedApp.packageName)
                    if (previousApp != null) {
                        try {
                            loadedApp.icon.takeIf { !it.isRecycled }?.recycle()
                        } catch (_: Exception) {
                            // Reusing the previous icon is still safe if this redundant
                            // newly loaded bitmap cannot be recycled.
                        }
                        publishedApps += loadedApp.copy(icon = previousApp.icon)
                    } else {
                        publishedApps += loadedApp
                    }
                }
                // Removed-package icons are no longer displayed, but retain ownership
                // until Activity teardown so an already-recorded Compose draw cannot
                // race with Bitmap.recycle().
                previousByPackage.values.forEach { retiredAppIconBitmaps += it.icon }
                installedMonitorApps = publishedApps
                // Transfer Bitmap ownership only after the new list is published.
                // If state publication fails, pendingApps still owns every new icon
                // and the finally block can release them.
                pendingApps = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SleepMateLog.addStructured(this@MainActivity, eventId = DiagnosticEventIds.MAIN_ACTIVITY_OPERATION_FAILED, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("operation" to "launchable_app_loading", "exception_class" to e.javaClass.simpleName, "exception_message" to (e.message ?: "")))
            } finally {
                pendingApps?.forEach { app ->
                    try {
                        app.icon.takeIf { !it.isRecycled }?.recycle()
                    } catch (_: Exception) {
                        // One failed recycle must not prevent releasing other icons.
                    }
                }
                appsLoading = false
                if (appListRefreshRequests.consumePending() &&
                    !isFinishing && !isDestroyed && !isChangingConfigurations
                ) {
                    loadLaunchableApps()
                }
            }
        }
    }

    fun requestNotificationsIfNeeded() {
        val runtimePermissionGranted = Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        SleepMateLog.addStructured(this, eventId = DiagnosticEventIds.MAIN_ACTIVITY_STATE_SNAPSHOT, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("operation" to "notification_settings_entry", "sdk" to Build.VERSION.SDK_INT, "post_notifications_permission" to runtimePermissionGranted, "displayed_granted" to notificationsGranted))
        if (Build.VERSION.SDK_INT >= 33 && !runtimePermissionGranted) {
            try {
                notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            } catch (e: Exception) {
                SleepMateLog.addStructured(this, eventId = DiagnosticEventIds.MAIN_ACTIVITY_OPERATION_FAILED, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("operation" to "notification_permission_request", "exception_class" to e.javaClass.simpleName, "exception_message" to (e.message ?: "")))
                throw e
            }
            return
        }

        // The app-wide notification switch and the protection channel can be
        // disabled independently on Android 8+. Route to the exact setting that
        // is blocking the foreground/recovery notification.
        val appNotificationsEnabled =
            androidx.core.app.NotificationManagerCompat.from(this).areNotificationsEnabled()
        val protectionChannelEnabled = isProtectionNotificationChannelEnabled()
        val notificationSettingsIntent = when {
            !appNotificationsEnabled && Build.VERSION.SDK_INT >= 26 ->
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            !appNotificationsEnabled ->
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
            !protectionChannelEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ->
                Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                    .putExtra(Settings.EXTRA_CHANNEL_ID, ProtectionService.PROTECTION_NOTIFICATION_CHANNEL_ID)
            else -> null
        }
        if (notificationSettingsIntent != null) {
            openSystemSettings(notificationSettingsIntent, getString(R.string.settings_app_notifications))
        } else {
            
        }
    }
    private fun openSystemSettings(intent: Intent, failureLabel: String) {
        try {
            startActivity(intent)
        } catch (error: Exception) {
            android.widget.Toast.makeText(
                this,
                getString(R.string.settings_open_failed, failureLabel, error.javaClass.simpleName),
                android.widget.Toast.LENGTH_LONG
            ).show()
        }
    }

    fun openUsageAccess() =
        openSystemSettings(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS), getString(R.string.settings_usage_access))

    fun openOverlayPermission() {
        val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
        openSystemSettings(intent, getString(R.string.settings_overlay_permission))
    }

    fun openAdminActivation() {
        val component = ComponentName(this, SleepGuardAdminReceiver::class.java)
        val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
            putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, component)
            putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, getString(R.string.admin_description))
        }
        openSystemSettings(intent, getString(R.string.settings_device_admin))
    }
}

@Composable
private fun SleepMateApp(activity: MainActivity) {
    var screen by rememberSaveable { mutableStateOf(Screen.HOME.name) }
    fun navigateBackOneLevel() {
        screen = when (Screen.valueOf(screen)) {
            Screen.SETTINGS -> Screen.HOME.name
            else -> Screen.SETTINGS.name
        }
    }
    DisposableEffect(activity) {
        activity.onSystemHomePressed = { screen = Screen.HOME.name }
        onDispose { activity.onSystemHomePressed = null }
    }
    BackHandler(enabled = Screen.valueOf(screen) != Screen.HOME) {
        navigateBackOneLevel()
    }
    var themeMode by remember { mutableStateOf(ThemePreferences.getMode(activity)) }
    val systemDark = isSystemInDarkTheme()
    val useDarkTheme = when (themeMode) {
        ThemeMode.SYSTEM -> systemDark
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val running by ProtectionService.running.collectAsState()
    var selectedPackages by remember {
        mutableStateOf(
            try {
                MediaAppPreferences.getSelectedPackages(activity)
            } catch (error: Exception) {
                SleepMateLog.addStructured(activity, eventId = DiagnosticEventIds.MAIN_ACTIVITY_OPERATION_FAILED, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("operation" to "selected_app_configuration_read", "exception_class" to error.javaClass.simpleName, "exception_message" to (error.message ?: "")))
                emptySet()
            }
        )
    }

    fun updateSelection(updated: Set<String>) {
        try {
            MediaAppPreferences.saveSelectedPackages(activity, updated)
        } catch (error: Exception) {
            SleepMateLog.addStructured(activity, eventId = DiagnosticEventIds.MAIN_ACTIVITY_OPERATION_FAILED, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("operation" to "selected_app_configuration_save", "exception_class" to error.javaClass.simpleName, "exception_message" to (error.message ?: "")))
            android.widget.Toast.makeText(
                activity,
                activity.getString(R.string.toast_selection_save_failed),
                android.widget.Toast.LENGTH_LONG
            ).show()
            return
        }
        selectedPackages = updated
        if (ProtectionService.running.value) {
            // Invalidate a refresh that captured the previous selection before
            // ACTION_SELECTION_CHANGED is queued to the service.
            ProtectionService.invalidateForegroundRefreshForSelectionChange()
            try {
                activity.startService(
                    Intent(activity, ProtectionService::class.java)
                        .setAction(ProtectionService.ACTION_SELECTION_CHANGED)
                )
            } catch (error: Exception) {
                SleepMateLog.addStructured(activity, eventId = DiagnosticEventIds.MAIN_ACTIVITY_OPERATION_FAILED, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("operation" to "selected_app_change_notification", "exception_class" to error.javaClass.simpleName, "exception_message" to (error.message ?: "")))
            }
        }
    }

    MaterialTheme(colorScheme = if (useDarkTheme) darkColorScheme() else lightColorScheme()) {
        val statusBarColor = MaterialTheme.colorScheme.background.toArgb()
        val useDarkStatusBarIcons = !useDarkTheme
        SideEffect {
            activity.window.statusBarColor = statusBarColor
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
                val decorView = activity.window.decorView
                val currentFlags = decorView.systemUiVisibility
                decorView.systemUiVisibility = if (useDarkStatusBarIcons) {
                    currentFlags or android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                } else {
                    currentFlags and android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
                }
            }
        }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            when (Screen.entries.firstOrNull { it.name == screen } ?: Screen.HOME) {
                Screen.HOME -> HomeScreen(
                    activity = activity,
                    running = running,
                    selectedCount = selectedPackages.size,
                    onSettings = { screen = Screen.SETTINGS.name },
                    onStart = {
                        activity.refreshPermissions()
                        if (selectedPackages.isEmpty()) {
                            android.widget.Toast.makeText(
                                activity,
                                activity.getString(R.string.toast_select_apps_first),
                                android.widget.Toast.LENGTH_LONG
                            ).show()
                        } else if (!activity.cameraGranted) activity.requestCamera()
                        else if (!activity.usageAccessGranted) activity.openUsageAccess()
                        else if (!activity.overlayPermissionGranted) activity.openOverlayPermission()
                        else {
                            if (!activity.adminActive) {
                                android.widget.Toast.makeText(
                                    activity,
                                    activity.getString(R.string.toast_admin_inactive_warning),
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                            }
                            try {
                                ProtectionService.start(activity)
                            } catch (error: Exception) {
                                SleepMateLog.addStructured(activity, eventId = DiagnosticEventIds.MAIN_ACTIVITY_OPERATION_FAILED, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("operation" to "protection_service_start", "exception_class" to error.javaClass.simpleName, "exception_message" to (error.message ?: "")))
                                // Publish only if the explicit start intent remains
                                // enabled and no service actually reached foreground.
                                ProtectionService.notifyRecoveryRequired(activity, ProtectionNotice.RecoveryReason.SYSTEM_REJECTED_START)
                                android.widget.Toast.makeText(
                                    activity,
                                    activity.getString(R.string.toast_protection_start_failed),
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    },
                    onStop = {
                        try {
                            val desiredStatePersisted = ProtectionService.stop(activity)
                            if (!desiredStatePersisted) {
                                android.widget.Toast.makeText(
                                    activity,
                                    activity.getString(R.string.toast_stop_state_not_saved),
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                            }
                        } catch (error: Exception) {
                            SleepMateLog.addStructured(activity, eventId = DiagnosticEventIds.MAIN_ACTIVITY_OPERATION_FAILED, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("operation" to "protection_service_stop", "exception_class" to error.javaClass.simpleName, "exception_message" to (error.message ?: "")))
                            android.widget.Toast.makeText(
                                activity,
                                activity.getString(R.string.toast_protection_stop_failed),
                                android.widget.Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                )
                Screen.SETTINGS -> SettingsScreen(
                    onBack = { screen = Screen.HOME.name },
                    onMonitorApps = { screen = Screen.MONITOR_APPS.name },
                    onStrategy = { screen = Screen.STRATEGY.name },
                    onAbout = { screen = Screen.ABOUT.name },
                    onLogs = { screen = Screen.LOGS.name },
                    onTheme = { screen = Screen.THEME.name },
                    onLanguage = { screen = Screen.LANGUAGE.name },
                    onRecognitionExperiment = { screen = Screen.RECOGNITION_EXPERIMENT.name },
                    onTestLock = {
                        try {
                            activity.refreshPermissions()
                            if (activity.adminActive) {
                                val devicePolicyManager =
                                    activity.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
                                        ?: throw IllegalStateException(activity.getString(R.string.toast_device_policy_unavailable))
                                devicePolicyManager.lockNow()
                            } else {
                                activity.openAdminActivation()
                            }
                        } catch (error: Exception) {
                            android.widget.Toast.makeText(
                                activity,
                                activity.getString(R.string.toast_lock_test_failed, error.javaClass.simpleName, error.message ?: activity.getString(R.string.unknown_error)),
                                android.widget.Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                )
                Screen.MONITOR_APPS -> MonitorAppsScreen(
                    activity = activity,
                    selectedPackages = selectedPackages,
                    onBack = { screen = Screen.SETTINGS.name },
                    onSelectionChanged = ::updateSelection
                )
                Screen.STRATEGY -> StrategyScreen(onBack = { screen = Screen.SETTINGS.name })
                Screen.ABOUT -> AboutScreen(activity = activity, onBack = { screen = Screen.SETTINGS.name })
                Screen.LOGS -> LogsScreen(activity = activity, onBack = { screen = Screen.SETTINGS.name })
                Screen.RECOGNITION_EXPERIMENT -> RecognitionExperimentScreen(
                    activity = activity,
                    cameraGranted = activity.cameraGranted,
                    onRequestCamera = { activity.requestCamera() },
                    onBack = { screen = Screen.SETTINGS.name }
                )
                Screen.LANGUAGE -> LanguageScreen(
                    selectedTag = AppLanguagePreferences.getLanguage(activity),
                    onBack = { screen = Screen.SETTINGS.name },
                    onSelect = { languageTag ->
                        if (AppLanguagePreferences.setLanguage(activity, languageTag)) {
                            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                                activity.recreate()
                            }
                        } else {
                            android.widget.Toast.makeText(
                                activity,
                                activity.getString(R.string.toast_language_save_failed),
                                android.widget.Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                )
                Screen.THEME -> ThemeScreen(
                    selected = themeMode,
                    onBack = { screen = Screen.SETTINGS.name },
                    onSelect = {
                        if (ThemePreferences.saveMode(activity, it)) {
                            themeMode = it
                        } else {
                            android.widget.Toast.makeText(
                                activity,
                                activity.getString(R.string.toast_theme_save_failed),
                                android.widget.Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                )
            }
        }
    }
}

@Composable
internal fun PageHeader(title: String, onBack: () -> Unit, showBrand: Boolean = false) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .heightIn(min = 68.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            if (showBrand) {
                Text(
                    "SLEEPMATE",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold
                )
            }
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                softWrap = true
            )
        }
        TextButton(
            onClick = onBack,
            modifier = Modifier.width(88.dp),
            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)
        ) {
            Text(
                stringResource(R.string.back),
                maxLines = 2,
                softWrap = true,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
        }
    }
}

@Composable
private fun PageContentCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(modifier = modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content
        )
    }
}

@Composable
private fun HomeScreen(
    activity: MainActivity,
    running: Boolean,
    selectedCount: Int,
    onSettings: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit
) {
    var intervalMinutes by rememberSaveable { mutableStateOf(DetectionIntervalPreferences.getMinutes(activity)) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Image(
                painter = painterResource(R.drawable.ic_sleepmate_content),
                contentDescription = stringResource(R.string.content_description_app_icon),
                modifier = Modifier.size(48.dp),
                contentScale = ContentScale.Fit
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("SleepMate", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                Text(stringResource(R.string.tagline), style = MaterialTheme.typography.bodySmall)
            }
            TextButton(
                onClick = onSettings,
                modifier = Modifier.width(88.dp),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)
            ) {
                Text(
                    stringResource(R.string.home_settings),
                    maxLines = 2,
                    softWrap = true,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Column(
                        Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            stringResource(R.string.home_protection_status),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            stringResource(R.string.home_interval_minutes, intervalMinutes),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Button(
                        onClick = onStart,
                        enabled = !running,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Text(stringResource(R.string.home_enable), softWrap = true)
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        stringResource(if (running) R.string.home_running else R.string.home_stopped),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyLarge
                    )
                    OutlinedButton(
                        onClick = onStop,
                        enabled = running,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Text(stringResource(R.string.home_stop), softWrap = true)
                    }
                }
                Text(stringResource(R.string.home_selected_apps, selectedCount), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (running && !activity.usageAccessGranted) {
                    Text(
                        stringResource(R.string.home_usage_access_missing),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                Slider(
                    value = intervalMinutes.toFloat(),
                    onValueChange = { value ->
                        intervalMinutes = (value / 5f).roundToInt() * 5
                    },
                    valueRange = 5f..30f,
                    steps = 4,
                    enabled = !running,
                    onValueChangeFinished = {
                        if (!DetectionIntervalPreferences.saveMinutes(activity, intervalMinutes)) {
                            intervalMinutes = DetectionIntervalPreferences.getMinutes(activity)
                            SleepMateLog.addStructured(activity, eventId = DiagnosticEventIds.MAIN_ACTIVITY_OPERATION_FAILED, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("operation" to "detection_interval_preference_save"))
                            android.widget.Toast.makeText(
                                activity,
                                activity.getString(R.string.toast_interval_save_failed),
                                android.widget.Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    listOf(5, 10, 15, 20, 25, 30).forEach { minute ->
                        Text("$minute", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Text(
                    stringResource(R.string.home_interval_description_camera),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (running) {
                    Text(
                        stringResource(R.string.home_interval_running_warning),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.home_permission_status), style = MaterialTheme.typography.titleMedium)
                PermissionLine(
                    stringResource(R.string.home_notifications),
                    activity.notificationsGranted,
                    statusOverride = stringResource(
                        if (activity.notificationsGranted) R.string.home_notifications_available
                        else R.string.home_notifications_unavailable
                    ),
                    // Android 13+ may need the runtime permission; older versions
                    // can still have app notifications disabled in system settings.
                    onClick = if (!activity.notificationsGranted) {
                        { activity.requestNotificationsIfNeeded() }
                    } else null
                )
                PermissionLine(stringResource(R.string.home_camera), activity.cameraGranted) {
                    activity.requestCamera()
                }
                PermissionLine(stringResource(R.string.home_usage), activity.usageAccessGranted) {
                    activity.openUsageAccess()
                }
                PermissionLine(stringResource(R.string.home_overlay), activity.overlayPermissionGranted) {
                    activity.openOverlayPermission()
                }
                PermissionLine(stringResource(R.string.home_admin), activity.adminActive) {
                    activity.openAdminActivation()
                }
                Text(
                    stringResource(R.string.home_admin_permission_help),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (activity.adminActive) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error
                )
                Text(
                    stringResource(R.string.home_overlay_permission_help),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                TextButton(onClick = { activity.refreshPermissions() }, modifier = Modifier.align(Alignment.End)) { Text(stringResource(R.string.home_refresh)) }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.system_operation_tips), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.oem_background_tip))
                Text(stringResource(R.string.app_list_limitation), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun PermissionLine(
    label: String,
    granted: Boolean,
    statusOverride: String? = null,
    onClick: (() -> Unit)? = null
) {
    val rowModifier = Modifier.fillMaxWidth()
        .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
        .padding(vertical = 7.dp, horizontal = 2.dp)
    Row(
        rowModifier,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            label,
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.bodyLarge
        )
        Text(
            statusOverride ?: if (granted) stringResource(R.string.home_granted) else stringResource(R.string.home_not_granted),
            modifier = Modifier.weight(1f),
            textAlign = androidx.compose.ui.text.style.TextAlign.End,
            color = if (granted) Color(0xFF16845B) else MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodyMedium
        )
    }
}

@Composable
private fun SettingsScreen(
    onBack: () -> Unit,
    onMonitorApps: () -> Unit,
    onStrategy: () -> Unit,
    onAbout: () -> Unit,
    onLogs: () -> Unit,
    onTheme: () -> Unit,
    onLanguage: () -> Unit,
    onRecognitionExperiment: () -> Unit,
    onTestLock: () -> Unit
) {
    Column(Modifier.fillMaxSize()) {
        PageHeader(stringResource(R.string.home_settings), onBack, showBrand = true)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            SettingsEntry(stringResource(R.string.apps_title), stringResource(R.string.apps_subtitle), onMonitorApps)
            SettingsEntry(stringResource(R.string.strategy_title), stringResource(R.string.strategy_subtitle), onStrategy)
            SettingsEntry(stringResource(R.string.app_language_title), stringResource(R.string.app_language_subtitle), onLanguage)
            SettingsEntry(stringResource(R.string.theme_screen_title), stringResource(R.string.theme_entry_subtitle), onTheme)
            SettingsEntry(stringResource(R.string.recognition_experiment), stringResource(R.string.recognition_experiment_subtitle), onRecognitionExperiment)
            SettingsEntry(stringResource(R.string.logs), stringResource(R.string.logs_subtitle), onLogs)
            SettingsEntry(stringResource(R.string.about), stringResource(R.string.about_subtitle), onAbout)
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.accessibility), style = MaterialTheme.typography.titleMedium)
            OutlinedButton(onClick = onTestLock, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.test_screen_lock)) }
            Text(stringResource(R.string.test_lock_description), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SettingsEntry(title: String, subtitle: String, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("›", style = MaterialTheme.typography.headlineMedium)
        }
    }
}

@Composable
private fun MonitorAppsScreen(
    activity: MainActivity,
    selectedPackages: Set<String>,
    onBack: () -> Unit,
    onSelectionChanged: (Set<String>) -> Unit
) {
    var query by rememberSaveable { mutableStateOf("") }
    val allApps = activity.installedMonitorApps
    val sortedApps = remember(allApps, selectedPackages) {
        allApps.sortedWith(
            compareByDescending<InstalledMonitorApp> { it.packageName in selectedPackages }
                .thenBy { it.label.lowercase() }
        )
    }
    val listState = rememberLazyListState()
    val filteredApps = remember(sortedApps, query) {
        if (query.isBlank()) sortedApps
        else sortedApps.filter {
            it.label.contains(query.trim(), ignoreCase = true) ||
                it.packageName.contains(query.trim(), ignoreCase = true)
        }
    }

    Column(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        PageHeader(stringResource(R.string.apps_title), onBack, showBrand = true)
        PageContentCard(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.apps_search)) },
                singleLine = true,
                trailingIcon = {
                    if (query.isNotEmpty()) TextButton(onClick = { query = "" }) { Text(stringResource(R.string.clear)) }
                }
            )
            Text(
                stringResource(R.string.monitor_when_selected_visible),
                modifier = Modifier.fillMaxWidth(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(stringResource(R.string.selected_count, selectedPackages.size), style = MaterialTheme.typography.labelLarge)
                TextButton(
                    onClick = { activity.refreshPermissions(refreshAppList = true) },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                ) { Text(stringResource(R.string.apps_refresh)) }
            }
        }

        Card(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 16.dp)) {
            when {
                activity.appsLoading -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
                filteredApps.isEmpty() -> {
                    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                        Text(if (allApps.isEmpty()) stringResource(R.string.apps_empty) else stringResource(R.string.no_matching_apps))
                    }
                }
                else -> {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        items(filteredApps, key = { it.packageName }) { app ->
                            val selected = app.packageName in selectedPackages
                            Row(
                                Modifier.fillMaxWidth()
                                    .clickable {
                                        val viewportIndex = listState.firstVisibleItemIndex
                                        val viewportOffset = listState.firstVisibleItemScrollOffset
                                        val updated = selectedPackages.toMutableSet()
                                        if (selected) updated.remove(app.packageName) else updated.add(app.packageName)
                                        listState.requestScrollToItem(viewportIndex, viewportOffset)
                                        onSelectionChanged(updated)
                                    }
                                    .padding(vertical = 9.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Image(
                                    bitmap = app.icon.asImageBitmap(),
                                    contentDescription = stringResource(R.string.app_icon_content_description, app.label),
                                    modifier = Modifier.size(42.dp),
                                    contentScale = ContentScale.Fit
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(app.label, style = MaterialTheme.typography.bodyLarge)
                                    Text(app.packageName, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Checkbox(checked = selected, onCheckedChange = null)
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                        }
                    }
                }
            }
        }
        if (selectedPackages.isEmpty()) {
            Text(
                stringResource(R.string.apps_none_selected),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

@Composable
private fun StrategyScreen(onBack: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        PageHeader(stringResource(R.string.strategy_title), onBack, showBrand = true)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            PageContentCard {
                Text(stringResource(R.string.strategy_permissions), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(stringResource(R.string.strategy_notification))
                Text(stringResource(R.string.strategy_camera))
                Text(stringResource(R.string.strategy_usage))
                Text(stringResource(R.string.strategy_overlay_camera))
                Text(stringResource(R.string.strategy_admin))
            }
            PageContentCard {
                Text(stringResource(R.string.strategy_workflow), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(stringResource(R.string.strategy_step1))
                Text(stringResource(R.string.strategy_step2_camera))
                Text(stringResource(R.string.strategy_step3_camera))
                Text(stringResource(R.string.strategy_step4_camera))
            }
            PageContentCard {
                Text(stringResource(R.string.strategy_privacy), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(stringResource(R.string.strategy_privacy_camera))
                Text(stringResource(R.string.strategy_interval_limit))
                Text(stringResource(R.string.strategy_system_limit))
            }
        }
    }
}

@Composable
private fun LogsScreen(activity: MainActivity, onBack: () -> Unit) {
    var experimentLogsSelected by rememberSaveable { mutableStateOf(false) }
    fun readSelectedLogs(): List<DiagnosticLogRecord> =
        if (experimentLogsSelected) SleepMateLog.readExperimentRecords(activity) else SleepMateLog.readRecords(activity)
    var entries by remember { mutableStateOf(SleepMateLog.readRecords(activity)) }
    LaunchedEffect(activity, experimentLogsSelected) {
        activity.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) {
                delay(1_500L)
                val latestEntries = readSelectedLogs()
                if (latestEntries != entries) entries = latestEntries
            }
        }
    }
    var category by rememberSaveable { mutableStateOf("all") }
    var period by rememberSaveable { mutableStateOf("15m") }
    var categoryMenuExpanded by remember { mutableStateOf(false) }
    var periodMenuExpanded by remember { mutableStateOf(false) }
    var showLogSettings by remember { mutableStateOf(false) }
    var loggingEnabled by remember { mutableStateOf(SleepMateLog.isLoggingEnabled(activity)) }
    var keyLogsEnabled by remember { mutableStateOf(SleepMateLog.isKeyLogsEnabled(activity)) }
    var verboseRuntimeDiagnostics by remember {
        mutableStateOf(SleepMateLog.isVerboseRuntimeDiagnosticsEnabled(activity))
    }
    var verboseCameraDiagnostics by remember {
        mutableStateOf(SleepMateLog.isVerboseCameraDiagnosticsEnabled(activity))
    }
    var confirmClear by remember { mutableStateOf(false) }

    val now = System.currentTimeMillis()
    val cutoff = when (period) {
        "5m" -> now - 5L * 60L * 1000L
        "15m" -> now - 15L * 60L * 1000L
        "30m" -> now - 30L * 60L * 1000L
        "1h" -> now - 60L * 60L * 1000L
        else -> Long.MIN_VALUE
    }
    val filteredEntries = DiagnosticLogPresentation.filter(entries, category, cutoff)
    val categoryOptions = listOf("all" to R.string.log_category_all, "runtime" to R.string.log_category_runtime, "eyes" to R.string.log_category_eyes, "errors" to R.string.log_category_errors)
    val periodOptions = listOf("all" to R.string.log_period_all, "5m" to R.string.log_period_5m, "15m" to R.string.log_period_15m, "30m" to R.string.log_period_30m, "1h" to R.string.log_period_1h)
    val selectedCategoryLabel = categoryOptions.firstOrNull { it.first == category }?.second ?: R.string.log_category_all
    val selectedPeriodLabel = periodOptions.firstOrNull { it.first == period }?.second ?: R.string.log_period_15m

    Column(Modifier.fillMaxSize()) {
        PageHeader(stringResource(R.string.logs_screen), onBack, showBrand = true)
        PageContentCard(
            modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 4.dp)
        ) {
            Column(
                Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = {
                            val nextSelection = !experimentLogsSelected
                            experimentLogsSelected = nextSelection
                            entries = readSelectedLogs()
                        },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                    ) {
                        Text(
                            stringResource(if (experimentLogsSelected) R.string.log_source_experiment else R.string.log_source_protection),
                            maxLines = 2,
                            softWrap = true
                        )
                    }
                    OutlinedButton(
                        onClick = { showLogSettings = true },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                    ) {
                        Text(stringResource(R.string.log_settings_button), maxLines = 2, softWrap = true)
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.weight(1f)) {
                        OutlinedButton(
                            onClick = { categoryMenuExpanded = true },
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                        ) {
                            Text(stringResource(selectedCategoryLabel), maxLines = 2, softWrap = true)
                        }
                        DropdownMenu(
                            expanded = categoryMenuExpanded,
                            onDismissRequest = { categoryMenuExpanded = false }
                        ) {
                            categoryOptions.forEach { (option, labelRes) ->
                                DropdownMenuItem(
                                    text = { Text(stringResource(labelRes)) },
                                    onClick = {
                                        category = option
                                        categoryMenuExpanded = false
                                    }
                                )
                            }
                        }
                    }
                    Box(Modifier.weight(1f)) {
                        OutlinedButton(
                            onClick = { periodMenuExpanded = true },
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                        ) {
                            Text(stringResource(selectedPeriodLabel), maxLines = 2, softWrap = true)
                        }
                        DropdownMenu(
                            expanded = periodMenuExpanded,
                            onDismissRequest = { periodMenuExpanded = false }
                        ) {
                            periodOptions.forEach { (option, labelRes) ->
                                DropdownMenuItem(
                                    text = { Text(stringResource(labelRes)) },
                                    onClick = {
                                        period = option
                                        periodMenuExpanded = false
                                    }
                                )
                            }
                        }
                    }
                }
                OutlinedCard(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(Modifier.fillMaxSize().padding(10.dp)) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                stringResource(R.string.log_entries_title),
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                filteredEntries.size.toString(),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        HorizontalDivider(Modifier.padding(vertical = 6.dp))
                        if (filteredEntries.isEmpty()) {
                            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                Text(
                                    stringResource(R.string.log_empty),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        } else {
                            LazyColumn(
                                Modifier.weight(1f).fillMaxWidth(),
                                contentPadding = PaddingValues(vertical = 4.dp)
                            ) {
                                items(filteredEntries.reversed()) { record ->
                                    Text(
                                        DiagnosticLogPresentation.displayText(activity, record),
                                        Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                        style = MaterialTheme.typography.bodySmall,
                                        softWrap = true
                                    )
                                    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                                }
                            }
                        }
                    }
                }
                Column(
                    Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                            clipboard.setPrimaryClip(
                                android.content.ClipData.newPlainText(
                                    activity.getString(R.string.log_copy_title),
                                    filteredEntries.asReversed().joinToString("\n") { DiagnosticLogPresentation.displayText(activity, it) }
                                )
                            )
                            android.widget.Toast.makeText(activity, activity.getString(R.string.log_copy_count, filteredEntries.size), android.widget.Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = filteredEntries.isNotEmpty(),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Text(
                            stringResource(R.string.log_copy_button),
                            maxLines = 2,
                            softWrap = true,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                    }
                    OutlinedButton(
                        onClick = { confirmClear = true },
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Text(
                            stringResource(R.string.log_clear_all),
                            maxLines = 2,
                            softWrap = true,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                    }
                }
            }
        }
    }

    if (showLogSettings) {
        AlertDialog(
            onDismissRequest = { showLogSettings = false },
            title = { Text(stringResource(R.string.log_settings_button)) },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.log_master_switch), modifier = Modifier.weight(1f))
                        Switch(
                            checked = loggingEnabled,
                            onCheckedChange = { enabled ->
                                if (SleepMateLog.setLoggingEnabled(activity, enabled)) {
                                    loggingEnabled = enabled
                                } else {
                                    android.widget.Toast.makeText(activity, activity.getString(R.string.log_save_failed), android.widget.Toast.LENGTH_LONG).show()
                                }
                            }
                        )
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.log_key_switch), modifier = Modifier.weight(1f))
                        Switch(
                            checked = keyLogsEnabled,
                            onCheckedChange = { enabled ->
                                if (SleepMateLog.setKeyLogsEnabled(activity, enabled)) {
                                    keyLogsEnabled = enabled
                                } else {
                                    android.widget.Toast.makeText(activity, activity.getString(R.string.log_key_save_failed), android.widget.Toast.LENGTH_LONG).show()
                                }
                            }
                        )
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.log_verbose), modifier = Modifier.weight(1f))
                        Switch(
                            checked = verboseRuntimeDiagnostics,
                            onCheckedChange = { enabled ->
                                if (SleepMateLog.setVerboseRuntimeDiagnosticsEnabled(activity, enabled)) {
                                    verboseRuntimeDiagnostics = enabled
                                } else {
                                    android.widget.Toast.makeText(activity, activity.getString(R.string.log_verbose_save_failed), android.widget.Toast.LENGTH_LONG).show()
                                }
                            }
                        )
                    }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.log_camera_diagnostics), modifier = Modifier.weight(1f))
                    Switch(
                        checked = verboseCameraDiagnostics,
                        onCheckedChange = { enabled ->
                            if (SleepMateLog.setVerboseCameraDiagnosticsEnabled(activity, enabled)) {
                                verboseCameraDiagnostics = enabled
                            } else {
                                android.widget.Toast.makeText(activity, activity.getString(R.string.log_camera_save_failed), android.widget.Toast.LENGTH_LONG).show()
                            }
                        }
                    )
                }
                }
            },
            confirmButton = {
                TextButton(onClick = { showLogSettings = false }) {
                    Text(stringResource(R.string.close))
                }
            }
        )
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(if (experimentLogsSelected) R.string.log_clear_camera_title else R.string.log_clear_protection_title)) },
            text = { Text(stringResource(R.string.log_clear_explanation)) },
            confirmButton = {
                TextButton(onClick = {
                    if (experimentLogsSelected) SleepMateLog.clearExperiment(activity) else SleepMateLog.clear(activity)
                    entries = emptyList()
                    confirmClear = false
                }) { Text(stringResource(R.string.log_clear_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.cancel)) }
            }
        )
    }
}

@Composable
private fun ThemeScreen(
    selected: ThemeMode,
    onBack: () -> Unit,
    onSelect: (ThemeMode) -> Unit
) {
    Column(Modifier.fillMaxSize()) {
        PageHeader(stringResource(R.string.theme_screen_title), onBack, showBrand = true)
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            PageContentCard {
                Text(
                    stringResource(R.string.theme_description),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                ThemeMode.values().forEach { mode ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onSelect(mode) }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(when (mode) { ThemeMode.SYSTEM -> R.string.theme_mode_system; ThemeMode.LIGHT -> R.string.theme_mode_light; ThemeMode.DARK -> R.string.theme_mode_dark }), style = MaterialTheme.typography.bodyLarge)
                            if (mode == ThemeMode.SYSTEM) {
                                Text(stringResource(R.string.theme_default), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                        RadioButton(selected = selected == mode, onClick = { onSelect(mode) })
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                }
            }
        }
    }
}

private data class AppLanguageOption(val tag: String, val label: String?)

private val appLanguageOptions = listOf(
    AppLanguageOption("", null),
    AppLanguageOption("zh-CN", "简体中文"),
    AppLanguageOption("en", "English"),
    AppLanguageOption("ja", "日本語"),
    AppLanguageOption("ko", "한국어"),
    AppLanguageOption("de", "Deutsch"),
    AppLanguageOption("fr", "Français"),
    AppLanguageOption("es", "Español"),
    AppLanguageOption("pt-BR", "Português (Brasil)")
)

@Composable
private fun LanguageScreen(
    selectedTag: String,
    onBack: () -> Unit,
    onSelect: (String) -> Unit
) {
    Column(Modifier.fillMaxSize()) {
        PageHeader(stringResource(R.string.app_language_title), onBack, showBrand = true)
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            PageContentCard {
                Text(
                    stringResource(R.string.app_language_description),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                appLanguageOptions.forEach { option ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onSelect(option.tag) }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            option.label ?: stringResource(R.string.language_follow_system),
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyLarge
                        )
                        RadioButton(selected = selectedTag.equals(option.tag, ignoreCase = true), onClick = { onSelect(option.tag) })
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun AboutScreen(activity: MainActivity, onBack: () -> Unit) {
    val unknownVersion = stringResource(R.string.unknown)
    val versionName = remember(unknownVersion) {
        try {
            @Suppress("DEPRECATION")
            activity.packageManager.getPackageInfo(activity.packageName, 0).versionName ?: unknownVersion
        } catch (_: Exception) { unknownVersion }
    }
    Column(Modifier.fillMaxSize()) {
        PageHeader(stringResource(R.string.about), onBack, showBrand = true)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            PageContentCard {
                Column(
                    Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Image(
                        painter = painterResource(R.drawable.ic_sleepmate_content),
                        contentDescription = stringResource(R.string.content_description_app_icon),
                        modifier = Modifier.size(68.dp),
                        contentScale = ContentScale.Fit
                    )
                    Text("SleepMate", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                    Text(stringResource(R.string.tagline), style = MaterialTheme.typography.bodyMedium)
                }
                HorizontalDivider()
                AboutLine(stringResource(R.string.about_purpose), stringResource(R.string.about_purpose_text))
                AboutLine(stringResource(R.string.about_version), versionName)
                AboutLine(stringResource(R.string.about_project_status), stringResource(R.string.about_project_status_text))
                AboutLine(stringResource(R.string.about_privacy), stringResource(R.string.about_privacy_camera))
                Spacer(Modifier.height(16.dp))
                Text(
                    stringResource(R.string.about_learn_more),
                    modifier = Modifier.fillMaxWidth().clickable {
                        activity.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse("https://aiccest.github.io/SleepMate/"))
                        )
                    },
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
            }
        }
    }
}

@Composable
private fun AboutLine(title: String, value: String) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}
