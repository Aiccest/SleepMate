package com.sleepmate.app

import android.app.NotificationManager
import android.app.TimePickerDialog
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape
import kotlin.math.roundToInt
import java.util.Locale
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay

@Composable
private fun CompactSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
    allowTrackStart: Boolean = false
) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val latestValue by rememberUpdatedState(value)
    val latestOnValueChange by rememberUpdatedState(onValueChange)
    val latestOnValueChangeFinished by rememberUpdatedState(onValueChangeFinished)
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    val activeColor = MaterialTheme.colorScheme.primary
    val thumbRadius = 9.dp
    val hitRadius = 24.dp

    BoxWithConstraints(modifier = modifier.fillMaxWidth().height(48.dp)) {
        val sliderWidth = maxWidth
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(enabled, valueRange, sliderWidth) {
                    if (!enabled) return@pointerInput
                    val widthPx = with(density) { sliderWidth.toPx() }
                    val thumbRadiusPx = with(density) { thumbRadius.toPx() }
                    val hitRadiusPx = with(density) { hitRadius.toPx() }
                    val trackWidthPx = (widthPx - thumbRadiusPx * 2f).coerceAtLeast(1f)
                    awaitEachGesture {
                        // Observe the initial down before the parent HorizontalPager.
                        // Battery sliders remain thumb-only; the home interval slider
                        // may also start from the track so it is usable without a tiny
                        // thumb hit target.
                        val down = awaitFirstDown(
                            requireUnconsumed = false,
                            pass = PointerEventPass.Initial
                        )
                        val fraction = ((latestValue - valueRange.start) /
                            (valueRange.endInclusive - valueRange.start).coerceAtLeast(0.0001f))
                            .coerceIn(0f, 1f)
                        val thumbCenterX = thumbRadiusPx + trackWidthPx * fraction
                        val centerY = size.height / 2f
                        val startedOnThumb =
                            kotlin.math.abs(down.position.x - thumbCenterX) <= hitRadiusPx &&
                            kotlin.math.abs(down.position.y - centerY) <= hitRadiusPx
                        if (!startedOnThumb && !allowTrackStart) {
                            return@awaitEachGesture
                        }

                        var dragValue = latestValue
                        fun snapToSteps(rawValue: Float): Float {
                            val raw = rawValue.coerceIn(valueRange.start, valueRange.endInclusive)
                            if (steps <= 0) return raw
                            val stepSize = (valueRange.endInclusive - valueRange.start) / (steps + 1)
                            return (valueRange.start +
                                ((raw - valueRange.start) / stepSize).roundToInt() * stepSize)
                                .coerceIn(valueRange.start, valueRange.endInclusive)
                        }
                        fun applyDelta(deltaPx: Float) {
                            val raw = dragValue + deltaPx / trackWidthPx *
                                (valueRange.endInclusive - valueRange.start)
                            dragValue = snapToSteps(raw)
                            latestOnValueChange(dragValue)
                        }
                        fun applyTrackPosition(positionX: Float) {
                            val fractionAtPosition = ((positionX - thumbRadiusPx) / trackWidthPx)
                                .coerceIn(0f, 1f)
                            dragValue = snapToSteps(
                                valueRange.start + fractionAtPosition *
                                    (valueRange.endInclusive - valueRange.start)
                            )
                            latestOnValueChange(dragValue)
                        }

                        // Match Material3 RangeSlider's gesture arbitration:
                        // wait for the full pointer slop, then claim only a clearly
                        // horizontal gesture. This avoids treating a diagonal/vertical
                        // touch as a slider drag while the parent HorizontalPager is
                        // deciding whether to scroll.
                        var overSlopX = 0f
                        var overSlopY = 0f
                        var dragChange: androidx.compose.ui.input.pointer.PointerInputChange?
                        val touchSlop = viewConfiguration.touchSlop
                        do {
                            val event = awaitPointerEvent()
                            dragChange = event.changes.firstOrNull { it.id == down.id }
                            if (dragChange != null && dragChange.pressed) {
                                val delta = dragChange.positionChange()
                                overSlopX += delta.x
                                overSlopY += delta.y
                            }
                        } while (
                            dragChange != null &&
                            dragChange.pressed &&
                            overSlopX * overSlopX + overSlopY * overSlopY < touchSlop * touchSlop
                        )

                        if (
                            dragChange != null &&
                            dragChange.pressed &&
                            kotlin.math.abs(overSlopX) > kotlin.math.abs(overSlopY)
                        ) {
                            // Consume the slop-crossing event so HorizontalPager cannot
                            // also take the same horizontal gesture.
                            dragChange.consume()
                            if (startedOnThumb) applyDelta(overSlopX)
                            else applyTrackPosition(dragChange.position.x)

                            val completed = horizontalDrag(dragChange.id) { change ->
                                if (startedOnThumb) applyDelta(change.positionChange().x)
                                else applyTrackPosition(change.position.x)
                                change.consume()
                            }
                            if (completed) latestOnValueChangeFinished?.invoke()
                        }
                    }
                }
                .semantics {
                    progressBarRangeInfo = ProgressBarRangeInfo(
                        value.coerceIn(valueRange.start, valueRange.endInclusive),
                        valueRange
                    )
                    setProgress { requested ->
                        latestOnValueChange(requested.coerceIn(valueRange.start, valueRange.endInclusive))
                        true
                    }
                }
        ) {
            val fraction = ((value - valueRange.start) /
                (valueRange.endInclusive - valueRange.start).coerceAtLeast(0.0001f))
                .coerceIn(0f, 1f)
            Canvas(Modifier.fillMaxSize()) {
                val radiusPx = with(density) { thumbRadius.toPx() }
                val centerY = size.height / 2f
                val startX = radiusPx
                val endX = (size.width - radiusPx).coerceAtLeast(startX)
                val thumbX = startX + (endX - startX) * fraction
                drawLine(
                    color = trackColor,
                    start = androidx.compose.ui.geometry.Offset(startX, centerY),
                    end = androidx.compose.ui.geometry.Offset(endX, centerY),
                    strokeWidth = with(density) { 4.dp.toPx() },
                    cap = androidx.compose.ui.graphics.StrokeCap.Round
                )
                drawLine(
                    color = activeColor,
                    start = androidx.compose.ui.geometry.Offset(startX, centerY),
                    end = androidx.compose.ui.geometry.Offset(thumbX, centerY),
                    strokeWidth = with(density) { 4.dp.toPx() },
                    cap = androidx.compose.ui.graphics.StrokeCap.Round
                )
            }
            Box(
                Modifier
                    .offset(x = sliderWidth * fraction - thumbRadius)
                    .align(Alignment.CenterStart)
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(
                        if (enabled) activeColor
                        else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                    )
            )
        }
    }
}

@Composable
private fun EdgeSwipeHandle(
    fromLeft: Boolean,
    onNavigate: () -> Unit,
    modifier: Modifier = Modifier
) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val screenWidthDp = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp
    val thresholdPx = with(density) { screenWidthDp.dp.toPx() * 0.30f }
    var directedDragDistance by remember { mutableStateOf(0f) }
    val dragState = androidx.compose.foundation.gestures.rememberDraggableState { delta ->
        directedDragDistance += if (fromLeft) delta else -delta
    }

    Box(
        modifier = modifier
            .width(28.dp)
            .fillMaxHeight()
            .systemGestureExclusion { coordinates ->
                androidx.compose.ui.geometry.Rect(
                    0f,
                    0f,
                    coordinates.size.width.toFloat(),
                    coordinates.size.height.toFloat()
                )
            }
            .draggable(
                state = dragState,
                orientation = Orientation.Horizontal,
                onDragStarted = { directedDragDistance = 0f },
                onDragStopped = {
                    if (directedDragDistance >= thresholdPx) {
                        onNavigate()
                    }
                    directedDragDistance = 0f
                }
            )
    )
}


private enum class Screen {
    HOME, SETTINGS, STRATEGY, ABOUT, LOGS, THEME, RECOGNITION_EXPERIMENT
}

private enum class ThemeMode(val label: String) {
    SYSTEM("跟随系统"),
    LIGHT("浅色"),
    DARK("深色")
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
            android.util.Log.e("SleepMate", "Unable to read theme preference; using system theme", error)
            ThemeMode.SYSTEM
        }
    }

    fun saveMode(context: Context, mode: ThemeMode): Boolean {
        val preferences = try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        } catch (error: Exception) {
            android.util.Log.e("SleepMate", "Unable to open theme preferences", error)
            return false
        }
        val hadStoredValue = try {
            preferences.contains(KEY_THEME_MODE)
        } catch (error: Exception) {
            android.util.Log.e("SleepMate", "Unable to inspect theme preference", error)
            return false
        }
        val previousValue = try {
            preferences.getString(KEY_THEME_MODE, ThemeMode.SYSTEM.name)
        } catch (error: Exception) {
            // Permit an explicit theme choice to replace a wrong-typed/corrupt value.
            android.util.Log.w("SleepMate", "Previous theme preference is invalid; rollback baseline uses system theme", error)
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
                android.util.Log.e("SleepMate", "Unable to commit theme preference")
                false
            }
        } catch (error: Exception) {
            restorePreviousValue()
            android.util.Log.e("SleepMate", "Unable to save theme preference", error)
            false
        }
    }
}

class MainActivity : ComponentActivity() {
    companion object {
        const val EXTRA_OPEN_PAGE = "com.sleepmate.app.extra.OPEN_MAIN_PAGE"
        const val PAGE_SLEEP = "sleep"
        const val PAGE_BATTERY = "battery"
    }

    var adminActive by mutableStateOf(false)
    var overlayPermissionGranted by mutableStateOf(false)
    var notificationsGranted by mutableStateOf(true)
    var cameraGranted by mutableStateOf(false)
    var onSystemHomePressed: (() -> Unit)? = null
    var requestedMainPage by mutableStateOf<String?>(null)

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        onSystemHomePressed?.invoke()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
    }

    private val cameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        cameraGranted = granted
        SleepMateLog.record(this, "camera permission result granted=$granted")
        refreshPermissions()
    }
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        notificationsGranted = granted
        SleepMateLog.record(
            this,
            "notification permission result granted=$granted sdk=${Build.VERSION.SDK_INT} rationale=${shouldShowRequestPermissionRationale(android.Manifest.permission.POST_NOTIFICATIONS)}"
        )
        refreshPermissions()
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedMainPage = intent?.getStringExtra(EXTRA_OPEN_PAGE)
        // Submit recovery before synchronous permission/system-service snapshots.
        // The service owns its own runtime permission checks; UI refresh is not a
        // prerequisite for restoring the user's already-enabled protection.
        restoreProtectionSafely("Activity创建")
        restoreBatteryAlarmSafely("Activity创建")
        refreshPermissions()
        setContent { SleepMateApp(this) }
    }

    private fun restoreProtectionSafely(reason: String) {
        try {
            ProtectionService.restoreIfEnabled(this)
        } catch (error: Exception) {
            // Automatic recovery is best-effort. A platform/OEM rejection must
            // not crash the UI or overwrite the user's persisted desired state.
            SleepMateLog.add(
                this,
                "${reason}时自动恢复保护失败；保留原保护开启状态，等待后续重试：" +
                    "${error.javaClass.simpleName}: ${error.message ?: "no_message"}"
            )
            android.util.Log.w("SleepMate", "$reason automatic protection recovery failed", error)
            ProtectionService.notifyRecoveryRequired(this, ProtectionNotice.RecoveryReason.SYSTEM_REJECTED_START)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        requestedMainPage = intent.getStringExtra(EXTRA_OPEN_PAGE)
    }

    override fun onResume() {
        super.onResume()
        // Reconcile protection first so permission-state refresh work cannot
        // postpone a missing foreground service's restart request.
        restoreProtectionSafely("Activity恢复前台")
        restoreBatteryAlarmSafely("Activity恢复前台")
        // Refresh the permission snapshot after returning from external settings.
        refreshPermissions()
    }

    private fun restoreBatteryAlarmSafely(reason: String) {
        try { BatteryAlarmService.restoreIfEnabled(this) }
        catch (error: Exception) {
            SleepMateLog.add(this, "${reason}时电量监测恢复失败：${error.javaClass.simpleName}: ${error.message}")
            android.util.Log.w("SleepMate", "$reason battery monitor recovery failed", error)
        }
    }

    private fun isProtectionNotificationChannelEnabled(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
        return try {
            val channel = getSystemService(NotificationManager::class.java)
                .getNotificationChannel(ProtectionService.PROTECTION_NOTIFICATION_CHANNEL_ID)
            channel == null || channel.importance != NotificationManager.IMPORTANCE_NONE
        } catch (error: Exception) {
            SleepMateLog.record(
                this,
                "notification channel state query FAILED error=${error.javaClass.simpleName}:${error.message ?: "no_message"}"
            )
            false
        }
    }

    fun requestCamera() = cameraPermission.launch(android.Manifest.permission.CAMERA)

    fun refreshPermissions() {
        cameraGranted = checkSelfPermission(android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val previousNotificationsGranted = notificationsGranted
        val appNotificationsEnabled = try {
            androidx.core.app.NotificationManagerCompat.from(this).areNotificationsEnabled()
        } catch (e: Exception) {
            SleepMateLog.record(this, "notification enabled-state query FAILED error=${e.javaClass.simpleName}:${e.message ?: "no_message"}")
            false
        }
        val postNotificationsPermissionGranted = Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val protectionChannelEnabled = isProtectionNotificationChannelEnabled()
        notificationsGranted = appNotificationsEnabled &&
            postNotificationsPermissionGranted &&
            protectionChannelEnabled
        if (previousNotificationsGranted != notificationsGranted) {
            SleepMateLog.record(this, "notification availability state changed $previousNotificationsGranted -> $notificationsGranted sdk=${Build.VERSION.SDK_INT}")
        }
        SleepMateLog.record(
            this,
            "permission snapshot notification sdk=${Build.VERSION.SDK_INT} postNotificationsPermission=$postNotificationsPermissionGranted appNotificationsEnabled=$appNotificationsEnabled protectionChannelEnabled=$protectionChannelEnabled displayedGranted=$notificationsGranted"
        )
        val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        adminActive = dpm.isAdminActive(ComponentName(this, SleepGuardAdminReceiver::class.java))
        overlayPermissionGranted = Settings.canDrawOverlays(this)
    }

    fun requestNotificationsIfNeeded() {
        val runtimePermissionGranted = Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        SleepMateLog.record(
            this,
            "notification settings entry sdk=${Build.VERSION.SDK_INT} runtimePermissionGranted=$runtimePermissionGranted notificationsAvailable=$notificationsGranted"
        )
        if (Build.VERSION.SDK_INT >= 33 && !runtimePermissionGranted) {
            SleepMateLog.record(this, "notification runtime permission request launch")
            try {
                notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            } catch (e: Exception) {
                SleepMateLog.record(this, "notification permission request launch FAILED error=${e.javaClass.simpleName}:${e.message ?: "no_message"}")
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
            openSystemSettings(notificationSettingsIntent, "无法打开应用通知设置")
        } else {
            SleepMateLog.record(this, "notification settings request skipped reason=notifications_already_available")
        }
    }
    private fun openSystemSettings(intent: Intent, failureMessage: String) {
        try {
            startActivity(intent)
        } catch (error: Exception) {
            android.widget.Toast.makeText(
                this,
                "$failureMessage：${error.javaClass.simpleName}",
                android.widget.Toast.LENGTH_LONG
            ).show()
        }
    }

    fun openOverlayPermission() {
        val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
        openSystemSettings(intent, "无法打开悬浮窗权限设置")
    }

    fun openAdminActivation() {
        val component = ComponentName(this, SleepGuardAdminReceiver::class.java)
        val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
            putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, component)
            putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, "允许 SleepMate 在确认符合睡眠条件后锁定屏幕。")
        }
        openSystemSettings(intent, "无法打开设备管理员激活页面")
    }
}

@Composable
private fun SleepMateApp(activity: MainActivity) {
    var screen by rememberSaveable { mutableStateOf(Screen.HOME.name) }
    val pagerState = rememberPagerState(
        initialPage = if (activity.requestedMainPage == MainActivity.PAGE_BATTERY) 0 else 1,
        pageCount = { 2 }
    )
    val uiScope = rememberCoroutineScope()
    fun enterSleepHome() {
        screen = Screen.HOME.name
    }
    fun navigateBackOneLevel() {
        when (Screen.valueOf(screen)) {
            Screen.HOME -> {
                if (pagerState.currentPage == 0) {
                    screen = Screen.HOME.name
                    uiScope.launch { pagerState.animateScrollToPage(1) }
                }
            }
            Screen.SETTINGS -> enterSleepHome()
            else -> screen = Screen.SETTINGS.name
        }
    }
    LaunchedEffect(
        pagerState.currentPage,
        pagerState.isScrollInProgress,
        pagerState.targetPage,
        screen
    ) {
        val pageName = if (pagerState.currentPage == 0) "电池监测页" else "首页"
        BatteryAlarmService.updatePagerDiagnosticSnapshot(
            page = pagerState.currentPage,
            screen = screen,
            isScrollInProgress = pagerState.isScrollInProgress,
            targetPage = pagerState.targetPage
        )
        SleepMateLog.addExperiment(
            activity,
            "语音慢放诊断：页面状态变化；page=${pagerState.currentPage}($pageName)，" +
                "screen=$screen，isScrollInProgress=${pagerState.isScrollInProgress}，" +
                "targetPage=${pagerState.targetPage}"
        )
    }
    LaunchedEffect(activity.requestedMainPage) {
        when (activity.requestedMainPage) {
            MainActivity.PAGE_BATTERY -> {
                screen = Screen.HOME.name
                pagerState.animateScrollToPage(0)
            }
            MainActivity.PAGE_SLEEP -> {
                screen = Screen.HOME.name
                pagerState.animateScrollToPage(1)
            }
        }
        activity.requestedMainPage = null
    }
    DisposableEffect(activity) {
        activity.onSystemHomePressed = {
            screen = Screen.HOME.name
            uiScope.launch { pagerState.animateScrollToPage(1) }
        }
        onDispose {
            activity.onSystemHomePressed = null
        }
    }
    BackHandler(enabled = Screen.valueOf(screen) != Screen.HOME || pagerState.currentPage != 1) {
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
    val screenOnDurationMs by ProtectionService.screenOnDurationMs.collectAsState()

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
                Screen.HOME -> HorizontalPager(
                    state = pagerState,
                    modifier = Modifier.fillMaxSize(),
                    // Page changes are driven by deliberate edge swipes below;
                    // disable Pager's own drag recognizer to avoid gesture competition.
                    userScrollEnabled = false
                ) { page ->
                    if (page == 0) {
                        BatteryMonitorScreen(
                            activity = activity,
                            onSwipeToHome = {
                                uiScope.launch { pagerState.animateScrollToPage(1) }
                            }
                        )
                    } else {
                        HomeScreen(
                            activity = activity,
                            running = running,
                            screenOnDurationMs = screenOnDurationMs,
                            onSwipeToBattery = {
                                uiScope.launch { pagerState.animateScrollToPage(0) }
                            },
                            onSettings = { screen = Screen.SETTINGS.name },
                            onStart = {
                        activity.refreshPermissions()
                        if (!activity.cameraGranted) activity.requestCamera()
                        else if (!activity.overlayPermissionGranted) activity.openOverlayPermission()
                        else {
                            if (!activity.adminActive) {
                                android.widget.Toast.makeText(
                                    activity,
                                    "设备管理员用于确认入睡后锁屏。未激活时可启动监测，但会尝试返回桌面，效果受系统限制。",
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                            }
                            try {
                                ProtectionService.start(activity)
                            } catch (error: Exception) {
                                SleepMateLog.add(
                                    activity,
                                    "保护启动失败；未确认开启状态已持久化：${error.javaClass.simpleName}: ${error.message}"
                                )
                                android.util.Log.e("SleepMate", "Unable to start protection service", error)
                                // Publish only if the explicit start intent remains
                                // enabled and no service actually reached foreground.
                                ProtectionService.notifyRecoveryRequired(activity, ProtectionNotice.RecoveryReason.SYSTEM_REJECTED_START)
                                android.widget.Toast.makeText(
                                    activity,
                                    "保护启动失败，请检查应用存储状态后重试",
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
                                    "当前服务已停止，但关闭状态未能保存；存储恢复前请留意可能自动恢复",
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                            }
                        } catch (error: Exception) {
                            SleepMateLog.add(
                                activity,
                                "停止保护服务请求失败：${error.javaClass.simpleName}: ${error.message}"
                            )
                            android.util.Log.e("SleepMate", "Unable to stop protection service", error)
                            android.widget.Toast.makeText(
                                activity,
                                "停止保护失败，请稍后重试",
                                android.widget.Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                        )
                    }
                }
                Screen.SETTINGS -> SettingsScreen(
                    onBack = { enterSleepHome() },
                    onStrategy = { screen = Screen.STRATEGY.name },
                    onAbout = { screen = Screen.ABOUT.name },
                    onLogs = { screen = Screen.LOGS.name },
                    onTheme = { screen = Screen.THEME.name },
                    onRecognitionExperiment = { screen = Screen.RECOGNITION_EXPERIMENT.name },
                    onTestLock = {
                        try {
                            activity.refreshPermissions()
                            if (activity.adminActive) {
                                val devicePolicyManager =
                                    activity.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
                                        ?: throw IllegalStateException("设备管理服务不可用")
                                devicePolicyManager.lockNow()
                            } else {
                                activity.openAdminActivation()
                            }
                        } catch (error: Exception) {
                            android.widget.Toast.makeText(
                                activity,
                                "无法执行锁屏测试：${error.javaClass.simpleName}：${error.message ?: "未知错误"}",
                                android.widget.Toast.LENGTH_LONG
                            ).show()
                        }
                    }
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
                Screen.THEME -> ThemeScreen(
                    selected = themeMode,
                    onBack = { screen = Screen.SETTINGS.name },
                    onSelect = {
                        if (ThemePreferences.saveMode(activity, it)) {
                            themeMode = it
                        } else {
                            android.widget.Toast.makeText(
                                activity,
                                "主题设置保存失败，请稍后重试",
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
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (showBrand) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("SLEEPMATE", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            }
        } else {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.weight(1f))
        TextButton(onClick = onBack) { Text("返回 ›") }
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

private fun formatDuration(durationMs: Long): String {
    val totalSeconds = (durationMs / 1_000L).coerceAtLeast(0L)
    val hours = totalSeconds / 3_600L
    val minutes = (totalSeconds % 3_600L) / 60L
    val seconds = totalSeconds % 60L
    return String.format(Locale.ROOT, "%02d:%02d:%02d", hours, minutes, seconds)
}

@Composable
private fun HomeScreen(
    activity: MainActivity,
    running: Boolean,
    screenOnDurationMs: Long,
    onSwipeToBattery: () -> Unit,
    onSettings: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit
) {
    var intervalMinutes by rememberSaveable { mutableStateOf(DetectionIntervalPreferences.getMinutes(activity)) }
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Image(
                painter = painterResource(R.drawable.ic_sleepmate_content),
                contentDescription = "SleepMate 正式图标",
                modifier = Modifier.size(40.dp),
                contentScale = ContentScale.Fit
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("SleepMate", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(
                    "让你安心入睡，让手机及时休息。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            TextButton(onClick = onSettings) { Text("设置") }
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp)
        ) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "睡眠状态监测",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = if (running) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Text(
                            if (running) "运行中" else "已停止",
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = if (running) MaterialTheme.colorScheme.onPrimaryContainer
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Column(
                    Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        if (running) formatDuration(screenOnDurationMs) else "--:--:--",
                        style = if (running) MaterialTheme.typography.displaySmall else MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        if (running) "本次连续亮屏时间" else "启用监测后开始计时",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (running) {
                    OutlinedButton(
                        onClick = onStop,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error
                        ),
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp,
                            MaterialTheme.colorScheme.error
                        )
                    ) {
                        Text("停止监测")
                    }
                } else {
                    Button(
                        onClick = onStart,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("启用监测")
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "检测间隔",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            "${intervalMinutes} 分钟",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    CompactSlider(
                        value = intervalMinutes.toFloat(),
                        onValueChange = { value ->
                            intervalMinutes = (value / 5f).roundToInt() * 5
                        },
                        valueRange = 5f..30f,
                        steps = 4,
                        enabled = !running,
                        allowTrackStart = true,
                        onValueChangeFinished = {
                            if (DetectionIntervalPreferences.saveMinutes(activity, intervalMinutes)) {
                                SleepMateLog.record(activity, "detection interval preference saved minutes=$intervalMinutes")
                            } else {
                                intervalMinutes = DetectionIntervalPreferences.getMinutes(activity)
                                SleepMateLog.add(
                                    activity,
                                    "检测间隔配置保存失败；界面已恢复为当前可读取的配置值"
                                )
                                android.widget.Toast.makeText(
                                    activity,
                                    "检测间隔保存失败，请稍后重试",
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        listOf(5, 10, 15, 20, 25, 30).forEach { minute ->
                            Text(
                                "$minute",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Text(
                        if (running) "监测运行中无法调整检测间隔，停止后可修改。"
                        else "屏幕亮起后开始等待；手机移动后重新计时。持续静止约 8 秒后进行睡眠识别。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        PageContentCard {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "权限与通知",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                TextButton(
                    onClick = { activity.refreshPermissions() },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                ) { Text("刷新") }
            }

            // Keep the notification row first, but show its explanation only
            // while permission is missing to avoid adding permanent card height.
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                    .clickable(
                        enabled = !activity.notificationsGranted,
                        onClick = { activity.requestNotificationsIfNeeded() }
                    )
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        "运行通知",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (!activity.notificationsGranted) {
                        Text(
                            "运行通知仅用于展示状态",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Text(
                    if (activity.notificationsGranted) "已开启" else "去开启",
                    color = if (activity.notificationsGranted) Color(0xFF16845B)
                    else MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }

            PermissionLine(
                "摄像头访问",
                activity.cameraGranted,
                onClick = if (!activity.cameraGranted) ({ activity.requestCamera() }) else null
            )
            PermissionLine(
                "悬浮窗显示",
                activity.overlayPermissionGranted,
                onClick = if (!activity.overlayPermissionGranted) ({ activity.openOverlayPermission() }) else null
            )
            PermissionLine(
                "设备管理（自动锁屏）",
                activity.adminActive,
                onClick = if (!activity.adminActive) ({ activity.openAdminActivation() }) else null
            )

            val pendingPermissionHint = when {
                !activity.cameraGranted -> "摄像头用于本机睡眠识别"
                !activity.overlayPermissionGranted -> "悬浮窗用于不确定时确认状态"
                !activity.adminActive -> "设备管理用于确认睡眠后自动锁屏"
                else -> null
            }
            if (pendingPermissionHint != null) {
                Text(
                    pendingPermissionHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        PageContentCard {
            Text("系统运行提示", style = MaterialTheme.typography.titleMedium)
            Text("小米 / Redmi 等系统建议为 SleepMate 开启自启动、允许后台弹出界面，并将电池策略设为无限制。")
            Text(
                "保护范围覆盖整部手机；切换应用不会重置本次连续亮屏计时。屏幕熄灭后计时清零，再次亮屏重新开始。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        }
        EdgeSwipeHandle(
            fromLeft = true,
            onNavigate = onSwipeToBattery,
            modifier = Modifier.align(Alignment.CenterStart)
        )
    }
}

@Composable
private fun BatteryMonitorScreen(
    activity: MainActivity,
    onSwipeToHome: () -> Unit
) {
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("SLEEPMATE", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                Text("电池监测", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            }
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            BatteryAlarmCard(activity)
        }
        }
        EdgeSwipeHandle(
            fromLeft = false,
            onNavigate = onSwipeToHome,
            modifier = Modifier.align(Alignment.CenterEnd)
        )
    }
}


@Composable
private fun BatteryAlarmCard(activity: MainActivity) {
    val initialConfig = remember { BatteryAlarmPreferences.get(activity) }
    var low by rememberSaveable { mutableStateOf(initialConfig.low) }
    var high by rememberSaveable { mutableStateOf(initialConfig.high) }
    var temperatureThreshold by rememberSaveable { mutableStateOf(BatteryAlarmPreferences.getTemperatureThreshold(activity)) }
    var monitorEnabled by rememberSaveable { mutableStateOf(initialConfig.monitorEnabled) }
    var quietEnabled by rememberSaveable { mutableStateOf(BatteryAlarmPreferences.isQuietHoursEnabled(activity)) }
    var quietStart by rememberSaveable { mutableStateOf(BatteryAlarmPreferences.getQuietStartMinutes(activity)) }
    var quietEnd by rememberSaveable { mutableStateOf(BatteryAlarmPreferences.getQuietEndMinutes(activity)) }

    fun persistQuietHours(enabled: Boolean, start: Int = quietStart, end: Int = quietEnd) {
        if (!BatteryAlarmPreferences.setQuietHours(activity, enabled, start, end)) {
            quietEnabled = BatteryAlarmPreferences.isQuietHoursEnabled(activity)
            quietStart = BatteryAlarmPreferences.getQuietStartMinutes(activity)
            quietEnd = BatteryAlarmPreferences.getQuietEndMinutes(activity)
            android.widget.Toast.makeText(activity, "免打扰设置保存失败，请重试", android.widget.Toast.LENGTH_LONG).show()
            return
        }
        quietEnabled = enabled
        quietStart = start
        quietEnd = end
        if (monitorEnabled) BatteryAlarmService.refreshThresholds(activity)
    }

    fun showQuietTimePicker(isStart: Boolean) {
        val current = if (isStart) quietStart else quietEnd
        TimePickerDialog(activity, { _, hour, minute ->
            val selected = hour * 60 + minute
            if (isStart) persistQuietHours(quietEnabled, selected, quietEnd)
            else persistQuietHours(quietEnabled, quietStart, selected)
        }, current / 60, current % 60, true).show()
    }

    fun formatQuietTime(minutes: Int): String =
        "%02d:%02d".format(Locale.getDefault(), minutes / 60, minutes % 60)

    fun applyMonitorState(enabled: Boolean) {
        if (!BatteryAlarmPreferences.setMonitorEnabled(activity, enabled)) {
            monitorEnabled = BatteryAlarmPreferences.get(activity).monitorEnabled
            android.widget.Toast.makeText(activity, "电量监测开关保存失败，请重试", android.widget.Toast.LENGTH_LONG).show()
            return
        }
        monitorEnabled = enabled
        try {
            if (enabled) BatteryAlarmService.start(activity)
            else BatteryAlarmService.stop(activity)
        } catch (error: Exception) {
            android.widget.Toast.makeText(activity, "电量监测状态更新失败：${error.message}", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    fun persistThresholds() {
        if (!BatteryAlarmPreferences.save(activity, low, high)) {
            val saved = BatteryAlarmPreferences.get(activity)
            low = saved.low
            high = saved.high
            android.widget.Toast.makeText(activity, "电量报警阈值保存失败，请重试", android.widget.Toast.LENGTH_LONG).show()
            return
        }
        // Saving thresholds while monitoring is disabled only persists settings.
        // Do not start a foreground service just to stop a service that is not running.
        if (monitorEnabled) {
            try {
                BatteryAlarmService.refreshThresholds(activity)
            } catch (error: Exception) {
                android.widget.Toast.makeText(activity, "电量监测更新失败：${error.message}", android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }


    fun persistTemperatureThreshold() {
        if (!BatteryAlarmPreferences.setTemperatureThreshold(activity, temperatureThreshold)) {
            temperatureThreshold = BatteryAlarmPreferences.getTemperatureThreshold(activity)
            android.widget.Toast.makeText(activity, "高温警告阈值保存失败，请重试", android.widget.Toast.LENGTH_LONG).show()
            return
        }
        try {
            if (monitorEnabled) BatteryAlarmService.refreshThresholds(activity)
        } catch (error: Exception) {
            android.widget.Toast.makeText(activity, "电池温度警告设置更新失败：${error.message}", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp)
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "电池监测与提醒",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        "电量或电池温度达到设定值时语音提醒",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = monitorEnabled, onCheckedChange = ::applyMonitorState)
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("最低电量提醒", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    Text(
                        if (low == 0) "关闭" else "${low}%",
                        modifier = Modifier.width(52.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = androidx.compose.ui.text.style.TextAlign.End,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                CompactSlider(
                    value = low.toFloat(),
                    onValueChange = { low = it.roundToInt().coerceIn(0, 100) },
                    valueRange = 0f..100f,
                    onValueChangeFinished = ::persistThresholds
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("最高电量提醒", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    Text(
                        if (high == 0) "关闭" else "${high}%",
                        modifier = Modifier.width(52.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = androidx.compose.ui.text.style.TextAlign.End,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                CompactSlider(
                    value = high.toFloat(),
                    onValueChange = { high = it.roundToInt().coerceIn(0, 100) },
                    valueRange = 0f..100f,
                    onValueChangeFinished = ::persistThresholds
                )
            }
            Text(
                "将任一阈值设为 0% 可单独关闭对应提醒。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )


            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("电池高温警告", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    Text(
                        "${temperatureThreshold}°C",
                        modifier = Modifier.width(52.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = androidx.compose.ui.text.style.TextAlign.End,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                CompactSlider(
                    value = temperatureThreshold.toFloat(),
                    onValueChange = { temperatureThreshold = it.roundToInt().coerceIn(30, 50) },
                    valueRange = 30f..50f,
                    steps = 19,
                    allowTrackStart = true,
                    onValueChangeFinished = ::persistTemperatureThreshold
                )
                Text(
                    "电池温度达到设定值时语音警告；降至阈值以下后解除。默认 40°C。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            HorizontalDivider(
                Modifier.padding(vertical = 6.dp),
                color = MaterialTheme.colorScheme.outlineVariant
            )
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("免打扰时段", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(
                        "仅暂停电量语音提醒，电量监测继续运行",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = quietEnabled,
                    onCheckedChange = { persistQuietHours(it) }
                )
            }
            if (quietEnabled) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = { showQuietTimePicker(true) },
                        modifier = Modifier.weight(1f)
                    ) { Text("开始  ${formatQuietTime(quietStart)}") }
                    OutlinedButton(
                        onClick = { showQuietTimePicker(false) },
                        modifier = Modifier.weight(1f)
                    ) { Text("结束  ${formatQuietTime(quietEnd)}") }
                }
                Text(
                    "跨午夜时段也会正常生效；开始和结束时间相同表示全天免打扰。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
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
        .padding(vertical = 4.dp, horizontal = 2.dp)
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
            statusOverride ?: if (granted) "已授权" else "未授权",
            color = if (granted) Color(0xFF16845B) else MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodyMedium
        )
    }
}

@Composable
private fun SettingsScreen(
    onBack: () -> Unit,
    onStrategy: () -> Unit,
    onAbout: () -> Unit,
    onLogs: () -> Unit,
    onTheme: () -> Unit,
    onRecognitionExperiment: () -> Unit,
    onTestLock: () -> Unit
) {
    Column(Modifier.fillMaxSize()) {
        PageHeader("设置", onBack, showBrand = true)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            SettingsEntry("低功耗监测策略", "查看监测流程、权限用途与隐私限制", onStrategy)
            SettingsEntry("外观主题", "跟随系统或手动选择浅色、深色", onTheme)
            SettingsEntry("识别实验", "直接调用正式监测使用的摄像头识别链", onRecognitionExperiment)
            SettingsEntry("运行日志", "查看最近运行记录，方便排查问题", onLogs)
            SettingsEntry("关于 SleepMate", "项目用途、版本状态、隐私说明与项目介绍", onAbout)
            Spacer(Modifier.height(8.dp))
            Text("辅助功能", style = MaterialTheme.typography.titleMedium)
            OutlinedButton(onClick = onTestLock, modifier = Modifier.fillMaxWidth()) { Text("测试锁屏") }
            Text("仅在已激活设备管理员权限时执行锁屏测试。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
private fun StrategyScreen(onBack: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        PageHeader("低功耗监测策略", onBack, showBrand = true)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            PageContentCard {
                Text("权限用途说明", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text("运行通知：用于显示睡眠保护前台服务的运行通知。")
                Text("摄像头权限：用于短时前置摄像头识别。图像仅在本机处理，不会上传摄像头画面或人脸数据。")
                Text("使用情况访问（可选）：仅用于睡眠处理后确认是否已返回桌面；不参与整机监测或保护启动条件。")
                Text("悬浮窗权限：用于摄像头识别结果不可靠时，显示“你还醒着吗？”确认叠层。")
                Text("设备管理员权限：用于确认符合保护条件后锁定屏幕。未启用时无法自动锁屏。")
            }
            PageContentCard {
                Text("工作流程", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text("1. 连续亮屏计时：屏幕点亮开始本次计时，熄灭后清零；切换应用不会重置。达到设定间隔后进入静止检测，锁屏期间暂停实际检测，解锁后按剩余时间继续。")
                Text("2. 静止检测：手机活动后重新等待完整检测间隔；随后连续静止约8秒，启动原有摄像头识别流程，单轮最多5秒。")
                Text("3. 睡眠确认：确认双眼睁开则按间隔复查；获得可靠闭眼证据则进入保护流程；结果不可靠时显示确认叠层，等待响应最多10秒。")
                Text("4. 省电处理：未响应时尝试暂停媒体、返回桌面并锁屏（需要设备管理员权限）；处理结束后停止摄像头和运动传感器。")
            }
            PageContentCard {
                Text("隐私与系统限制", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text("摄像头仅在满足监测条件后短时启用，识别过程在本机完成，不上传摄像头画面或人脸数据。")
                Text("连续亮屏时长不等同于实际使用时长；系统以屏幕状态和运动传感器作为监测依据。")
                Text("系统锁屏状态、传感器可用性及厂商后台管理策略可能影响监测、叠层显示和后台运行。")
            }
        }
    }
}

@Composable
private fun LogsScreen(activity: MainActivity, onBack: () -> Unit) {
    fun isRelevantLog(line: String): Boolean =
        line.contains("【第") || listOf(
            "整机监测调度已启动",
            "整机监测调度已请求停止/暂停",
            "用户关闭总开关；整机监测已停止",
            "语音慢放诊断："
        ).any(line::contains)

    fun readUserLogs(): List<String> =
        (SleepMateLog.read(activity) + SleepMateLog.readExperiment(activity)).filter(::isRelevantLog)
    var entries by remember { mutableStateOf(readUserLogs()) }
    var loggingEnabled by remember { mutableStateOf(SleepMateLog.isLoggingEnabled(activity)) }
    var confirmClear by remember { mutableStateOf(false) }

    LaunchedEffect(activity) {
        activity.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) {
                delay(1_500L)
                val latestEntries = readUserLogs()
                if (latestEntries != entries) entries = latestEntries
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        PageHeader("运行记录", onBack, showBrand = true)
        PageContentCard(
            modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 4.dp)
        ) {
            Column(
                Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("记录开关", fontWeight = FontWeight.SemiBold)
                        Text(
                            "记录摄像头识别结果、睡眠保护过程和语音诊断",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = loggingEnabled,
                        onCheckedChange = { enabled ->
                            if (SleepMateLog.setLoggingEnabled(activity, enabled)) {
                                loggingEnabled = enabled
                            } else {
                                android.widget.Toast.makeText(
                                    activity,
                                    "日志设置保存失败，请重试",
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    )
                }

                OutlinedCard(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(Modifier.fillMaxSize().padding(12.dp)) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "事件记录",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(Modifier.weight(1f))
                            Text(
                                "${entries.size} 条",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        HorizontalDivider(Modifier.padding(vertical = 8.dp))
                        if (entries.isEmpty()) {
                            Box(
                                Modifier.weight(1f).fillMaxWidth(),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    if (loggingEnabled) "暂无记录，等待下一次监测、摄像头检测或语音诊断"
                                    else "开启记录开关后才会保存日志",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        } else {
                            LazyColumn(
                                Modifier.weight(1f).fillMaxWidth(),
                                contentPadding = PaddingValues(vertical = 4.dp)
                            ) {
                                items(entries) { line ->
                                    Text(
                                        line,
                                        Modifier.fillMaxWidth().padding(vertical = 7.dp),
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                                }
                            }
                        }
                    }
                }

                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                            clipboard.setPrimaryClip(
                                android.content.ClipData.newPlainText(
                                    "SleepMate运行记录",
                                    entries.joinToString("\n")
                                )
                            )
                            android.widget.Toast.makeText(
                                activity,
                                "已复制 ${entries.size} 条记录",
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                        },
                        modifier = Modifier.weight(1f),
                        enabled = entries.isNotEmpty()
                    ) { Text("复制记录") }
                    OutlinedButton(onClick = { confirmClear = true }) { Text("清空记录") }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清空运行记录？") },
            text = { Text("这会删除当前保存的运行记录，无法恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    SleepMateLog.clear(activity)
                    SleepMateLog.clearExperiment(activity)
                    entries = emptyList()
                    confirmClear = false
                }) { Text("确认清空") }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("取消") }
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
        PageHeader("外观主题", onBack, showBrand = true)
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            PageContentCard {
                Text(
                    "选择 SleepMate 的显示主题。跟随系统为默认模式，会随手机深色/浅色设置自动切换。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                ThemeMode.values().forEach { mode ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onSelect(mode) }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(mode.label, style = MaterialTheme.typography.bodyLarge)
                            if (mode == ThemeMode.SYSTEM) {
                                Text("默认", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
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

@Composable
private fun AboutScreen(activity: MainActivity, onBack: () -> Unit) {
    val versionName = remember {
        try {
            @Suppress("DEPRECATION")
            activity.packageManager.getPackageInfo(activity.packageName, 0).versionName ?: "未知"
        } catch (_: Exception) { "未知" }
    }
    Column(Modifier.fillMaxSize()) {
        PageHeader("关于 SleepMate", onBack, showBrand = true)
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
                        contentDescription = "SleepMate 正式图标",
                        modifier = Modifier.size(68.dp),
                        contentScale = ContentScale.Fit
                    )
                    Text("SleepMate", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                    Text("让你安心入睡，让手机及时休息。", style = MaterialTheme.typography.bodyMedium)
                }
                HorizontalDivider()
                AboutLine("项目用途", "适合看手机容易犯困的你。看视频、刷短视频、阅读时，不知不觉就容易睡着？SleepMate 帮助监测你的使用状态，在符合条件时自动采取保护措施，减少手机一直亮屏运行的情况。")
                AboutLine("版本", versionName)
                AboutLine("项目状态", "自动化单元测试、Android Lint 与 ARM64 Release 构建状态以当前分支 CI 结果为准；尚未完成全面真机验证。")
                AboutLine("隐私原则", "摄像头仅在满足静止监测条件后短时启用；图像和人脸识别均在本机处理，不上传摄像头画面或人脸数据。")
                Spacer(Modifier.height(16.dp))
                Text(
                    "了解 SleepMate",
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
