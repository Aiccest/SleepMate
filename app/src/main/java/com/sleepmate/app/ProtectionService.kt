package com.sleepmate.app

import android.app.Notification
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.os.Process
import android.media.AudioManager
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.LifecycleService
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.LinkedHashSet

import android.app.ActivityManager
import android.content.pm.PackageManager

class ProtectionService : LifecycleService(), SensorEventListener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var sensorManager: SensorManager
    private var motionDiagnosticWindowStartedAtElapsedMs = 0L
    private var motionDiagnosticSampleCount = 0
    private var motionDiagnosticMotionSampleCount = 0
    private var motionDiagnosticStillSampleCount = 0
    private var motionDiagnosticStateTransitionCount = 0
    private var lastMotionDiagnosticClassification: Boolean? = null
    private var sleepPromptJob: Job? = null
    private var sleepPromptView: android.view.View? = null
    private var screenReceiverRegistered = false
    private var runtimeInitialized = false

    @Volatile private var targetAppForeground: Boolean? = null
    private var lastForegroundPackage: String? = null
    private var lastForegroundEventTimestamp = 0L
    private var lastUsageEventQueryAt = 0L
    private var lastInitialUsageRecoveryAttemptElapsedMs = 0L
    // Shared lifecycle state for startup replay and incremental UsageEvents.
    private var usageActivityState = UsageActivityState()
    // Read-only correlation window for STOPPED diagnostics; never consulted by the reducer or protection decisions.
    private data class StoppedEventDiagnosticWindow(
        val eventTimeMs: Long,
        val deadlineMs: Long
    )
    private val stoppedEventDiagnosticWindows = LinkedHashMap<String, StoppedEventDiagnosticWindow>()
    // Older resumed records can become stale when an OEM/force-stop path omits PAUSED.
    private val latestResumedActivityKey get() = usageActivityState.latestActivityKey
    private val processedUsageEvents = LinkedHashSet<String>()
    private var lastLoggedForegroundSnapshot: String? = null
    private var lastStartAction: String = "尚未收到启动请求"
    private var lastStartId: Int = 0
    private var sensorRegistered = false
    private var motionSensorAccuracyReliable = true
    private var motionReference: AccelerometerReference? = null
    private var motionDiagnosticSampleCountInRound = 0
    private var sensorRegisteredAtElapsedMs = 0L
    @Volatile private var lastSensorEventAtElapsedMs = 0L
    private var lastInvalidMotionSampleLogAtElapsedMs = 0L
    private var lastActivityAt = 0L
    private var stillSince = 0L
    private var serviceCreatedAtElapsed = 0L
    private val triggered = AtomicBoolean(false)
    private val postSleepReentryGate = PostSleepForegroundReentryGate()

    @Volatile private var screenInteractive = true
    @Volatile private var lastProtectionNoticeText: String? = null

    private var detectionJob: Job? = null
    private var protectionJob: Job? = null
    private var awakeCheckOverlayController: AwakeCheckOverlayController? = null
    // Foreground refresh can be requested by both the monitor and service reconciliation.
    // Keep state reconstruction serialized while UsageEvents I/O runs off the main thread.
    private val foregroundRefreshMutex = Mutex()
    // Invalidates results whose UsageEvents read overlapped a screen-off or target change.
    private val foregroundRefreshGeneration = AtomicLong(0L)
    private val usageEventsQueryExecutor = ProcessUsageEventsQueryExecutor.instance
    private val usageEventsSnapshotReader = UsageEventsSnapshotReader(usageEventsQueryExecutor)
    // Owns only the polling coroutine; UsageEvents reconstruction and protection
    // state transitions remain in this Service until they can be extracted intact.
    private val foregroundMonitor = ForegroundMonitor(
        scope = scope,
        isScreenInteractive = { screenInteractive },
        currentRefreshGeneration = { foregroundRefreshGeneration.get() },
        refresh = {
            refreshForegroundState()
            Unit
        },
        onUnexpectedFailure = { error ->
            SleepMateLog.addStructured(
                this,
                eventId = DiagnosticEventIds.FOREGROUND_MONITOR_FAILED,
                category = DiagnosticEventCategories.FOREGROUND_MONITOR,
                message = "前台监测循环异常；前台状态转为未知并暂停检测，稍后重试：${error.javaClass.simpleName}: ${error.message}",
                arguments = mapOf(
                    "exception_class" to error.javaClass.simpleName,
                    "exception_message" to (error.message ?: "")
                )
            )
            Log.e(TAG, "前台应用监测循环执行失败", error)
            // An unexpected query/reducer failure means the cached foreground
            // package is no longer authoritative. Never keep sensor work
            // running on the basis of that stale snapshot.
            markForegroundStateUnknown(
                reason = "前台监测循环异常：${error.javaClass.simpleName}",
                notificationReason = ProtectionNotice.ForegroundUnknownReason.RETRYING
            )
        },
        targetAppForeground = { targetAppForeground },
        onHeartbeat = {
            SleepMateLog.addStructured(
                this,
                eventId = DiagnosticEventIds.FOREGROUND_MONITOR_HEARTBEAT,
                category = DiagnosticEventCategories.FOREGROUND_MONITOR,
                message = "前台监测循环心跳（仅表示协程仍在运行）；instance=${System.identityHashCode(this)}；pid=${Process.myPid()}；心跳回调已触发；屏幕亮起=$screenInteractive；前台状态已确认=${targetAppForeground != null}；目标应用前台=$targetAppForeground；最近识别=$lastForegroundPackage",
                arguments = mapOf(
                    "instance_id" to System.identityHashCode(this),
                    "process_id" to Process.myPid(),
                    "screen_interactive" to screenInteractive,
                    "foreground_state_confirmed" to (targetAppForeground != null),
                    "target_app_visible" to (targetAppForeground?.toString() ?: "unknown"),
                    "last_foreground_package" to (lastForegroundPackage ?: "")
                )
            )
        },
        onStarted = {
            SleepMateLog.addStructured(
                this,
                eventId = DiagnosticEventIds.FOREGROUND_MONITOR_STARTED,
                category = DiagnosticEventCategories.FOREGROUND_MONITOR,
                message = "前台应用监测循环已启动；心跳日志间隔=${MONITOR_HEARTBEAT_LOG_INTERVAL_MS / 60_000L}分钟；屏幕亮起=$screenInteractive",
                arguments = mapOf(
                    "heartbeat_interval_ms" to MONITOR_HEARTBEAT_LOG_INTERVAL_MS,
                    "screen_interactive" to screenInteractive
                )
            )
        },
        onNotStarted = {
            SleepMateLog.addStructured(
                this,
                eventId = DiagnosticEventIds.FOREGROUND_MONITOR_NOT_STARTED_SCREEN_OFF,
                category = DiagnosticEventCategories.FOREGROUND_MONITOR,
                message = "未启动前台监测循环：屏幕处于关闭状态",
                arguments = mapOf("screen_interactive" to screenInteractive)
            )
        },
        heartbeatIntervalMs = MONITOR_HEARTBEAT_LOG_INTERVAL_MS,
        activePollIntervalMs = ACTIVE_FOREGROUND_POLL_MS,
        idlePollIntervalMs = IDLE_FOREGROUND_POLL_MS
    )
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    SleepMateLog.addStructured(
                        this@ProtectionService,
                        eventId = DiagnosticEventIds.SCREEN_TURNED_OFF,
                        category = DiagnosticEventCategories.SCREEN_STATE,
                        message = "屏幕关闭广播；暂停前台应用监测",
                        arguments = mapOf("screen_interactive" to false)
                    )
                    foregroundRefreshGeneration.incrementAndGet()
                    screenInteractive = false
                    // Foreground state is no longer trustworthy while the screen is
                    // off: UsageEvents are not polled during this period. Invalidate
                    // the cached boolean so a failed screen-on query cannot restart
                    // detection using a package that was foreground before screen-off.
                    targetAppForeground = null
                    // Events are not polled while the screen is off. Force a fresh
                    // bounded history reconstruction when monitoring resumes.
                    lastUsageEventQueryAt = 0L
                    lastInitialUsageRecoveryAttemptElapsedMs = 0L
                    lastForegroundEventTimestamp = 0L
                    usageActivityState = UsageActivityState()
                    processedUsageEvents.clear()
                    stopForegroundMonitor()
                    // A confirmed-sleep execution is already committed. Screen-off
                    // pauses monitoring, but must not cancel its HOME/lock sequence.
                    detectionJob?.cancel()
                    detectionJob = null
                    dismissSleepPrompt()
                    stillSince = 0L
                    unregisterMotionSensor("屏幕关闭", "暂停全部检测")
                    SleepMateLog.addStructured(
                        this@ProtectionService,
                        eventId = DiagnosticEventIds.SCREEN_OFF_DETECTION_PAUSED,
                        category = DiagnosticEventCategories.SCREEN_STATE,
                        message = "屏幕已关闭；睡眠检测已暂停",
                        arguments = mapOf("screen_interactive" to false)
                    )
                }
                Intent.ACTION_SCREEN_ON -> {
                    screenInteractive = true
                    SleepMateLog.addStructured(
                        this@ProtectionService,
                        eventId = DiagnosticEventIds.SCREEN_TURNED_ON,
                        category = DiagnosticEventCategories.SCREEN_STATE,
                        message = "屏幕亮起广播；检查并恢复前台应用监测",
                        arguments = mapOf("screen_interactive" to true)
                    )
                    // Keep permission reconciliation alive even when Usage
                    // Access is currently revoked; refreshForegroundState will
                    // remain unknown until a successful query becomes possible.
                    // A newly started monitor performs its first refresh asynchronously;
                    // avoid issuing a second query or rescheduling the same detection.
                    if (running.value) {
                        // The monitor's first refresh is asynchronous. Do not publish
                        // the cached targetAppForeground value here: screen-off has
                        // deliberately invalidated it to unknown, so doing so can overwrite
                        // the recovery result with a stale "left selected app" notice.
                        updateNotification(ProtectionNotice.ForegroundStateRecovering)
                        startForegroundMonitor()
                    }
                }
                Intent.ACTION_USER_PRESENT -> {
                    runKeyguardUnlockRecovery(
                        eligible = shouldRunKeyguardUnlockRecovery(
                            protectionRunning = running.value,
                            protectionDesired = isProtectionDesired(this@ProtectionService),
                            screenInteractive = screenInteractive,
                            protectionExecutionActive = protectionJob?.isActive == true,
                            sleepAlreadyTriggered = triggered.get()
                        ),
                        invalidateForeground = {
                            foregroundRefreshGeneration.incrementAndGet()
                        },
                        markForegroundUnknown = {
                            markForegroundStateUnknown(
                                reason = "用户解锁后重新确认所选应用状态",
                                preserveUsageEventState = true
                            )
                        },
                        reconcileForeground = {
                            reconcileForegroundMonitor(
                                reason = "用户解锁后重新确认所选应用",
                                restartIfActive = true
                            )
                        }
                    )
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        serviceCreatedAtElapsed = SystemClock.elapsedRealtime()
        SleepMateLog.addStructuredCritical(
            this,
            eventId = DiagnosticEventIds.SERVICE_INSTANCE_CREATED,
            category = DiagnosticEventCategories.LIFECYCLE,
            message = "保护服务 onCreate；instance=${System.identityHashCode(this)}；pid=${Process.myPid()}；elapsedRealtime=$serviceCreatedAtElapsed；thread=${Thread.currentThread().name}；说明=单独记录创建时刻，用于区分绑定创建与启动命令交付延迟",
            arguments = mapOf(
                "instance_id" to System.identityHashCode(this),
                "pid" to Process.myPid(),
                "elapsed_realtime_ms" to serviceCreatedAtElapsed,
                "thread_name" to Thread.currentThread().name
            )
        )
        android.os.Handler(mainLooper).postDelayed({
            lifecycleRequests.withLock {
                if (
                    activeInstance === this &&
                    lastStartId == 0 &&
                    !lifecycleRequests.isPending() &&
                    !lifecycleRequests.isStopPending() &&
                    isProtectionDesired(this) &&
                    !running.value
                ) {
                    SleepMateLog.addCritical(
                        this,
                        "服务实例创建250毫秒后仍未收到启动命令；期望保持开启=true；补发RECOVER请求"
                    )
                    try {
                        requestServiceStart(this, ACTION_RECOVER)
                    } catch (error: Exception) {
                        SleepMateLog.addCritical(
                            this,
                            "实例创建后的RECOVER补发失败：${error.javaClass.simpleName}: ${error.message}"
                        )
                        Log.e(TAG, "延迟服务恢复请求失败", error)
                    }
                }
            }
        }, 250L)
    }

    /**
     * Initialize service runtime dependencies once after foreground promotion.
     */
    private fun initializeRuntimeIfNeeded() {
        if (runtimeInitialized) return
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(screenReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(screenReceiver, filter)
        }
        screenReceiverRegistered = true
        screenInteractive = (getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
        runtimeInitialized = true
    }

    private fun recordServiceCreationDiagnostics() {
        val instanceId = System.identityHashCode(this)
        try {
            val lifecyclePrefs = getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            val previousInstanceId = lifecyclePrefs.getInt("last_service_instance", 0)
            val previousPid = lifecyclePrefs.getInt("last_service_pid", -1)
            val previousCreatedAt = lifecyclePrefs.getLong("last_service_created_at", 0L)
            if (previousInstanceId != 0) {
                SleepMateLog.addStructured(
                    this,
                    eventId = DiagnosticEventIds.SERVICE_INSTANCE_PREVIOUS_RECORD_FOUND,
                    category = DiagnosticEventCategories.LIFECYCLE,
                    message = "",
                    arguments = mapOf(
                        "previous_instance" to previousInstanceId,
                        "previous_pid" to previousPid,
                        "previous_created_elapsed" to previousCreatedAt,
                        "instance_id" to instanceId,
                        "pid" to Process.myPid(),
                        "pid_changed" to (previousPid != Process.myPid())
                    )
                )
            }
            lifecyclePrefs.edit()
                .putInt("last_service_instance", instanceId)
                .putInt("last_service_pid", Process.myPid())
                .putLong("last_service_created_at", serviceCreatedAtElapsed)
                .apply()
        } catch (error: Exception) {
            Log.e(TAG, "Unable to read or persist service-instance diagnostics; continuing service initialization", error)
        }
        SleepMateLog.addStructured(
            this,
            eventId = DiagnosticEventIds.SERVICE_INSTANCE_CREATED,
            category = DiagnosticEventCategories.LIFECYCLE,
            message = "",
            arguments = mapOf(
                "instance_id" to instanceId,
                "pid" to Process.myPid(),
                "elapsed_realtime_ms" to serviceCreatedAtElapsed,
                "protection_desired" to isProtectionDesired(this)
            )
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val startCommandEnteredAtElapsedMs = SystemClock.elapsedRealtime()
        var foregroundPromotionElapsedMs = -1L
        lastStartAction = intent?.action ?: "系统重建（intent=null）"
        lastStartId = startId
        val creationToStartElapsedMs = SystemClock.elapsedRealtime() - serviceCreatedAtElapsed
        SleepMateLog.addStructuredCritical(
            this,
            eventId = DiagnosticEventIds.SERVICE_START_COMMAND_RECEIVED,
            category = DiagnosticEventCategories.LIFECYCLE,
            message = "保护服务 onStartCommand 入口；instance=${System.identityHashCode(this)}；pid=${Process.myPid()}；startId=$startId；action=$lastStartAction；flags=$flags；实例创建至命令入口耗时=$creationToStartElapsedMs毫秒；thread=${Thread.currentThread().name}",
            arguments = mapOf(
                "instance_id" to System.identityHashCode(this),
                "pid" to Process.myPid(),
                "start_id" to startId,
                "action" to (intent?.action ?: "system_recreation"),
                "flags" to flags,
                "creation_to_start_ms" to creationToStartElapsedMs,
                "thread_name" to Thread.currentThread().name
            )
        )
        val isServiceRecreation = intent == null || intent.action == ACTION_RECOVER
        if (isServiceRecreation || intent?.action == ACTION_START) {
            if (intent?.action == ACTION_START) postSleepReentryGate.clear()
            // A new formal start must rebuild foreground state instead of reusing
            // an Activity cursor left by an earlier protection session.
            targetAppForeground = null
            lastUsageEventQueryAt = 0L
            lastInitialUsageRecoveryAttemptElapsedMs = 0L
            lastForegroundEventTimestamp = 0L
            usageActivityState = UsageActivityState()
            processedUsageEvents.clear()
            lastForegroundPackage = null
            lastLoggedForegroundSnapshot = null
        }
        val deliveredStartRequestId = intent
            ?.getLongExtra(EXTRA_START_REQUEST_ID, -1L)
            ?.takeIf { it >= 0L }
        // Keep the request marked pending until the foreground transition has
        // succeeded or the saved protection state has rejected it.
        // Serialize that decision with explicit start/stop calls so a stop
        // cannot slip between the desired-state check and foreground startup.
        val foregroundStarted = try {
            // Channel creation is required before posting, but does not need to
            // hold the lifecycle request lock that serializes explicit stop/start.
            createNotificationChannel()
            lifecycleRequests.acceptStartDelivery(
                deliveredStartRequestId,
                {
                    val protectionDesired = isProtectionDesired(this)
                    protectionDesired
                }
            ) {
                // Re-delivered reconcile/selection-change requests must not replace
                // an active detection or sleep-confirmation status with the startup text.
                val initialNotice = if (running.value) {
                    lastProtectionNoticeText ?: ProtectionNoticeText.render(this, ProtectionNotice.WaitingForMonitoringConditions)
                } else {
                    ProtectionNoticeText.render(this, ProtectionNotice.WaitingForMonitoringConditions)
                }
                startForeground(
                    NOTIFICATION_ID,
                    ProtectionNotificationPublisher.build(this, initialNotice, PROTECTION_NOTIFICATION_CHANNEL_ID)
                )
                lastProtectionNoticeText = initialNotice
                foregroundPromotionElapsedMs =
                    SystemClock.elapsedRealtime() - startCommandEnteredAtElapsedMs
                // Publish running only after Android has accepted the foreground-service
                // transition. If startForeground throws, callers must not see a live service.
                running.value = true
            }
        } catch (error: Exception) {
            recordServiceCreationDiagnostics()
            SleepMateLog.addStructuredCritical(
                this,
                eventId = DiagnosticEventIds.SERVICE_FOREGROUND_PROMOTION_FAILED,
                category = DiagnosticEventCategories.LIFECYCLE,
                message = "",
                arguments = mapOf(
                    "exception_class" to error.javaClass.simpleName,
                    "exception_message" to error.message
                )
            )
            lifecycleRequests.withLock {
                // A repeated foreground transition can fail on an already-running
                // instance (for example after a permission/policy change). Mark it
                // unavailable before publishing recovery; otherwise the shared
                // notification guard mistakes this failed instance for a live one.
                val wasRunning = running.value
                running.value = false

                if (wasRunning) {
                    try {
                        stopForeground(true)
                    } catch (cleanupError: Exception) {
                        Log.w(TAG, "Unable to remove the failed foreground notification", cleanupError)
                    }
                }
                notifyRecoveryRequired(this@ProtectionService, ProtectionNotice.RecoveryReason.SYSTEM_REJECTED_START)
                stopSelf(startId)
            }
            return START_NOT_STICKY
        }
        if (!foregroundStarted) {
            recordServiceCreationDiagnostics()
            SleepMateLog.addStructured(
                this,
                eventId = DiagnosticEventIds.SERVICE_START_REJECTED_PROTECTION_DISABLED,
                category = DiagnosticEventCategories.LIFECYCLE,
                message = "",
                arguments = mapOf("action" to (intent?.action ?: "system_recreation"))
            )
            stopSelf(startId)
            return START_NOT_STICKY
        }
        initializeRuntimeIfNeeded()
        // A recovery or target-selection change needs a fresh query now, not
        // after the current monitor's polling delay. Reconcile by restarting
        // the single monitor loop; it owns the immediate query and retry path.
        val requiresImmediateForegroundRefresh = intent == null ||
            intent.action == ACTION_START ||
            intent.action == ACTION_RECOVER ||
            intent.action == ACTION_SELECTION_CHANGED
        if (requiresImmediateForegroundRefresh) {
            foregroundRefreshGeneration.incrementAndGet()
            reconcileForegroundMonitor("服务恢复/应用列表变更")
        } else {
            startForegroundMonitor()
        }
        scope.launch(Dispatchers.IO) {
            recordServiceCreationDiagnostics()
            SleepMateLog.add(
                this@ProtectionService,
                "onStartCommand已完成前台提升；instance=${System.identityHashCode(this@ProtectionService)}；pid=${Process.myPid()}；startId=$startId；action=$lastStartAction；服务重建=$isServiceRecreation；onStartCommand到startForeground耗时=${foregroundPromotionElapsedMs}毫秒；服务实例创建后耗时=${SystemClock.elapsedRealtime() - serviceCreatedAtElapsed}毫秒；监测循环活动=${foregroundMonitor.isActive}"
            )
        }
        return START_STICKY
    }

    private fun hasUsageAccess(): Boolean {
        val ops = getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        return try { ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName) == AppOpsManager.MODE_ALLOWED }
        catch (_: Exception) { false }
    }

    // Foreground polling is periodic, so it cannot be the only lock-screen gate.
    // Fail closed if the keyguard service cannot be queried.
    private fun isKeyguardLockedSafely(): Boolean = try {
        (getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)?.isKeyguardLocked ?: true
    } catch (_: Exception) {
        true
    }

    private fun startForegroundMonitor() {
        foregroundMonitor.start()
    }

    /**
     * Reconcile the foreground monitor independently from the Service's foreground
     * status. A promoted Service can outlive a cancelled monitor coroutine.
     */
    private fun reconcileForegroundMonitor(reason: String, restartIfActive: Boolean = true) {
        if (!running.value || !isProtectionDesired(this) || !screenInteractive) return
        if (foregroundMonitor.isActive) {
            // A routine Activity resume only needs to ensure the monitor exists.
            // Explicit service recovery/selection changes may still request an
            // immediate fresh poll by cancelling the active loop.
            if (!restartIfActive) return
            foregroundMonitor.stop()
            SleepMateLog.add(
                this,
                "生命周期恢复请求触发前台监测重新刷新；原因=$reason；instance=${System.identityHashCode(this)}"
            )
        } else {
            SleepMateLog.addCritical(
                this,
                "服务仍在前台但监测循环未运行；重新启动监测；原因=$reason；instance=${System.identityHashCode(this)}"
            )
        }
        startForegroundMonitor()
    }

    private fun stopForegroundMonitor() {
        if (foregroundMonitor.hasJob) {
            SleepMateLog.addStructured(
                this,
                eventId = DiagnosticEventIds.FOREGROUND_MONITOR_STOP_REQUESTED,
                category = DiagnosticEventCategories.FOREGROUND_MONITOR,
                message = ""
            )
        }
        foregroundMonitor.stop()
    }

    private suspend fun refreshForegroundState(queryTimeoutMs: Long = USAGE_EVENTS_QUERY_TIMEOUT_MS): Boolean {
        if (screenInteractive && isKeyguardLockedSafely()) {
            stopDetectionWhileKeyguardLocked()
            return false
        }
        val refreshGeneration = foregroundRefreshGeneration.get()
        val refreshDeadlineElapsedMs = SystemClock.elapsedRealtime() + queryTimeoutMs
        var acquiredRefreshMutex = false
        val refreshed = withTimeoutOrNull(queryTimeoutMs) {
            foregroundRefreshMutex.withLock {
                acquiredRefreshMutex = true
                refreshForegroundStateLocked(refreshDeadlineElapsedMs)
            }
        }
        if (screenInteractive && isKeyguardLockedSafely()) {
            stopDetectionWhileKeyguardLocked()
            return false
        }
        if (refreshed != null) return refreshed
        // A caller that only timed out waiting for the mutex does not own the
        // active query and must not invalidate its result or publish unknown.
        if (!acquiredRefreshMutex || refreshGeneration != foregroundRefreshGeneration.get()) {
            return false
        }
        foregroundRefreshGeneration.incrementAndGet()
        markForegroundStateUnknown("前台状态查询执行超时")
        return false
    }

    private suspend fun refreshForegroundStateLocked(refreshDeadlineElapsedMs: Long): Boolean {
        if (!screenInteractive) return false
        if (isKeyguardLockedSafely()) {
            stopDetectionWhileKeyguardLocked()
            return false
        }
        val refreshGeneration = foregroundRefreshGeneration.get()
        val selected = try {
            MediaAppPreferences.getSelectedPackages(this)
        } catch (error: Exception) {
            SleepMateLog.add(
                this,
                "所选应用配置读取失败：${error.javaClass.simpleName}: ${error.message}；前台状态转为未知，暂停检测并稍后重试"
            )
            Log.e(TAG, "读取所选监测应用配置失败", error)
            markForegroundStateUnknown("所选应用配置读取异常")
            return false
        }
        // With no selected targets there is nothing to monitor. Avoid checking
        // Usage Access/keyguard state or replaying UsageEvents until a target exists.
        if (selected.isEmpty()) {
            postSleepReentryGate.clear()
            lastUsageEventQueryAt = 0L
            lastInitialUsageRecoveryAttemptElapsedMs = 0L
            lastForegroundEventTimestamp = 0L
            usageActivityState = UsageActivityState()
            processedUsageEvents.clear()
            lastForegroundPackage = null
            lastLoggedForegroundSnapshot = null
            setTargetAppForeground(false)
            return true
        }
        if (isKeyguardLockedSafely()) {
            markForegroundStateUnknown(
                reason = "设备仍处于锁屏状态",
                resetRecoveryThrottle = true,
                notificationReason = ProtectionNotice.ForegroundUnknownReason.WAITING_FOR_UNLOCK
            )
            return false
        }
        if (!hasUsageAccess()) {
            markForegroundStateUnknown(
                "使用情况访问权限不可用",
                resetRecoveryThrottle = true,
                notificationReason = ProtectionNotice.ForegroundUnknownReason.CHECK_USAGE_ACCESS
            )
            return false
        }
        // UsageEvents timestamps use wall-clock time, but retry throttling must
        // use the monotonic elapsed-realtime clock so clock corrections cannot
        // postpone foreground-state recovery or trigger a rapid retry loop.
        val now = System.currentTimeMillis()
        val nowElapsedMs = SystemClock.elapsedRealtime()

        // UsageEvents uses wall-clock timestamps. If the clock moved back far
        // enough that the prior overlap query would start after its end, the
        // empty/invalid query must not leave a stale foreground Activity active.
        if (hasUsageEventQueryClockRollback(
                lastUsageEventQueryAt,
                now,
                USAGE_EVENT_OVERLAP_MS
            )
        ) {
            SleepMateLog.add(
                this,
                "检测到系统时间回拨导致UsageEvents查询窗口失效；前台状态转为未知并重新恢复历史"
            )
            markForegroundStateUnknown("系统时间回拨导致UsageEvents时间线中断")
            return false
        }

        suspend fun readEvents(startTime: Long): List<UsageEventSnapshot>? {
            // The process-wide worker may outlive this Service if Binder ignores interruption.
            val logContext = applicationContext
            val queryManager = logContext.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val (outcome, queryTimeoutMs) = withContext(Dispatchers.IO) {
                // The outer deadline covers mutex waiting, all history windows and
                // state replay. Give the blocking query only the remaining budget,
                // leaving time to handle its timeout before the outer deadline fires.
                val remainingQueryTimeoutMs = (
                    refreshDeadlineElapsedMs - SystemClock.elapsedRealtime() -
                        USAGE_EVENTS_QUERY_RETURN_MARGIN_MS
                    ).coerceAtLeast(1L)
                val queryOutcome = usageEventsSnapshotReader.read(
                    queryManager = queryManager,
                    startTime = startTime,
                    endTime = now,
                    timeoutMs = remainingQueryTimeoutMs,
                    sampleLimit = USAGE_EVENT_LOG_SAMPLE_LIMIT
                ) { summary ->
                    SleepMateLog.add(logContext, summary)
                }
                queryOutcome to remainingQueryTimeoutMs
            }
            when (outcome) {
                is UsageEventsQueryExecutor.Outcome.Success -> {
                    val snapshots = outcome.value
                    if (snapshots == null) {
                        if (!screenInteractive || refreshGeneration != foregroundRefreshGeneration.get()) return null
                        SleepMateLog.addStructured(
                            this,
                            eventId = DiagnosticEventIds.USAGE_EVENTS_QUERY_RETURNED_NULL,
                            category = DiagnosticEventCategories.FOREGROUND_QUERY,
                            message = "UsageStats前台事件查询返回null；本轮状态转为未知并稍后重试"
                        )
                        markForegroundStateUnknown("UsageEvents查询返回null")
                    }
                    return snapshots
                }
                UsageEventsQueryExecutor.Outcome.TimedOut -> {
                    if (screenInteractive && refreshGeneration == foregroundRefreshGeneration.get()) {
                        SleepMateLog.addStructured(
                            this,
                            eventId = DiagnosticEventIds.USAGE_EVENTS_QUERY_TIMED_OUT,
                            category = DiagnosticEventCategories.FOREGROUND_QUERY,
                            message = "UsageEvents查询超过" + queryTimeoutMs + "毫秒；前台状态转为未知，暂停检测；等待当前系统查询实际结束后再重试",
                            arguments = mapOf("query_timeout_ms" to queryTimeoutMs)
                        )
                        markForegroundStateUnknown(
                            "UsageEvents查询超时",
                            notificationReason = foregroundQueryFailureNotice(outcome)?.reason
                                ?: ProtectionNotice.ForegroundUnknownReason.CHECK_USAGE_ACCESS
                        )
                    }
                    return null
                }
                UsageEventsQueryExecutor.Outcome.Busy -> {
                    if (screenInteractive && refreshGeneration == foregroundRefreshGeneration.get()) {
                        val recovered = usageEventsQueryExecutor.recoverIfStuck(
                            USAGE_EVENTS_STUCK_RECOVERY_MS
                        )
                        if (recovered) {
                            SleepMateLog.addStructuredCritical(
                                this,
                                eventId = DiagnosticEventIds.USAGE_EVENTS_QUERY_WORKER_RECOVERED,
                                category = DiagnosticEventCategories.FOREGROUND_QUERY,
                                message = "UsageEvents查询持续占用超过${USAGE_EVENTS_STUCK_RECOVERY_MS}毫秒；已隔离旧查询并启用替代查询线程",
                                arguments = mapOf("stuck_recovery_threshold_ms" to USAGE_EVENTS_STUCK_RECOVERY_MS)
                            )
                        } else {
                            SleepMateLog.addStructured(
                                this,
                                eventId = DiagnosticEventIds.USAGE_EVENTS_QUERY_STILL_RUNNING,
                                category = DiagnosticEventCategories.FOREGROUND_QUERY,
                                message = "上一条UsageEvents查询仍未实际结束；本轮不启动并行查询，前台状态保持未知"
                            )
                        }
                        markForegroundStateUnknown(
                            "UsageEvents查询仍在执行",
                            notificationReason = foregroundQueryFailureNotice(outcome)?.reason
                                ?: ProtectionNotice.ForegroundUnknownReason.CHECK_USAGE_ACCESS
                        )
                    }
                    return null
                }
                is UsageEventsQueryExecutor.Outcome.Failed -> {
                    if (!screenInteractive || refreshGeneration != foregroundRefreshGeneration.get()) return null
                    val error = outcome.error
                    SleepMateLog.addStructured(
                        this,
                        eventId = DiagnosticEventIds.USAGE_EVENTS_QUERY_FAILED,
                        category = DiagnosticEventCategories.FOREGROUND_QUERY,
                        message = "UsageStats前台事件查询/读取失败：" + error.javaClass.simpleName + ": " + error.message + "；状态转为未知，暂停检测并稍后重试",
                        arguments = mapOf(
                            "exception_class" to error.javaClass.simpleName,
                            "exception_message" to (error.message ?: "")
                        )
                    )
                    Log.e(TAG, "前台应用事件查询/读取失败", error)
                    markForegroundStateUnknown(
                        "UsageEvents查询或读取异常",
                        notificationReason = foregroundQueryFailureNotice(outcome)?.reason
                            ?: ProtectionNotice.ForegroundUnknownReason.CHECK_USAGE_ACCESS
                    )
                    return null
                }
                UsageEventsQueryExecutor.Outcome.Closed -> {
                    if (screenInteractive && refreshGeneration == foregroundRefreshGeneration.get()) {
                        markForegroundStateUnknown(
                            "UsageEvents查询执行器已关闭",
                            notificationReason = foregroundQueryFailureNotice(outcome)?.reason
                                ?: ProtectionNotice.ForegroundUnknownReason.CHECK_USAGE_ACCESS
                        )
                    }
                    return null
                }
            }
        }

        data class RecoveredHistory(
            val state: UsageActivityState,
            val recentEvents: List<UsageEventSnapshot>,
            val latestResumedTimestamp: Long,
            val outOfOrderAdjacentPairs: Int
        )

        val isInitialRecovery = lastUsageEventQueryAt == 0L
        val snapshots: List<UsageEventSnapshot>
        if (isInitialRecovery) {
            // Reconstruct current visibility from at most one hour of lifecycle history.
            if (lastInitialUsageRecoveryAttemptElapsedMs > 0L &&
                nowElapsedMs - lastInitialUsageRecoveryAttemptElapsedMs < INITIAL_USAGE_RECOVERY_RETRY_MS
            ) {
                markForegroundStateUnknown(
                    reason = "前台历史恢复仍处于重试间隔内",
                    notificationReason = ProtectionNotice.ForegroundUnknownReason.RECOVERING
                )
                return false
            }
            lastInitialUsageRecoveryAttemptElapsedMs = nowElapsedMs.coerceAtLeast(1L)

            val windowMs = INITIAL_USAGE_EVENT_HISTORY_WINDOW_MS
            val candidate = readEvents((now - windowMs).coerceAtLeast(0L)) ?: return false
            if (!screenInteractive || refreshGeneration != foregroundRefreshGeneration.get()) {
                return false
            }
            val recovered = withContext(Dispatchers.Default) {
                val replayContext = currentCoroutineContext()
                val state = UsageActivityState()
                val recentEvents = ArrayList<UsageEventSnapshot>()
                var latestResumedTimestamp = 0L
                val overlapStart = (now - USAGE_EVENT_OVERLAP_MS).coerceAtLeast(0L)
                for ((index, item) in candidate.withIndex()) {
                    if ((index and 0x3F) == 0) {
                        replayContext.ensureActive()
                        if (!screenInteractive || refreshGeneration != foregroundRefreshGeneration.get()) {
                            return@withContext null
                        }
                    }
                    val lifecycleEventAccepted = reduceUsageActivityState(
                        state, item.eventType, item.packageName,
                        item.className, Build.VERSION.SDK_INT, item.timestamp
                    )
                    if (item.timestamp >= overlapStart) recentEvents += item
                    if (lifecycleEventAccepted &&
                        isUsageActivityResumedEvent(item.eventType, Build.VERSION.SDK_INT) &&
                        item.timestamp > latestResumedTimestamp
                    ) {
                        latestResumedTimestamp = item.timestamp
                    }
                }
                val outOfOrderPairs = candidate.zipWithNext().count { (before, after) ->
                    after.timestamp < before.timestamp
                }
                RecoveredHistory(state, recentEvents, latestResumedTimestamp, outOfOrderPairs)
            } ?: return false
            if (!screenInteractive || refreshGeneration != foregroundRefreshGeneration.get()) {
                return false
            }

            val candidateState = recovered.state
            val candidateLatest = candidateState.latestActivityKey
            val activePageSummary = candidateState.resumedActivityKeys.joinToString(",") { key ->
                "${key.substringBefore('\u0000')}/${key.substringAfter('\u0000')}"
            }
            val replayEventTail = candidate.takeLast(10).joinToString(" || ") { item ->
                val typeName = when {
                    isUsageActivityResumedEvent(item.eventType, Build.VERSION.SDK_INT) -> "RESUMED"
                    isUsageActivityPausedEvent(item.eventType, Build.VERSION.SDK_INT) -> "PAUSED"
                    item.eventType == UsageEvents.Event.DEVICE_SHUTDOWN -> "DEVICE_SHUTDOWN"
                    item.eventType == UsageEvents.Event.DEVICE_STARTUP -> "DEVICE_STARTUP"
                    else -> item.eventType.toString()
                }
                "${item.timestamp}:$typeName:${item.packageName}/${item.className ?: "<null>"}"
            }
            val candidateForegroundState = resolveSelectedAppForegroundState(
                candidateState.visibleActivityKeys,
                candidateState.latestActivityKey,
                selected
            )
            val candidateSelectedAppVisible = candidateForegroundState.isSelectedAppActive()

            if (candidateSelectedAppVisible == null) {
                SleepMateLog.addStructured(
                    this,
                    eventId = DiagnosticEventIds.FOREGROUND_HISTORY_REPLAY_UNKNOWN,
                    category = DiagnosticEventCategories.FOREGROUND_STATE,
                    message = "最近1小时历史回放仍无法明确前台状态；保持未知，不将未知状态判定为离开目标应用",
                    arguments = mapOf(
                        "replay_window_ms" to windowMs,
                        "event_count" to candidate.size,
                        "latest_resumed_timestamp" to (recovered.latestResumedTimestamp ?: 0L)
                    )
                )
                markForegroundStateUnknown(
                    reason = "前台历史回放后仍没有可确认的活动页面",
                    notificationReason = ProtectionNotice.ForegroundUnknownReason.RECOVERING
                )
                // The successful replay is a valid continuation point even when it
                // contains no visible Activity. Continue with incremental events.
                usageActivityState = candidateState
                lastForegroundEventTimestamp = recovered.latestResumedTimestamp
                lastUsageEventQueryAt = now
                processedUsageEvents.clear()
                val overlapKeys = recovered.recentEvents.map { item ->
                    usageEventDeduplicationBaseKey(item.timestamp, item.eventType, item.packageName, item.className)
                }
                processedUsageEvents.addAll(buildUsageEventDeduplicationKeys(overlapKeys))
                SleepMateLog.addStructured(
                    this,
                    eventId = DiagnosticEventIds.FOREGROUND_HISTORY_CHECKPOINT_ESTABLISHED,
                    category = DiagnosticEventCategories.FOREGROUND_STATE,
                    message = "前台历史回放已建立增量续接点；后续仅查询新事件及5秒重叠区，不重复回放完整历史",
                    arguments = mapOf(
                        "latest_resumed_timestamp" to (recovered.latestResumedTimestamp ?: 0L),
                        "overlap_window_ms" to USAGE_EVENT_OVERLAP_MS,
                        "deduplication_key_count" to overlapKeys.size
                    )
                )
                return false
            }

            val recoveredVisiblePages = candidateState.visibleActivityKeys
                .joinToString(",") { key ->
                    "${key.substringBefore('\u0000')}/${key.substringAfter('\u0000')}"
                }
            SleepMateLog.addStructured(
                this,
                eventId = DiagnosticEventIds.FOREGROUND_HISTORY_RECOVERED,
                category = DiagnosticEventCategories.FOREGROUND_STATE,
                message = "前台历史恢复已明确；回放窗口=${windowMs / 60_000L}分钟；事件数=${candidate.size}；最新页面=${candidateLatest?.substringBefore('\u0000') ?: "无"}；最新活动页面=${candidateLatest?.replace('\u0000', '/') ?: "无"}；全部恢复页面=[$activePageSummary]；当前可见页面=[$recoveredVisiblePages]；事件时间倒序相邻对=${recovered.outOfOrderAdjacentPairs}；最近10条事件=[$replayEventTail]",
                arguments = mapOf(
                    "replay_window_ms" to windowMs,
                    "event_count" to candidate.size,
                    "latest_activity_key" to (candidateLatest ?: ""),
                    "resumed_activity_keys" to activePageSummary,
                    "visible_activity_keys" to recoveredVisiblePages,
                    "out_of_order_adjacent_pairs" to recovered.outOfOrderAdjacentPairs,
                    "recent_event_tail" to replayEventTail
                )
            )

            snapshots = recovered.recentEvents
            usageActivityState = candidateState
            lastForegroundEventTimestamp = recovered.latestResumedTimestamp
            processedUsageEvents.clear()
            logSelectedForegroundSnapshot(selected, "replay_done")
        } else {
            snapshots = readEvents(
                (lastUsageEventQueryAt - USAGE_EVENT_OVERLAP_MS).coerceAtLeast(0L)
            ) ?: return false
        }

        // The query ran off-main. A screen-off or target-selection change may have
        // happened while it was suspended; never publish that now-stale snapshot.
        if (!screenInteractive || refreshGeneration != foregroundRefreshGeneration.get()) {
            return false
        }

        // UsageEvents does not expose its hidden Activity instance ID to ordinary
        // apps. Include an occurrence ordinal so identical records in one ordered
        // batch retain their multiplicity and overlapping queries remain idempotent.
        val deduplicationWindowStart = if (isInitialRecovery) {
            (now - USAGE_EVENT_OVERLAP_MS).coerceAtLeast(0L)
        } else {
            (lastUsageEventQueryAt - USAGE_EVENT_OVERLAP_MS).coerceAtLeast(0L)
        }
        // Keep every identity that can still reappear in the next overlapping
        // query. A fixed count cap can evict live keys during a dense event burst.
        pruneUsageEventDeduplicationKeys(processedUsageEvents, deduplicationWindowStart)
        // Only events in the overlap can reappear in the next query. Build
        // occurrence keys for that small tail instead of allocating a second
        // full-history list of base keys, keys, and zipped pairs.
        val recentEventOccurrences = HashMap<String, Int>()
        for (item in snapshots) {
            val className = item.className
            if (item.timestamp >= deduplicationWindowStart) {
                val baseKey =
                    usageEventDeduplicationBaseKey(item.timestamp, item.eventType, item.packageName, item.className)
                val occurrence = recentEventOccurrences[baseKey] ?: 0
                recentEventOccurrences[baseKey] = occurrence + 1
                if (!processedUsageEvents.add("$baseKey:$occurrence")) {
                    val duplicateEventType = when {
                        isUsageActivityResumedEvent(item.eventType, Build.VERSION.SDK_INT) -> "RESUMED"
                        isUsageActivityPausedEvent(item.eventType, Build.VERSION.SDK_INT) -> "PAUSED"
                        isUsageActivityStoppedEvent(item.eventType, Build.VERSION.SDK_INT) -> "STOPPED"
                        else -> item.eventType.toString()
                    }
                    if (item.packageName in selected) {
                        SleepMateLog.add(
                            this,
                            "UsageEvents重叠去重跳过：t=${item.timestamp}；type=$duplicateEventType；event=${item.packageName}/${className ?: "<null>"}；queryStart=$deduplicationWindowStart"
                        )
                    }
                    continue
                }
            }

            val eventTypeName = if (isInitialRecovery) null else when {
                isUsageActivityResumedEvent(item.eventType, Build.VERSION.SDK_INT) -> "RESUMED"
                isUsageActivityPausedEvent(item.eventType, Build.VERSION.SDK_INT) -> "PAUSED"
                isUsageActivityStoppedEvent(item.eventType, Build.VERSION.SDK_INT) -> "STOPPED"
                else -> null
            }
            val activityKey = item.packageName + "\u0000" + (className ?: "<unknown-activity>")
            // Expire diagnostic-only windows on each event. This map is never read by business state logic.
            stoppedEventDiagnosticWindows.entries.removeAll { item.timestamp > it.value.deadlineMs }
            val isResumedLifecycleEvent = isUsageActivityResumedEvent(item.eventType, Build.VERSION.SDK_INT)
            val isPausedLifecycleEvent = isUsageActivityPausedEvent(item.eventType, Build.VERSION.SDK_INT)
            val diagnosticMatches = if (!isInitialRecovery && (isResumedLifecycleEvent || isPausedLifecycleEvent)) {
                stoppedEventDiagnosticWindows.entries.filter { (stopKey, window) ->
                    item.timestamp >= window.eventTimeMs &&
                        item.timestamp <= window.deadlineMs &&
                        (stopKey == activityKey || (isResumedLifecycleEvent && stopKey != activityKey))
                }
            } else {
                emptyList()
            }
            val pausedVisibleAtStopped = if (!isInitialRecovery && eventTypeName == "STOPPED") {
                usageActivityState.pausedVisibleActivityKeys.map { it.replace('\u0000', '/') }
            } else {
                emptyList()
            }
            val replacedStopWindow = !isInitialRecovery && eventTypeName == "STOPPED" &&
                stoppedEventDiagnosticWindows.containsKey(activityKey)
            if (!isInitialRecovery && eventTypeName == "STOPPED") {
                // One active window per Activity-class key; a newer STOPPED refreshes that key's 3-second window.
                stoppedEventDiagnosticWindows[activityKey] = StoppedEventDiagnosticWindow(
                    eventTimeMs = item.timestamp,
                    deadlineMs = item.timestamp + 3_000L
                )
            }
            val diagnosticCorrelation = diagnosticMatches.joinToString(" | ") { (stopKey, window) ->
                "stopKey=${stopKey.replace('\u0000', '/')},stopT=${window.eventTimeMs},deltaMs=${item.timestamp - window.eventTimeMs}"
            }
            val selectedVisibleBefore = usageActivityState.visibleActivityKeys.any {
                it.substringBefore('\u0000') in selected
            }
            val lifecycleEventAccepted = if (!isInitialRecovery) {
                reduceUsageActivityState(
                    usageActivityState, item.eventType, item.packageName,
                    className, Build.VERSION.SDK_INT, item.timestamp
                )
            } else {
                false
            }
            val selectedVisibleAfter = usageActivityState.visibleActivityKeys.any {
                it.substringBefore('\u0000') in selected
            }
            if (!isInitialRecovery && lifecycleEventAccepted &&
                isUsageActivityResumedEvent(item.eventType, Build.VERSION.SDK_INT) &&
                item.timestamp > lastForegroundEventTimestamp
            ) {
                lastForegroundEventTimestamp = item.timestamp
            }
            if (!isInitialRecovery && eventTypeName != null) {
                val eventPackage = item.packageName
                val relevant = eventTypeName == "STOPPED" ||
                    eventPackage in selected ||
                    selectedVisibleBefore != selectedVisibleAfter ||
                    diagnosticMatches.isNotEmpty()
                if (relevant) {
                    val resumedSelectedKeys = usageActivityState.resumedActivityKeys
                        .filter { it.substringBefore('\u0000') in selected }
                    val pausedVisibleSelectedKeys = usageActivityState.pausedVisibleActivityKeys
                        .filter { it.substringBefore('\u0000') in selected }
                    val latestResumedPackage = latestResumedActivityKey?.substringBefore('\u0000')
                    val stoppedDiagnostic = if (eventTypeName == "STOPPED") {
                        "；stoppedActivityKey=${activityKey.replace('\u0000', '/')}；stopEventTime=${item.timestamp}；pausedVisibleSnapshot=$pausedVisibleAtStopped；replacedActiveWindow=$replacedStopWindow"
                    } else {
                        ""
                    }
                    val correlationDiagnostic = if (diagnosticCorrelation.isNotEmpty()) {
                        "；stoppedWindowMatches=[$diagnosticCorrelation]；correlatedEvent=${item.packageName}/${className ?: "<null>"}；correlatedType=$eventTypeName"
                    } else {
                        ""
                    }
                    SleepMateLog.addStructured(
                        this,
                        eventId = DiagnosticEventIds.SELECTED_APP_VISIBILITY_EVENT,
                        category = DiagnosticEventCategories.FOREGROUND_STATE,
                        message = "所选应用可见性取证：t=${item.timestamp}；type=$eventTypeName；event=${eventPackage}/${className ?: "<null>"}；resumedSelectedKeys=$resumedSelectedKeys；pausedVisibleSelectedKeys=$pausedVisibleSelectedKeys；visibleHasSelected=$selectedVisibleAfter；latestResumed=${latestResumedPackage ?: "无"}$stoppedDiagnostic$correlationDiagnostic",
                        arguments = mapOf(
                            "event_timestamp_ms" to item.timestamp,
                            "event_type" to eventTypeName,
                            "package_name" to eventPackage,
                            "activity_class" to (className ?: ""),
                            "resumed_selected_activity_keys" to resumedSelectedKeys.joinToString("|"),
                            "paused_visible_selected_activity_keys" to pausedVisibleSelectedKeys.joinToString("|"),
                            "selected_app_visible" to selectedVisibleAfter,
                            "latest_resumed_package" to (latestResumedPackage ?: ""),
                            "stopped_diagnostic" to stoppedDiagnostic,
                            "correlation_diagnostic" to correlationDiagnostic
                        )
                    )
                }
            }
        }

        lastUsageEventQueryAt = advanceUsageEventQueryAnchor(lastUsageEventQueryAt, now)
        val selectedForegroundState = resolveSelectedAppForegroundState(
            usageActivityState.visibleActivityKeys,
            usageActivityState.latestActivityKey,
            selected
        )
        val wasAwaitingPostSleepReentry = postSleepReentryGate.isArmed
        val postSleepVisibility = when (selectedForegroundState) {
            SelectedAppForegroundState.FOREGROUND,
            SelectedAppForegroundState.VISIBLE_NOT_FOREGROUND -> true
            SelectedAppForegroundState.NOT_VISIBLE -> false
            SelectedAppForegroundState.UNKNOWN -> null
        }
        val postSleepActuallyForeground = when (selectedForegroundState) {
            SelectedAppForegroundState.FOREGROUND -> true
            SelectedAppForegroundState.VISIBLE_NOT_FOREGROUND,
            SelectedAppForegroundState.NOT_VISIBLE -> false
            SelectedAppForegroundState.UNKNOWN -> null
        }
        val suppressForPostSleepReentry = postSleepReentryGate.shouldSuppress(
            selected = selected,
            isVisible = postSleepVisibility,
            isActuallyForeground = postSleepActuallyForeground
        )
        val selectedAppVisible = selectedForegroundState.isSelectedAppActive()
        val selectedAppActive = selectedAppVisible ?: run {
            lastForegroundPackage = null
            val resumedPackages = usageActivityState.resumedActivityKeys
                .map { it.substringBefore('\u0000') }
                .distinct()
                .sorted()
                .joinToString(",")
            val reason = "当前没有可确认的可见Activity（$resumedPackages）"
            markForegroundStateUnknown(
                reason = "$reason；保留事件状态与查询锚点",
                notificationReason = ProtectionNotice.ForegroundUnknownReason.RECOVERING,
                preserveUsageEventState = true
            )
            return false
        }
        val foreground = usageActivityState.latestActivityKey
            ?.takeIf { (it.substringBefore('\u0000') in selected) == selectedAppActive }
            ?.substringBefore('\u0000')
            ?: usageActivityState.visibleActivityKeys
                .lastOrNull { (it.substringBefore('\u0000') in selected) == selectedAppActive }
                ?.substringBefore('\u0000')
        lastForegroundPackage = foreground

        val selectedForegroundLabel = when (selectedForegroundState) {
            SelectedAppForegroundState.FOREGROUND -> "1"
            SelectedAppForegroundState.VISIBLE_NOT_FOREGROUND -> "假1"
            SelectedAppForegroundState.NOT_VISIBLE -> "0"
            SelectedAppForegroundState.UNKNOWN -> "未知"
        }
        val foregroundSnapshot = "${foreground ?: "无/未知"}($selectedForegroundLabel)"
        if (lastLoggedForegroundSnapshot != foregroundSnapshot) {
            SleepMateLog.addStructured(
                this,
                eventId = DiagnosticEventIds.SELECTED_APP_FOREGROUND_STATE_CHANGED,
                category = DiagnosticEventCategories.FOREGROUND_STATE,
                message = "前台应用识别变化：${lastLoggedForegroundSnapshot ?: "无/未知"} → $foregroundSnapshot",
                arguments = mapOf(
                    "previous_snapshot" to (lastLoggedForegroundSnapshot ?: ""),
                    "current_snapshot" to foregroundSnapshot,
                    "selected_foreground_state" to when (selectedForegroundState) {
                        SelectedAppForegroundState.FOREGROUND -> "foreground"
                        SelectedAppForegroundState.VISIBLE_NOT_FOREGROUND -> "visible_not_foreground"
                        SelectedAppForegroundState.NOT_VISIBLE -> "not_visible"
                        SelectedAppForegroundState.UNKNOWN -> "unknown"
                    },
                    "foreground_package" to (foreground ?: "")
                )
            )
            lastLoggedForegroundSnapshot = foregroundSnapshot
        }
        val previousTargetAppForeground = targetAppForeground
        setTargetAppForeground(selectedAppActive)
        if (wasAwaitingPostSleepReentry && !suppressForPostSleepReentry &&
            previousTargetAppForeground == true &&
            targetAppForeground == true && protectionJob?.isActive != true
        ) {
            // A 0→1 transition is scheduled by setTargetAppForeground().
            // A fake-1→1 transition keeps the Boolean visibility true, so schedule here.
            scheduleDetectionAfterSelectedAppEntry()
            SleepMateLog.addStructured(
                this,
                eventId = DiagnosticEventIds.POST_SLEEP_FOREGROUND_WAIT_RELEASED,
                category = DiagnosticEventCategories.DETECTION_SCHEDULE,
                message = ""
            )
        }
        return true
    }

    private fun logSelectedForegroundSnapshot(selected: Set<String>, phase: String) {
        val selectedVisibleKeys = usageActivityState.visibleActivityKeys
            .filter { it.substringBefore('\u0000') in selected }
        val selectedResumedKeys = usageActivityState.resumedActivityKeys
            .filter { it.substringBefore('\u0000') in selected }
        val selectedPausedVisibleKeys = usageActivityState.pausedVisibleActivityKeys
            .filter { it.substringBefore('\u0000') in selected }
        val latestResumed = latestResumedActivityKey
            ?.replace('\u0000', '/')
            ?: "none"
        val selectedForegroundState = resolveSelectedAppForegroundState(
            usageActivityState.visibleActivityKeys,
            usageActivityState.latestActivityKey,
            selected
        )
        val stoppedDiagnosticSnapshot = stoppedEventDiagnosticWindows.entries.joinToString(",") { (key, window) ->
            "${key.replace('\u0000', '/')}@${window.eventTimeMs}->${window.deadlineMs}"
        }
        SleepMateLog.addStructured(
            this,
            eventId = DiagnosticEventIds.SELECTED_FOREGROUND_SNAPSHOT,
            category = DiagnosticEventCategories.FOREGROUND_STATE,
            message = "fgSnapshot phase=$phase; selectedVisibleKeys=$selectedVisibleKeys; " +
                "selectedResumedKeys=$selectedResumedKeys; " +
                "selectedPausedVisibleKeys=$selectedPausedVisibleKeys; " +
                "latestResumed=$latestResumed; selectedAppState=${when (selectedForegroundState) {
                    SelectedAppForegroundState.FOREGROUND -> "1"
                    SelectedAppForegroundState.VISIBLE_NOT_FOREGROUND -> "假1"
                    SelectedAppForegroundState.NOT_VISIBLE -> "0"
                    SelectedAppForegroundState.UNKNOWN -> "未知"
                }}; targetAppForeground=$targetAppForeground; stoppedDiagnostics=[$stoppedDiagnosticSnapshot]",
            arguments = mapOf(
                "phase" to phase,
                "selected_visible_activity_keys" to selectedVisibleKeys.joinToString("|"),
                "selected_resumed_activity_keys" to selectedResumedKeys.joinToString("|"),
                "selected_paused_visible_activity_keys" to selectedPausedVisibleKeys.joinToString("|"),
                "latest_resumed_activity_key" to latestResumed,
                "selected_foreground_state" to when (selectedForegroundState) {
                    SelectedAppForegroundState.FOREGROUND -> "foreground"
                    SelectedAppForegroundState.VISIBLE_NOT_FOREGROUND -> "visible_not_foreground"
                    SelectedAppForegroundState.NOT_VISIBLE -> "not_visible"
                    SelectedAppForegroundState.UNKNOWN -> "unknown"
                },
                "target_app_visible" to (targetAppForeground?.toString() ?: "unknown"),
                "stopped_event_diagnostic_windows" to stoppedDiagnosticSnapshot
            )
        )
    }

    private fun markForegroundStateUnknown(
        reason: String,
        resetRecoveryThrottle: Boolean = false,
        notificationReason: ProtectionNotice.ForegroundUnknownReason = ProtectionNotice.ForegroundUnknownReason.RETRYING,
        preserveUsageEventState: Boolean = false
    ) {
        val wasKnown = targetAppForeground != null
        targetAppForeground = null
        if (!preserveUsageEventState) {
            // Query failures break the event timeline and require a bounded replay.
            // A valid event stream with no decisive foreground page (multi-resume or
            // no RESUMED Activity) is not a query failure; retain its reducer state
            // and incremental anchor while waiting for the next lifecycle event.
            lastUsageEventQueryAt = 0L
            lastForegroundEventTimestamp = 0L
            if (resetRecoveryThrottle) lastInitialUsageRecoveryAttemptElapsedMs = 0L
            usageActivityState = UsageActivityState()
            processedUsageEvents.clear()
        }
        val hasActiveDetectionResources =
            wasKnown || detectionJob?.isActive == true || awakeCheckOverlayController?.isShowing == true || sensorRegistered
        if (!hasActiveDetectionResources) {
            // The first foreground query can fail before any known state exists.
            // Avoid repeating teardown/logging when there is nothing to stop, but
            // do not skip cleanup if an earlier platform unregister failed.
            updateNotification(ProtectionNotice.ForegroundStateUnknown(notificationReason))
            return
        }
        SleepMateLog.addStructured(
            this,
            eventId = DiagnosticEventIds.SELECTED_APP_FOREGROUND_STATE_UNKNOWN,
            category = DiagnosticEventCategories.FOREGROUND_STATE,
            message = "所选应用前台状态变为未知：$reason；暂停检测但不判定为用户离开应用",
            arguments = mapOf("reason" to reason)
        )
        detectionJob?.cancel()
        detectionJob = null
        // Unknown is not proof that the user left the selected app; dismiss any prompt until foreground state is known again.
        dismissSleepPrompt()
        if (sensorRegistered) {
            unregisterMotionSensor("前台状态未知", "暂停新检测")
        }
        updateNotification(ProtectionNotice.ForegroundStateUnknown(notificationReason))
    }

    private fun setTargetAppForeground(active: Boolean) {
        val previous = targetAppForeground
        if (previous == active) return
        targetAppForeground = active
        // Unknown -> inactive is the first confirmed snapshot, not a leave
        // transition. Keep the startup/recovery notice until the app is entered.
        if (previous == null && !active) return
        SleepMateLog.addStructured(
            this,
            eventId = if (active) DiagnosticEventIds.SELECTED_APP_ENTERED_VISIBLE_RANGE else DiagnosticEventIds.ALL_SELECTED_APPS_LEFT_VISIBLE_RANGE,
            category = DiagnosticEventCategories.FOREGROUND_STATE,
            message = if (active) "所选监测应用进入前台；恢复睡眠检测" else "已离开全部所选监测应用；暂停睡眠检测",
            arguments = mapOf(
                "previous_visible_state" to (previous ?: "unknown"),
                "current_visible_state" to active
            )
        )
        if (active) {
            if (postSleepReentryGate.isArmed) {
                updateNotification(ProtectionNotice.AwaitingForegroundReentry)
                SleepMateLog.addStructured(
                    this,
                    eventId = DiagnosticEventIds.POST_SLEEP_DETECTION_PAUSED_AWAITING_REENTRY,
                    category = DiagnosticEventCategories.DETECTION_SCHEDULE,
                    message = ""
                )
                return
            }
            // A foreground transition after sleep has been confirmed must
            // not erase that commitment or restart detection during HOME/lock.
            if (protectionJob?.isActive == true) {
                SleepMateLog.addStructured(
                    this,
                    eventId = DiagnosticEventIds.SELECTED_APP_REENTERED_DURING_PROTECTION_EXECUTION,
                    category = DiagnosticEventCategories.PROTECTION_EXECUTION,
                    message = ""
                )
                return
            }
            scheduleDetectionAfterSelectedAppEntry()
        } else {
            detectionJob?.cancel()
            dismissSleepPrompt()
            unregisterMotionSensor("离开所选应用", "暂停检测")
            // Once formal protection has been queued, leaving the selected app must not
            // clear its triggered state or cancel the HOME/lock sequence.
            if (protectionJob?.isCompleted != false) {
                triggered.set(false)
            }
            updateNotification(
                if (postSleepReentryGate.isArmed) {
                    ProtectionNotice.AwaitingForegroundReentry
                } else {
                    ProtectionNotice.TargetAppLeft
                }
            )
        }
    }

    /**
     * Shared scheduling path for a normal 0→1 entry and a post-sleep fake-1→1
     * re-entry. The caller has already established that the selected app is
     * visible and the sleep execution is no longer active.
     */
    private fun scheduleDetectionAfterSelectedAppEntry() {
        if (!screenInteractive || targetAppForeground != true || protectionJob?.isActive == true) return
        lastActivityAt = SystemClock.elapsedRealtime()
        stillSince = 0L
        triggered.set(false)
        val minutes = DetectionIntervalPreferences.getMinutes(this)
        updateNotification(ProtectionNotice.TargetAppEntered(minutes), forceRefresh = true)
        scheduleDetection(DetectionIntervalPreferences.getIntervalMs(this), requireIdle = true)
    }

    private fun registerMotionSensor() {
        // A failed unregister leaves the platform listener's ownership uncertain.
        // Its callback admission has already been closed by clearing the registration
        // timestamp, so retry detachment before attempting to register a fresh listener.
        if (sensorRegistered) {
            unregisterMotionSensor("重新注册前清理旧监听", "注册新监听")
            if (sensorRegistered) {
                SleepMateLog.addStructured(
                    this,
                    eventId = DiagnosticEventIds.MOTION_SENSOR_REREGISTRATION_SKIPPED,
                    category = DiagnosticEventCategories.MOTION_SENSOR,
                    message = "运动传感器重新注册跳过：旧监听注销仍失败；避免重复注册或保留失效监听",
                    arguments = mapOf("listener_still_registered" to sensorRegistered)
                )
                return
            }
        }
        motionSensorAccuracyReliable = true
        motionReference = null
        val sensor = try {
            sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        } catch (e: Exception) {
            SleepMateLog.addStructured(
                this,
                eventId = DiagnosticEventIds.MOTION_SENSOR_LOOKUP_FAILED,
                category = DiagnosticEventCategories.MOTION_SENSOR,
                message = "motion sensor lookup FAILED error=${e.javaClass.simpleName}:${e.message ?: "no message"}",
                arguments = mapOf(
                    "exception_class" to e.javaClass.simpleName,
                    "exception_message" to (e.message ?: "")
                )
            )
            null
        } ?: run {
            SleepMateLog.addStructured(
                this,
                eventId = DiagnosticEventIds.MOTION_SENSOR_UNAVAILABLE,
                category = DiagnosticEventCategories.MOTION_SENSOR,
                message = "motion sensor unavailable: accelerometer not found",
                arguments = mapOf("sensor_type" to Sensor.TYPE_ACCELEROMETER)
            )
            return
        }
        // Sample at approximately 3.3 Hz without batching so movement callbacks are not delayed.
        // A missing sensor or failed registration is treated as a technical failure;
        // scheduleDetection retries at the user's configured interval, not in a rapid loop.
        sensorRegistered = try {
            sensorManager.registerListener(
                this,
                sensor,
                MOTION_SENSOR_SAMPLING_PERIOD_US,
                MOTION_SENSOR_MAX_REPORT_LATENCY_US
            )
        } catch (e: Exception) {
            SleepMateLog.addStructured(
                this,
                eventId = DiagnosticEventIds.MOTION_SENSOR_REGISTRATION_FAILED,
                category = DiagnosticEventCategories.MOTION_SENSOR,
                message = "motion sensor registration FAILED error=${e.javaClass.simpleName}:${e.message ?: "no message"}",
                arguments = mapOf(
                    "exception_class" to e.javaClass.simpleName,
                    "exception_message" to (e.message ?: "")
                )
            )
            false
        }
        sensorRegisteredAtElapsedMs = if (sensorRegistered) SystemClock.elapsedRealtime() else 0L
        lastSensorEventAtElapsedMs = 0L
        lastInvalidMotionSampleLogAtElapsedMs = 0L
        stillSince = 0L
        motionReference = null
        motionDiagnosticSampleCountInRound = 0
        SleepMateLog.addStructured(
            this,
            eventId = DiagnosticEventIds.MOTION_SENSOR_REGISTRATION_RESULT,
            category = DiagnosticEventCategories.MOTION_SENSOR,
            message = "motion sensor register result=$sensorRegistered",
            arguments = mapOf(
                "registered" to sensorRegistered,
                "registration_timestamp_ms" to sensorRegisteredAtElapsedMs,
                "sampling_period_us" to MOTION_SENSOR_SAMPLING_PERIOD_US,
                "max_report_latency_us" to MOTION_SENSOR_MAX_REPORT_LATENCY_US
            )
        )
    }

    private fun unregisterMotionSensor(reason: String, nextStage: String) {
        val wasRegistered = sensorRegistered
        val registeredDurationMs = if (sensorRegisteredAtElapsedMs > 0L) {
            (SystemClock.elapsedRealtime() - sensorRegisteredAtElapsedMs).coerceAtLeast(0L)
        } else {
            0L
        }
        if (!wasRegistered) {
            try {
                SleepMateLog.addStructured(
                    this,
                    eventId = DiagnosticEventIds.MOTION_SENSOR_UNREGISTRATION_SKIPPED,
                    category = DiagnosticEventCategories.MOTION_SENSOR,
                    message = "运动传感器注销跳过；原因=$reason；注销前已注册=false；下一阶段=$nextStage",
                    arguments = mapOf(
                        "reason" to reason,
                        "was_registered" to false,
                        "next_stage" to nextStage
                    )
                )
            } catch (_: Exception) {
                // A missing listener requires no teardown; logging is best-effort.
            }
            return
        }

        var unregisterSucceeded = false
        try {
            sensorManager.unregisterListener(this)
            unregisterSucceeded = true
        } catch (error: Exception) {
            try {
                Log.w(TAG, "Motion sensor unregister failed: ${error.javaClass.simpleName}: ${error.message}", error)
            } catch (_: Exception) {
                // Continue resetting local state even if diagnostics fail.
            }
        } finally {
            // Close callback admission even when the platform call fails.
            // Keep the registration flag only on ordinary unregister failure
            // so a later lifecycle transition can retry.
            sensorRegistered = !unregisterSucceeded
            motionSensorAccuracyReliable = true
            sensorRegisteredAtElapsedMs = 0L
            lastSensorEventAtElapsedMs = 0L
            stillSince = 0L
            motionReference = null
            motionDiagnosticSampleCountInRound = 0
        }
        try {
            SleepMateLog.addStructured(
                this,
                eventId = DiagnosticEventIds.MOTION_SENSOR_UNREGISTRATION_RESULT,
                category = DiagnosticEventCategories.MOTION_SENSOR,
                message = "运动传感器已请求注销；原因=$reason；注销前已注册=true；注销调用成功=$unregisterSucceeded；本轮注册时长=${registeredDurationMs}ms；下一阶段=$nextStage",
                arguments = mapOf(
                    "reason" to reason,
                    "was_registered" to true,
                    "unregister_succeeded" to unregisterSucceeded,
                    "registration_duration_ms" to registeredDurationMs,
                    "next_stage" to nextStage
                )
            )
        } catch (_: Exception) {
            // Teardown state must not depend on diagnostic persistence.
        }
    }

    private fun stopDetectionWhileKeyguardLocked() {
        val hadDetectionWork = detectionJob?.isActive == true ||
            stillSince != 0L ||
            sensorRegistered ||
            awakeCheckOverlayController?.isShowing == true
        detectionJob?.cancel()
        detectionJob = null
        stillSince = 0L
        if (awakeCheckOverlayController?.isShowing == true) dismissSleepPrompt()
        if (sensorRegistered) {
            unregisterMotionSensor("锁屏状态", "等待用户解锁")
        }
        if (hadDetectionWork) {
            SleepMateLog.addStructured(
                this,
                eventId = DiagnosticEventIds.KEYGUARD_STILL_SHOWING,
                category = DiagnosticEventCategories.SCREEN_STATE,
                message = "锁屏仍处于显示状态；检测已停止，等待用户解锁",
                arguments = mapOf("screen_interactive" to screenInteractive)
            )
        }
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (sensorRegistered && screenInteractive && isKeyguardLockedSafely()) {
            stopDetectionWhileKeyguardLocked()
            return
        }
        // Ignore late callbacks after the accelerometer has been unregistered.
        if (!sensorRegistered || !screenInteractive || targetAppForeground != true || triggered.get() ||
            event?.sensor?.type != Sensor.TYPE_ACCELEROMETER || !motionSensorAccuracyReliable
        ) return
        // SensorEvent.timestamp uses the elapsed-realtime time base. Ignore samples
        // queued before this registration so an old callback cannot seed a new
        // stillness interval or make a stale sensor stream look fresh.
        val sampleAtElapsedMs = event.timestamp / 1_000_000L
        val registrationAtElapsedMs = sensorRegisteredAtElapsedMs
        if (registrationAtElapsedMs <= 0L || sampleAtElapsedMs < registrationAtElapsedMs) {
            return
        }
        val now = SystemClock.elapsedRealtime()
        val previousSensorEventAt = lastSensorEventAtElapsedMs
        if (!isFreshMotionSensorSample(
                sampleAtElapsedMs,
                now,
                registrationAtElapsedMs,
                SENSOR_EVENT_STALE_TIMEOUT_MS
            )
        ) {
            if (shouldResetStillnessForStaleSample(
                    previousSensorEventAt,
                    now,
                    SENSOR_EVENT_STALE_TIMEOUT_MS
                )
            ) {
                stillSince = 0L
                motionReference = null
            }
            return
        }
        // Ignore duplicate or out-of-order callbacks before inspecting payloads;
        // an old malformed callback must not reset a newer valid sensor interval.
        if (previousSensorEventAt > 0L && sampleAtElapsedMs <= previousSensorEventAt) {
            return
        }
        // A fresh malformed sample proves that this interval has no usable
        // motion evidence. Break stillness immediately rather than letting its
        // elapsed time count toward the sleep-detection trigger.
        val values = event.values
        if (values.size < 3 || !values[0].isFinite() || !values[1].isFinite() || !values[2].isFinite()) {
            // Freshness and monotonic ordering were established above, so this
            // malformed sample definitively breaks the current stillness interval.
            stillSince = 0L
            motionReference = null
            if (lastInvalidMotionSampleLogAtElapsedMs == 0L ||
                now - lastInvalidMotionSampleLogAtElapsedMs >= INVALID_SENSOR_SAMPLE_LOG_INTERVAL_MS
            ) {
                lastInvalidMotionSampleLogAtElapsedMs = now
                SleepMateLog.addStructured(
                    this,
                    eventId = DiagnosticEventIds.MOTION_SENSOR_SAMPLE_INVALID,
                    category = DiagnosticEventCategories.MOTION_SENSOR,
                    message = "motion sensor sample invalid: expected 3 finite accelerometer axes; stillness continuity reset",
                    arguments = mapOf(
                        "axis_count" to values.size,
                        "stillness_continuity_reset" to true
                    )
                )
            }
            return
        }
        lastInvalidMotionSampleLogAtElapsedMs = 0L
        if (previousSensorEventAt == 0L) {
            val registrationToSampleMs = (sampleAtElapsedMs - sensorRegisteredAtElapsedMs).coerceAtLeast(0L)
            SleepMateLog.addStructured(
                this,
                eventId = DiagnosticEventIds.MOTION_SENSOR_FIRST_VALID_SAMPLE,
                category = DiagnosticEventCategories.MOTION_SENSOR,
                message = "motion sensor first valid sample received; registrationToSampleMs=$registrationToSampleMs",
                arguments = mapOf("registration_to_sample_ms" to registrationToSampleMs)
            )
        }
        // A fresh callback after a long delivery gap cannot continue an older
        // stillness interval: no sensor evidence exists for the missing period.
        if (shouldResetStillnessForStaleSample(
                previousSensorEventAt,
                sampleAtElapsedMs,
                SENSOR_EVENT_STALE_TIMEOUT_MS
            )
        ) {
            stillSince = 0L
            // A long delivery gap also invalidates the old gravity baseline:
            // the device may have rotated while no sensor evidence was available.
            motionReference = null
        }
        // Only a fresh, in-order sample may establish or compare the gravity baseline.
        // Stale queued callbacks must not influence the next valid motion decision.
        val magnitude = kotlin.math.sqrt(
            values[0] * values[0] +
            values[1] * values[1] +
            values[2] * values[2]
        )
        val reference = motionReference
        val isMotion = isAccelerometerMotion(
            magnitude = magnitude,
            x = values[0],
            y = values[1],
            z = values[2],
            reference = reference,
            gravityMagnitude = SensorManager.GRAVITY_EARTH,
            magnitudeThreshold = MOVEMENT_THRESHOLD,
            orientationDeltaThreshold = ORIENTATION_MOVEMENT_THRESHOLD
        )
        val sampleIndex = ++motionDiagnosticSampleCountInRound
        val gravityDelta = kotlin.math.abs(magnitude - SensorManager.GRAVITY_EARTH)
        val vectorDelta = reference?.let {
            val dx = values[0] - it.x
            val dy = values[1] - it.y
            val dz = values[2] - it.z
            kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)
        }
        val motionReason = when {
            reference == null -> "baseline"
            gravityDelta > MOVEMENT_THRESHOLD -> "magnitude"
            vectorDelta != null && vectorDelta > ORIENTATION_MOVEMENT_THRESHOLD -> "orientation"
            else -> "still"
        }
        if (sampleIndex <= 3 || isMotion) {
            SleepMateLog.addStructuredVerbose(
                this,
                eventId = DiagnosticEventIds.MOTION_SENSOR_SAMPLE_DIAGNOSTIC,
                category = DiagnosticEventCategories.MOTION_SENSOR,
                message = "运动样本诊断：本轮序号=$sampleIndex；XYZ=(${values[0]},${values[1]},${values[2]})；合量=$magnitude；重力偏差=$gravityDelta；参考方向=${reference?.let { "(${it.x},${it.y},${it.z})" } ?: "尚未建立"}；方向变化量=${vectorDelta ?: "未比较"}；合量阈值=$MOVEMENT_THRESHOLD；方向阈值=$ORIENTATION_MOVEMENT_THRESHOLD；判定=$isMotion；原因=$motionReason",
                arguments = mapOf(
                    "sample_index" to sampleIndex,
                    "x" to values[0],
                    "y" to values[1],
                    "z" to values[2],
                    "magnitude" to magnitude,
                    "gravity_delta" to gravityDelta,
                    "reference_x" to reference?.x,
                    "reference_y" to reference?.y,
                    "reference_z" to reference?.z,
                    "vector_delta" to vectorDelta,
                    "magnitude_threshold" to MOVEMENT_THRESHOLD,
                    "orientation_delta_threshold" to ORIENTATION_MOVEMENT_THRESHOLD,
                    "is_motion" to isMotion,
                    "motion_reason" to motionReason
                )
            )
        }
        if (reference == null) {
            // Keep the first valid gravity vector for this sensor round.
            // Updating it every sample would hide slow device rotation.
            motionReference = AccelerometerReference(values[0], values[1], values[2])
        }
        val wasStill = stillSince > 0L
        lastSensorEventAtElapsedMs = sampleAtElapsedMs
        if (isMotion) {
            if (wasStill || awakeCheckOverlayController?.isShowing == true) {
                SleepMateLog.addStructuredVerbose(
                    this,
                    eventId = DiagnosticEventIds.MOTION_DETECTED,
                    category = DiagnosticEventCategories.MOTION_SENSOR,
                    message = "motion detected; sleep prompt cancelled and detection interval restarted",
                    arguments = mapOf(
                        "previously_still" to wasStill,
                        "sleep_prompt_was_showing" to (awakeCheckOverlayController?.isShowing == true)
                    )
                )
            }
            lastActivityAt = now
            stillSince = 0L
            dismissSleepPrompt()
            // End this sensor round immediately. The next round starts only after
            // the full user-configured waiting interval has elapsed.
            val minutes = DetectionIntervalPreferences.getMinutes(this)
            unregisterMotionSensor("检测到手机活动", "重新等待${minutes}分钟")
            updateNotification(ProtectionNotice.PhoneActive(minutes), forceRefresh = true)
            scheduleDetection(DetectionIntervalPreferences.getIntervalMs(this), requireIdle = true)
        } else if (stillSince == 0L) {
            stillSince = sampleAtElapsedMs
            SleepMateLog.addStructuredVerbose(
                this,
                eventId = DiagnosticEventIds.PHONE_BECAME_STILL,
                category = DiagnosticEventCategories.MOTION_SENSOR,
                message = "phone became still; 8-second stillness timer started",
                arguments = mapOf(
                    "still_since_elapsed_ms" to stillSince,
                    "required_stillness_ms" to PHONE_STILL_REQUIRED_MS
                )
            )
            // A newly valid still sample is the event that starts the 8-second
            // Wake the pending first-sample timeout so the overlay is shown
            // at the stillness deadline instead of waiting for the
            // original 10-second sensor-startup timeout to expire.
            scheduleDetection(PHONE_STILL_REQUIRED_MS, requireIdle = true)
        }
    }

    private fun startAwakeConfirmation() {
        showSleepPrompt()
    }

    private fun scheduleDetection(delayMs: Long, requireIdle: Boolean = false) {
        SleepMateLog.addStructuredVerbose(
            this,
            eventId = DiagnosticEventIds.DETECTION_SCHEDULED,
            category = DiagnosticEventCategories.DETECTION_SCHEDULE,
            message = "detection scheduled delayMs=${delayMs.coerceAtLeast(0L)} requireIdle=$requireIdle foreground=$targetAppForeground screenOn=$screenInteractive",
            arguments = mapOf(
                "delay_ms" to delayMs.coerceAtLeast(0L),
                "require_idle" to requireIdle,
                "target_app_visible" to (targetAppForeground?.toString() ?: "unknown"),
                "screen_interactive" to screenInteractive
            )
        )
        detectionJob?.cancel()
        if (!screenInteractive || targetAppForeground != true || triggered.get()) return
        if (isKeyguardLockedSafely()) {
            stopDetectionWhileKeyguardLocked()
            return
        }
        detectionJob = scope.launch {
            delay(delayMs.coerceAtLeast(0L))
            if (!screenInteractive || targetAppForeground != true || triggered.get()) return@launch
            if (isKeyguardLockedSafely()) {
                stopDetectionWhileKeyguardLocked()
                return@launch
            }
            val now = SystemClock.elapsedRealtime()
            if (requireIdle) {
                val idleFor = now - lastActivityAt
                val requiredIntervalMs = DetectionIntervalPreferences.getIntervalMs(this@ProtectionService)
                if (idleFor < requiredIntervalMs) {
                    val remainingMs = requiredIntervalMs - idleFor
                    // A stale/overlapping schedule must never leave the accelerometer
                    // active while the configured full waiting interval is incomplete.
                    unregisterMotionSensor("完整检测间隔尚未满足", "继续等待剩余时间")
                    val remainingMinutes = ((remainingMs + 59_999L) / 60_000L).coerceAtLeast(1L)
                    SleepMateLog.addStructured(
                        this@ProtectionService,
                        eventId = DiagnosticEventIds.WAITING_FOR_FULL_DETECTION_INTERVAL,
                        category = DiagnosticEventCategories.DETECTION_SCHEDULE,
                        message = "",
                        arguments = mapOf("remaining_wait_ms" to remainingMs)
                    )
                    SleepMateLog.addVerbose(
                        this@ProtectionService,
                        "full idle interval not reached; idleForMs=$idleFor remainingMs=$remainingMs; sensor registration deferred"
                    )
                    scheduleDetection(remainingMs, requireIdle = true)
                    return@launch
                }
            }

            // The complete configured wait must elapse before the accelerometer
            // is registered. It remains unregistered throughout any remaining wait.
            if (!(isMotionSensorRegistrationUsable(sensorRegistered, sensorRegisteredAtElapsedMs) && lastSensorEventAtElapsedMs == 0L)) {
                SleepMateLog.addStructured(
                    this@ProtectionService,
                    eventId = DiagnosticEventIds.DETECTION_INTERVAL_ELAPSED_SENSOR_CHECK,
                    category = DiagnosticEventCategories.MOTION_SENSOR,
                    message = "检测间隔已结束；正在检查运动传感器状态",
                    arguments = mapOf(
                        "sensor_registered" to sensorRegistered,
                        "sensor_registered_at_elapsed_ms" to sensorRegisteredAtElapsedMs
                    )
                )
            }
            if (!isMotionSensorRegistrationUsable(sensorRegistered, sensorRegisteredAtElapsedMs)) {
                SleepMateLog.record(this@ProtectionService, "完整检测间隔已满足；开始注册运动传感器")
                registerMotionSensor()
                if (!isMotionSensorRegistrationUsable(sensorRegistered, sensorRegisteredAtElapsedMs)) {
                    val retryIntervalMs = DetectionIntervalPreferences.getIntervalMs(this@ProtectionService)
                    SleepMateLog.record(
                        this@ProtectionService,
                        "motion sensor registration unavailable; retrying after configured interval=" + retryIntervalMs + "ms"
                    )
                    SleepMateLog.addStructured(
                        this@ProtectionService,
                        eventId = DiagnosticEventIds.MOTION_SENSOR_UNAVAILABLE_RETRY_SCHEDULED,
                        category = DiagnosticEventCategories.MOTION_SENSOR,
                        message = "运动传感器暂不可用；按设定间隔重新检测",
                        arguments = mapOf("retry_interval_ms" to retryIntervalMs)
                    )
                    scheduleDetection(retryIntervalMs)
                    return@launch
                }
            }
            if (!isActive) return@launch

            // Use a timestamp captured after registerMotionSensor(). The earlier
            // schedule timestamp predates registration and can produce a negative
            // registrationAgeMs on the first sample check.
            val sensorCheckNow = SystemClock.elapsedRealtime()
            val sensorSampleIsFresh = lastSensorEventAtElapsedMs > 0L &&
                sensorCheckNow - lastSensorEventAtElapsedMs <= SENSOR_EVENT_STALE_TIMEOUT_MS
            val sensorRegistrationAgeMs = if (sensorRegisteredAtElapsedMs > 0L) {
                sensorCheckNow - sensorRegisteredAtElapsedMs
            } else {
                Long.MAX_VALUE
            }
            if (!sensorSampleIsFresh) {
                if (lastSensorEventAtElapsedMs == 0L && sensorRegistrationAgeMs <= SENSOR_INITIAL_SAMPLE_TIMEOUT_MS) {
                    val remainingSampleWaitMs = SENSOR_INITIAL_SAMPLE_TIMEOUT_MS - sensorRegistrationAgeMs
                    SleepMateLog.record(
                        this@ProtectionService,
                        "waiting for first accelerometer sample; registrationAgeMs=$sensorRegistrationAgeMs remainingMs=$remainingSampleWaitMs"
                    )
                    SleepMateLog.addStructured(
                        this@ProtectionService,
                        eventId = DiagnosticEventIds.WAITING_FOR_FIRST_MOTION_SAMPLE,
                        category = DiagnosticEventCategories.MOTION_SENSOR,
                        message = "正在等待首个有效运动传感器数据",
                        arguments = mapOf(
                            "registration_age_ms" to sensorRegistrationAgeMs,
                            "remaining_wait_ms" to remainingSampleWaitMs
                        )
                    )
                    scheduleDetection(remainingSampleWaitMs.coerceAtLeast(250L), requireIdle)
                    return@launch
                }
                SleepMateLog.record(
                    this@ProtectionService,
                    "motion sensor sampling invalid; fresh=$sensorSampleIsFresh registrationAgeMs=$sensorRegistrationAgeMs " +
                        "registeredAt=$sensorRegisteredAtElapsedMs lastEventAt=$lastSensorEventAtElapsedMs now=$now"
                )
                val retryIntervalMs = DetectionIntervalPreferences.getIntervalMs(this@ProtectionService)
                unregisterMotionSensor("传感器数据无效", "按设定间隔重试")
                SleepMateLog.record(
                    this@ProtectionService,
                    "motion sensor sampling invalid; retrying after configured interval=" + retryIntervalMs + "ms"
                )
                SleepMateLog.addStructured(
                    this@ProtectionService,
                    eventId = DiagnosticEventIds.MOTION_SENSOR_SAMPLE_INVALID_RETRY_SCHEDULED,
                    category = DiagnosticEventCategories.MOTION_SENSOR,
                    message = "运动传感器数据无效；按设定间隔重新检测",
                    arguments = mapOf(
                        "sensor_sample_fresh" to sensorSampleIsFresh,
                        "registration_age_ms" to sensorRegistrationAgeMs,
                        "last_sensor_event_elapsed_ms" to lastSensorEventAtElapsedMs,
                        "retry_interval_ms" to retryIntervalMs
                    )
                )
                scheduleDetection(retryIntervalMs)
                return@launch
            }

            val stillFor = if (stillSince == 0L) 0L else sensorCheckNow - stillSince
            if (stillFor < PHONE_STILL_REQUIRED_MS) {
                updateNotification(ProtectionNotice.PhoneStill)
                scheduleDetection((PHONE_STILL_REQUIRED_MS - stillFor).coerceAtLeast(1000L), requireIdle)
                return@launch
            }

            val power = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (!power.isInteractive || !screenInteractive) {
                SleepMateLog.record(this@ProtectionService, "sleep prompt skipped: screen is off")
                return@launch
            }
            SleepMateLog.record(this@ProtectionService, "phone still for ${stillFor}ms; showing sleep prompt")
            startAwakeConfirmation()
        }
    }

    /** Shows the confirmation overlay after the normal idle + stillness gates. */
    private fun showSleepPrompt() {
        if (!screenInteractive || targetAppForeground != true || triggered.get()) return
        if (isKeyguardLockedSafely()) {
            stopDetectionWhileKeyguardLocked()
            return
        }
        if (awakeCheckOverlayController?.isShowing == true) return
        if (!Settings.canDrawOverlays(this)) {
            updateNotification(ProtectionNotice.OverlayPermissionRequired)
            SleepMateLog.addStructured(
                this,
                eventId = DiagnosticEventIds.SLEEP_CONFIRMATION_OVERLAY_PERMISSION_MISSING,
                category = DiagnosticEventCategories.SLEEP_CONFIRMATION,
                message = "睡眠确认提示未显示：悬浮窗权限未授予"
            )
            unregisterMotionSensor("悬浮窗权限不可用", "按设定间隔重试")
            scheduleDetection(DetectionIntervalPreferences.getIntervalMs(this))
            return
        }

        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        class OverlayRoot(context: Context, private val isLandscape: Boolean) : android.widget.FrameLayout(context) {
            var countdownView: android.view.View? = null
            private var landscapeCountdownSizeApplied = false

            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                if (
                    isLandscape &&
                    !landscapeCountdownSizeApplied &&
                    android.view.View.MeasureSpec.getMode(heightMeasureSpec) ==
                        android.view.View.MeasureSpec.EXACTLY
                ) {
                    // The MATCH_PARENT root receives the overlay window's actual
                    // available height from WindowManager.
                    val availableHeightDp =
                        android.view.View.MeasureSpec.getSize(heightMeasureSpec) / density
                    countdownView?.let { view ->
                        val size = dp(if (availableHeightDp > 365f) 156 else 108)
                        view.layoutParams =
                            (view.layoutParams as android.widget.LinearLayout.LayoutParams).apply {
                                width = size
                                height = size
                            }
                        landscapeCountdownSizeApplied = true
                    }
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }
        val root = OverlayRoot(
            this,
            resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        ).apply {
            // Deep graphite scrim: the app remains faintly visible underneath,
            // while the confirmation becomes the only visual focus.
            setBackgroundColor(android.graphics.Color.argb(150, 9, 11, 15))
            isClickable = true
            systemUiVisibility = (
                android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                    android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                )
        }
        val content = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER_HORIZONTAL
            setPadding(dp(30), dp(18), dp(30), dp(18))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(android.graphics.Color.argb(185, 25, 29, 36))
                cornerRadius = dp(28).toFloat()
                setStroke(dp(1), android.graphics.Color.argb(55, 255, 255, 255))
            }
            elevation = dp(18).toFloat()
        }
        val eyebrow = android.widget.TextView(this).apply {
            text = "S L E E P M A T E"
            textSize = 11f
            letterSpacing = 0.22f
            setTextColor(android.graphics.Color.rgb(157, 165, 178))
            gravity = android.view.Gravity.CENTER
        }
        val title = android.widget.TextView(this).apply {
            text = this@ProtectionService.getString(R.string.overlay_title)
            textSize = 25f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setTextColor(android.graphics.Color.WHITE)
            gravity = android.view.Gravity.CENTER
            setPadding(0, dp(18), 0, dp(8))
        }
        val detail = android.widget.TextView(this).apply {
            text = this@ProtectionService.getString(R.string.overlay_detail)
            textSize = 14f
            setTextColor(android.graphics.Color.rgb(170, 178, 190))
            gravity = android.view.Gravity.CENTER
            setPadding(0, 0, 0, dp(22))
        }
        val countdownSize = dp(156)
        val countdown = object : android.view.View(this) {
            private val trackPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.argb(75, 210, 218, 230)
                style = android.graphics.Paint.Style.STROKE
                strokeWidth = dp(5).toFloat()
                strokeCap = android.graphics.Paint.Cap.ROUND
            }
            private val progressPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.rgb(222, 228, 238)
                style = android.graphics.Paint.Style.STROKE
                strokeWidth = dp(5).toFloat()
                strokeCap = android.graphics.Paint.Cap.ROUND
            }
            private val numberPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.WHITE
                textSize = dp(43).toFloat()
                textAlign = android.graphics.Paint.Align.CENTER
                typeface = android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL)
            }
            private val unitPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.rgb(157, 165, 178)
                textSize = dp(11).toFloat()
                textAlign = android.graphics.Paint.Align.CENTER
                letterSpacing = 0f
            }
            var remainingFraction: Float = 1f
                set(value) { field = value.coerceIn(0f, 1f); invalidate() }
            override fun onDraw(canvas: android.graphics.Canvas) {
                super.onDraw(canvas)
                val inset = dp(9).toFloat()
                val bounds = android.graphics.RectF(inset, inset, width - inset, height - inset)
                canvas.drawArc(bounds, 0f, 360f, false, trackPaint)
                if (remainingFraction > 0f) {
                    canvas.drawArc(bounds, -90f + 360f * (1f - remainingFraction), 360f * remainingFraction, false, progressPaint)
                }
                val seconds = kotlin.math.ceil(10f * remainingFraction).toInt().coerceAtLeast(0)
                val centerX = width / 2f
                val numberBaseline = height / 2f - (numberPaint.ascent() + numberPaint.descent()) / 2f - dp(5)
                canvas.drawText(seconds.toString(), centerX, numberBaseline, numberPaint)
                canvas.drawText(this@ProtectionService.getString(R.string.overlay_seconds_unit), centerX, numberBaseline + dp(25), unitPaint)
            }
        }
        root.countdownView = countdown

        val awake = android.widget.Button(this).apply {
            text = this@ProtectionService.getString(R.string.overlay_button)
            textSize = 16f
            isAllCaps = false
            setTextColor(android.graphics.Color.rgb(20, 23, 29))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(android.graphics.Color.rgb(232, 236, 243))
                cornerRadius = dp(16).toFloat()
            }
            minHeight = dp(54)
            elevation = dp(2).toFloat()
        }

        awake.setOnClickListener {
            awakeCheckOverlayController?.dismiss()
            if (!isProtectionDesired(this) || !screenInteractive || targetAppForeground != true || isKeyguardLockedSafely()) return@setOnClickListener
            triggered.set(false); lastActivityAt = SystemClock.elapsedRealtime(); stillSince = 0L
            unregisterMotionSensor("用户确认仍然清醒", "按设定间隔重新等待")
            val interval = DetectionIntervalPreferences.getIntervalMs(this)
            updateNotification(ProtectionNotice.AwakeConfirmed(DetectionIntervalPreferences.getMinutes(this)), forceRefresh = true)
            SleepMateLog.addStructured(
                this,
                eventId = DiagnosticEventIds.AWAKE_CONFIRMED_BY_USER,
                category = DiagnosticEventCategories.PROTECTION_EXECUTION,
                message = ""
            )
            scheduleDetection(interval, requireIdle = true)
        }

        content.addView(eyebrow, android.widget.LinearLayout.LayoutParams(-1, -2))
        content.addView(title, android.widget.LinearLayout.LayoutParams(-1, -2))
        content.addView(detail, android.widget.LinearLayout.LayoutParams(-1, -2))
        content.addView(countdown, android.widget.LinearLayout.LayoutParams(countdownSize, countdownSize).apply {
            gravity = android.view.Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(22)
        })
        content.addView(awake, android.widget.LinearLayout.LayoutParams(-1, dp(54)))
        root.addView(content, android.widget.FrameLayout.LayoutParams(
            dp(320), -2, android.view.Gravity.CENTER
        ).apply {
            leftMargin = dp(24)
            rightMargin = dp(24)
        })

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            android.graphics.PixelFormat.TRANSLUCENT
        ).apply { gravity = android.view.Gravity.CENTER }

        val overlayController = awakeCheckOverlayController
            ?: AwakeCheckOverlayController(this).also { awakeCheckOverlayController = it }
        val shown = overlayController.show(
            root = root,
            params = params,
            onProgress = { fraction -> countdown.remainingFraction = fraction },
            onTimeout = {
                onSleepConfirmed("overlay_prompt_timeout")
            },
            onFailure = { error ->
                SleepMateLog.addStructured(
                    this@ProtectionService,
                    eventId = DiagnosticEventIds.SLEEP_CONFIRMATION_OVERLAY_FAILED,
                    category = DiagnosticEventCategories.SLEEP_CONFIRMATION,
                    message = "睡眠确认提示未能保持显示：${error.javaClass.simpleName}: ${error.message}",
                    arguments = mapOf("exception_class" to error.javaClass.simpleName, "exception_message" to (error.message ?: ""))
                )
                SleepMateLog.addStructured(
                    this@ProtectionService,
                    eventId = DiagnosticEventIds.SLEEP_CONFIRMATION_OVERLAY_RETRY_SCHEDULED,
                    category = DiagnosticEventCategories.SLEEP_CONFIRMATION,
                    message = "睡眠确认提示未能保持显示；将按设定间隔重试",
                    arguments = mapOf("retry_interval_ms" to DetectionIntervalPreferences.getIntervalMs(this@ProtectionService))
                )
                unregisterMotionSensor("睡眠确认叠层显示失败", "按设定间隔重试")
                scheduleDetection(DetectionIntervalPreferences.getIntervalMs(this@ProtectionService))
            }
        )
        if (!shown) return
        SleepMateLog.addStructured(
            this,
            eventId = DiagnosticEventIds.SLEEP_CONFIRMATION_OVERLAY_WAITING,
            category = DiagnosticEventCategories.SLEEP_CONFIRMATION,
            message = "正在等待睡眠确认提示响应（最多10秒）",
            arguments = mapOf("timeout_ms" to 10_000L)
        )
        SleepMateLog.addStructured(
            this,
            eventId = DiagnosticEventIds.SLEEP_CONFIRMATION_OVERLAY_SHOWN,
            category = DiagnosticEventCategories.SLEEP_CONFIRMATION,
            message = "已显示全屏睡眠确认叠层；style=deep_graphite；timeoutMs=10000",
            arguments = mapOf("overlay_style" to "deep_graphite", "timeout_ms" to 10_000L)
        )
        unregisterMotionSensor("睡眠确认叠层已显示", "等待用户响应")
    }

    private fun dismissSleepPrompt() {
        awakeCheckOverlayController?.dismiss()
    }

    private fun launchProtectionExecution(): Boolean {
        if (protectionJob?.isActive == true) return false
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                performProtection()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A failure anywhere in the committed protection sequence must not
                // leave the service permanently latched in the triggered state.
                // This is a protection-execution failure, not new sleep evidence:
                // release the latch and resume only through the normal configured
                // detection interval when monitoring is still eligible.
                triggered.set(false)
                val failure = "${e.javaClass.simpleName}: ${e.message ?: "no message"}"
                try {
                    SleepMateLog.addStructuredCritical(
                        this@ProtectionService,
                        eventId = DiagnosticEventIds.PROTECTION_EXECUTION_UNHANDLED_FAILURE,
                        category = DiagnosticEventCategories.PROTECTION_EXECUTION,
                        message = "",
                        arguments = mapOf(
                            "exception_class" to e.javaClass.simpleName,
                            "exception_message" to e.message
                        )
                    )
                    Log.e(TAG, "保护流程发生未处理异常；将按正常检测间隔恢复", e)
                } catch (_: Exception) {
                    // Recovery must not depend on diagnostic logging succeeding.
                }
                // The completion handler performs the retry after this job is no
                // longer active, covering foreground re-entry during this failure.
            }
        }
        // Publish the job before it can run so a foreground-state callback cannot
        // clear the trigger in the small launch/assignment race. Reconcile only
        // after completion: the selected app may return while this job is still
        // active, in which case setTargetAppForeground() deliberately defers restart.
        protectionJob = job
        job.invokeOnCompletion {
            // Release focus on every terminal path, including early returns,
            // cancellation, and failures that never reach the lock attempt.

            scope.launch(Dispatchers.Main.immediate) {
                if (!postSleepReentryGate.isArmed &&
                    !triggered.get() && screenInteractive && targetAppForeground == true &&
                    isProtectionDesired(this@ProtectionService)
                ) {
                    val retryIntervalMs = DetectionIntervalPreferences.getIntervalMs(this@ProtectionService)
                    updateNotification(ProtectionNotice.WaitingForMonitoringConditions)
                    scheduleDetection(retryIntervalMs)
                }
            }
        }
        job.start()
        return true
    }

    private fun onSleepConfirmed(reason: String) {
        // Commit the overlay decision exactly once before creating a protection job.
        if (!tryAcquireSleepConfirmation(triggered)) {
            SleepMateLog.addStructured(this, eventId = DiagnosticEventIds.SLEEP_CONFIRMATION_DUPLICATE_IGNORED, category = DiagnosticEventCategories.PROTECTION_EXECUTION, message = "睡眠确认已处理；忽略重复触发 reason=$reason", arguments = mapOf("reason" to reason))
            return
        }
        SleepMateLog.addStructured(this, eventId = DiagnosticEventIds.SLEEP_CONFIRMED, category = DiagnosticEventCategories.PROTECTION_EXECUTION, message = "sleep confirmed reason=$reason", arguments = mapOf("reason" to reason))
        if (!launchProtectionExecution()) {
            // A previous execution can still be in its final completion window
            // after releasing the trigger (for example, HOME-only handling).
            // Do not leave a newly acquired trigger latched without a new job.
            triggered.compareAndSet(true, false)
            SleepMateLog.addStructured(this, eventId = DiagnosticEventIds.SLEEP_CONFIRMATION_IGNORED_EXECUTION_FINISHING, category = DiagnosticEventCategories.PROTECTION_EXECUTION, message = "保护任务仍在结束；忽略本次重复睡眠确认 reason=$reason", arguments = mapOf("reason" to reason))
        }
    }

    private suspend fun performProtection() {
        val currentJob = currentCoroutineContext()[Job]
        // The prompt timeout commits the sleep-protection sequence. Only an
        // explicit stop or cancellation of this execution may interrupt it.
        detectionJob?.cancel()
        unregisterMotionSensor("已判定睡着", "执行媒体暂停与返回桌面流程")

        // Serialize the media side effect with explicit stop. A stop that wins
        // this lock must prevent a late pause command from reaching the player.
        val mediaPauseAllowed = lifecycleRequests.withLock {
            shouldContinueProtectionExecution(
                protectionJobActive = currentJob?.isActive == true,
                stopPending = lifecycleRequests.isStopPending()
            ).also { allowed ->
                if (allowed) {
                    try {
                        pauseForegroundMediaBestEffort()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "尝试暂停媒体失败；继续执行保护流程", e)
                        SleepMateLog.addStructured(
                            this,
                            eventId = DiagnosticEventIds.MEDIA_PAUSE_ATTEMPT_FAILED,
                            category = DiagnosticEventCategories.PROTECTION_EXECUTION,
                            message = "主动暂停媒体尝试失败：${e.javaClass.simpleName}: ${e.message}；继续返回桌面和锁屏",
                            arguments = mapOf("exception_class" to e.javaClass.simpleName, "exception_message" to (e.message ?: ""), "home_and_lock_continue" to true)
                        )
                    }
                }
            }
        }
        if (!mediaPauseAllowed) {
            SleepMateLog.addStructured(
                this,
                eventId = DiagnosticEventIds.PROTECTION_EXECUTION_CANCELLED_BEFORE_MEDIA_PAUSE,
                category = DiagnosticEventCategories.PROTECTION_EXECUTION,
                message = "暂停媒体前检测到用户停止保护或执行任务已取消"
            )
            return
        }
        // Media pause is best-effort; allow the player a brief moment to react.
        // Cancellation during this wait must end the protection sequence.
        delay(MEDIA_PAUSE_SETTLE_MS)
        val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        Log.i(TAG, "返回桌面诊断：已确认睡眠；当前前台=$lastForegroundPackage；目标应用在前台=$targetAppForeground")
        SleepMateLog.addStructured(this, eventId = DiagnosticEventIds.PROTECTION_EXECUTION_STARTED, category = DiagnosticEventCategories.PROTECTION_EXECUTION, message = "确认睡眠；当前前台=$lastForegroundPackage；目标应用前台=$targetAppForeground", arguments = mapOf("last_foreground_package" to (lastForegroundPackage ?: ""), "target_app_visible" to (targetAppForeground?.toString() ?: "unknown")))

        val homeIntent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_HOME)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        val homeHandler = homeIntent.resolveActivity(packageManager)
        Log.i(TAG, "返回桌面诊断：解析到的默认桌面=$homeHandler")
        SleepMateLog.addStructured(
            this,
            eventId = DiagnosticEventIds.HOME_HANDLER_RESOLVED,
            category = DiagnosticEventCategories.PROTECTION_EXECUTION,
            message = "解析到的默认桌面=$homeHandler",
            arguments = mapOf("home_component" to (homeHandler?.flattenToString() ?: ""))
        )

        var returnedToLauncher = false
        try {
            if (homeHandler == null) {
                throw android.content.ActivityNotFoundException("No HOME activity resolved")
            }
            // HOME is best-effort only. Failure to switch apps must never prevent
            // an authorized device-admin lock after sleep has been confirmed.
            homeIntent.component = homeHandler
            val homeRequestAt = System.currentTimeMillis()
            var homeRequestElapsedAt = 0L
            val homeRequestAllowed = lifecycleRequests.withLock {
                shouldContinueProtectionExecution(
                    protectionJobActive = currentJob?.isActive == true,
                    stopPending = lifecycleRequests.isStopPending()
                ).also { allowed ->
                    if (allowed) {
                        startActivity(homeIntent)
                        homeRequestElapsedAt = SystemClock.elapsedRealtime()
                    }
                }
            }
            if (!homeRequestAllowed) {
                SleepMateLog.addStructured(
                    this,
                    eventId = DiagnosticEventIds.HOME_LAUNCH_CANCELLED_BEFORE_REQUEST,
                    category = DiagnosticEventCategories.PROTECTION_EXECUTION,
                    message = "HOME请求前检测到用户停止保护或执行任务已取消；结束本轮流程",
                    arguments = mapOf("home_launch_requested" to false)
                )
                return
            }
            Log.i(TAG, "返回桌面诊断：已调用默认桌面跳转且未发生异常")
            SleepMateLog.addStructured(this, eventId = DiagnosticEventIds.HOME_LAUNCH_REQUESTED, category = DiagnosticEventCategories.PROTECTION_EXECUTION, message = "已向默认桌面发送明确组件跳转请求；等待确认前台切换", arguments = mapOf("home_component" to homeHandler.flattenToString()))

            var attemptedConfirmationQuery = false
            for (checkAtMs in listOf(500L, 1_000L)) {
                val elapsedSinceHomeRequestMs =
                    SystemClock.elapsedRealtime() - homeRequestElapsedAt
                if (attemptedConfirmationQuery && elapsedSinceHomeRequestMs > checkAtMs) continue
                if (elapsedSinceHomeRequestMs < checkAtMs) {
                    delay(checkAtMs - elapsedSinceHomeRequestMs)
                }
                val remainingConfirmationMs =
                    HOME_CONFIRMATION_TIMEOUT_MS -
                        (SystemClock.elapsedRealtime() - homeRequestElapsedAt)
                if (remainingConfirmationMs <= 0L) break

                // The 1.5-second limit covers both mutex waiting and the UsageEvents
                // read. A slow first check must not extend the HOME/lock sequence.
                val usageQuerySucceeded = refreshForegroundState(
                    queryTimeoutMs = remainingConfirmationMs
                )
                attemptedConfirmationQuery = true
                val elapsedAfterQueryMs =
                    SystemClock.elapsedRealtime() - homeRequestElapsedAt
                val freshLauncherEvent = lastForegroundEventTimestamp > homeRequestAt
                val latestResumedPackage = latestResumedActivityKey?.substringBefore('\u0000')
                returnedToLauncher = isHomeLauncherConfirmed(
                    usageQuerySucceeded = usageQuerySucceeded,
                    freshResumedEvent = freshLauncherEvent,
                    latestResumedPackage = latestResumedPackage,
                    homePackage = homeHandler.packageName
                )
                val message = "发出HOME请求后${elapsedAfterQueryMs}毫秒（计划检查点=${checkAtMs}毫秒）：识别的可见应用=$lastForegroundPackage；最新恢复页面=${latestResumedPackage ?: "无"}；默认桌面=${homeHandler.packageName}；UsageStats查询成功=$usageQuerySucceeded；HOME请求后新恢复事件=$freshLauncherEvent；已回桌面=$returnedToLauncher；屏幕亮起=$screenInteractive"
                Log.i(TAG, "返回桌面诊断：$message")
                SleepMateLog.addStructured(
                    this,
                    eventId = DiagnosticEventIds.HOME_CONFIRMATION_CHECK,
                    category = DiagnosticEventCategories.PROTECTION_EXECUTION,
                    message = message,
                    arguments = mapOf(
                        "elapsed_since_home_request_ms" to elapsedAfterQueryMs,
                        "scheduled_checkpoint_ms" to checkAtMs,
                        "visible_package" to (lastForegroundPackage ?: ""),
                        "latest_resumed_package" to (latestResumedPackage ?: ""),
                        "home_package" to homeHandler.packageName,
                        "usage_query_succeeded" to usageQuerySucceeded,
                        "fresh_resumed_event" to freshLauncherEvent,
                        "home_confirmed" to returnedToLauncher,
                        "screen_interactive" to screenInteractive
                    )
                )
                if (returnedToLauncher) break
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "返回桌面诊断：返回桌面尝试失败；仍将检查锁屏条件", e)
            SleepMateLog.addStructured(this, eventId = DiagnosticEventIds.HOME_LAUNCH_FAILED, category = DiagnosticEventCategories.PROTECTION_EXECUTION, message = "返回桌面尝试失败：${e.javaClass.simpleName}: ${e.message}；继续检查锁屏条件", arguments = mapOf("exception_class" to e.javaClass.simpleName, "exception_message" to (e.message ?: ""), "lock_check_continues" to true))
        }

        if (!returnedToLauncher) {
            SleepMateLog.addStructured(
                this,
                eventId = DiagnosticEventIds.HOME_NOT_CONFIRMED_LOCK_CHECK_CONTINUES,
                category = DiagnosticEventCategories.PROTECTION_EXECUTION,
                message = "未确认返回桌面；仍按设计继续执行自动锁屏",
                arguments = mapOf("home_confirmed" to false, "lock_check_continues" to true)
            )
        } else {
            SleepMateLog.addStructured(
                this,
                eventId = DiagnosticEventIds.HOME_CONFIRMED,
                category = DiagnosticEventCategories.PROTECTION_EXECUTION,
                message = "已确认返回桌面",
                arguments = mapOf("home_confirmed" to true)
            )
        }

        try {
            // Check the one permission required for locking at the moment we lock.
            // User stop and job cancellation are serialized with this call.
            val lockRequested = lifecycleRequests.withLock {
                shouldExecuteDeviceAdminLock(
                    protectionJobActive = currentJob?.isActive == true,
                    stopPending = lifecycleRequests.isStopPending(),
                    adminActive = dpm.isAdminActive(
                        ComponentName(this, SleepGuardAdminReceiver::class.java)
                    )
                ).also { allowed ->
                    if (allowed) {
                        dpm.lockNow()
                    }
                }
            }
            if (!lockRequested) {
                if (currentJob?.isActive != true || lifecycleRequests.isStopPending()) {
                    SleepMateLog.addStructured(
                        this,
                        eventId = DiagnosticEventIds.DEVICE_LOCK_CANCELLED_BEFORE_REQUEST,
                        category = DiagnosticEventCategories.PROTECTION_EXECUTION,
                        message = "最终锁屏前检测到用户停止保护或执行任务已取消；结束本轮流程",
                        arguments = mapOf("lock_now_invoked" to false)
                    )
                    return
                }
                triggered.set(false)
                postSleepReentryGate.arm(MediaAppPreferences.getSelectedPackages(this))
                updateNotification(ProtectionNotice.AwaitingForegroundReentry, forceRefresh = true)
                SleepMateLog.addStructured(
                    this,
                    eventId = DiagnosticEventIds.DEVICE_LOCK_NOT_REQUESTED,
                    category = DiagnosticEventCategories.PROTECTION_EXECUTION,
                    message = "HOME-only睡眠处理：未能执行设备管理员锁屏；屏幕仍亮，门闩保持检测暂停，等待所选应用离开可见范围或从假1变为真1",
                    arguments = mapOf("lock_request_allowed" to false, "screen_interactive" to screenInteractive, "reentry_gate_armed" to true)
                )
                return
            }
            SleepMateLog.addStructured(this, eventId = DiagnosticEventIds.DEVICE_LOCK_REQUESTED, category = DiagnosticEventCategories.PROTECTION_EXECUTION, message = "设备管理员锁屏请求已调用", arguments = mapOf("lock_now_invoked" to true))
            triggered.set(false)
        } catch (e: Exception) {
            Log.e(TAG, "返回桌面诊断：设备管理员锁屏失败", e)
            SleepMateLog.addStructured(this, eventId = DiagnosticEventIds.DEVICE_LOCK_FAILED, category = DiagnosticEventCategories.PROTECTION_EXECUTION, message = "HOME-only睡眠处理：设备管理员锁屏调用失败：${e.javaClass.simpleName}: ${e.message}；保持检测暂停，等待所选应用离开可见范围或从假1变为真1", arguments = mapOf("exception_class" to e.javaClass.simpleName, "exception_message" to (e.message ?: ""), "reentry_gate_armed" to true))
            triggered.set(false)
            postSleepReentryGate.arm(MediaAppPreferences.getSelectedPackages(this))
            updateNotification(ProtectionNotice.AwaitingForegroundReentry, forceRefresh = true)
        }
    }

    private fun pauseForegroundMediaBestEffort() {
        try {
            val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))
            audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE))
            SleepMateLog.addStructured(
                this,
                eventId = DiagnosticEventIds.MEDIA_PAUSE_KEY_DISPATCHED,
                category = DiagnosticEventCategories.PROTECTION_EXECUTION,
                message = "已向Android系统分发MEDIA_PAUSE按键DOWN/UP；是否暂停由系统选中的媒体会话决定",
                arguments = mapOf("media_pause_key_down_dispatched" to true, "media_pause_key_up_dispatched" to true, "playback_pause_confirmed" to false)
            )
        } catch (error: Exception) {
            SleepMateLog.addStructured(
                this,
                eventId = DiagnosticEventIds.MEDIA_PAUSE_DISPATCH_FAILED,
                category = DiagnosticEventCategories.PROTECTION_EXECUTION,
                message = "AudioManager媒体暂停请求失败：${error.javaClass.simpleName}: ${error.message ?: "no message"}",
                arguments = mapOf("exception_class" to error.javaClass.simpleName, "exception_message" to (error.message ?: ""))
            )
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        if (!sensorRegistered || sensor?.type != Sensor.TYPE_ACCELEROMETER) return
        val reliable = isMotionSensorAccuracyReliable(accuracy)
        if (motionSensorAccuracyReliable == reliable) return

        // An unreliable accelerometer report is not evidence of stillness. Drop
        // the current continuity interval and require a fresh valid sample after
        // accuracy recovers; the existing sample timeout handles prolonged failure.
        motionSensorAccuracyReliable = reliable
        stillSince = 0L
        lastSensorEventAtElapsedMs = 0L
        motionReference = null
        SleepMateLog.addStructured(
            this,
            eventId = DiagnosticEventIds.MOTION_SENSOR_ACCURACY_CHANGED,
            category = DiagnosticEventCategories.MOTION_SENSOR,
            message = "motion sensor accuracy changed reliable=$reliable status=$accuracy; stillness continuity reset",
            arguments = mapOf(
                "reliable" to reliable,
                "accuracy_status" to accuracy,
                "stillness_continuity_reset" to true
            )
        )
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val protectionDesired = isProtectionDesired(this)
        val serviceRunning = running.value
        SleepMateLog.addStructuredCritical(
            this,
            eventId = DiagnosticEventIds.SERVICE_TASK_REMOVED,
            category = DiagnosticEventCategories.LIFECYCLE,
            message = "",
            arguments = mapOf(
                "instance_id" to System.identityHashCode(this),
                "pid" to Process.myPid(),
                "action" to lastStartAction,
                "start_id" to lastStartId,
                "protection_desired" to protectionDesired,
                "running" to serviceRunning,
                "monitor_active" to foregroundMonitor.isActive,
                "screen_interactive" to screenInteractive,
                "target_app_visible" to targetAppForeground,
                "last_foreground_package" to lastForegroundPackage,
                "root_action" to rootIntent?.action
            )
        )
        if (protectionDesired && serviceRunning && screenInteractive) {
            reconcileForegroundMonitor("最近任务移除")
        }
        if (shouldRequestTaskRemovalRecovery(protectionDesired, serviceRunning)) {
            try {
                // Task removal can be followed by immediate teardown of a bind-created
                // instance. Submit a real start request here instead of relying only
                // on that instance's delayed onCreate fallback.
                requestServiceStart(this, ACTION_RECOVER)
                SleepMateLog.addStructuredCritical(
                    this,
                    eventId = DiagnosticEventIds.SERVICE_TASK_REMOVAL_RECOVERY_REQUESTED,
                    category = DiagnosticEventCategories.LIFECYCLE,
                    message = "",
                    arguments = mapOf(
                        "instance_id" to System.identityHashCode(this),
                        "pid" to Process.myPid(),
                        "action" to ACTION_RECOVER
                    )
                )
            } catch (error: Exception) {
                SleepMateLog.addStructuredCritical(
                    this,
                    eventId = DiagnosticEventIds.SERVICE_TASK_REMOVAL_RECOVERY_FAILED,
                    category = DiagnosticEventCategories.LIFECYCLE,
                    message = "",
                    arguments = mapOf(
                        "instance_id" to System.identityHashCode(this),
                        "exception_class" to error.javaClass.simpleName,
                        "exception_message" to error.message
                    )
                )
                // If Android rejects the background FGS start, keep a normal
                // recovery notice visible instead of silently losing all status.
                notifyRecoveryRequired(this, ProtectionNotice.RecoveryReason.SYSTEM_REJECTED_START)
                Log.e(TAG, "Unable to restart protection after task removal", error)
            }
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        if (activeInstance === this) activeInstance = null
        val serviceLifetimeMs = SystemClock.elapsedRealtime() - serviceCreatedAtElapsed
        try {
            SleepMateLog.addStructuredCritical(
                this,
                eventId = DiagnosticEventIds.SERVICE_INSTANCE_DESTROYED,
                category = DiagnosticEventCategories.LIFECYCLE,
                message = "保护服务 onDestroy；instance=${System.identityHashCode(this)}；pid=${Process.myPid()}；服务实例存活=$serviceLifetimeMs毫秒；lastStartAction=$lastStartAction；lastStartId=$lastStartId；期望保持开启=${isProtectionDesired(this)}；监测循环活动=${foregroundMonitor.isActive}；说明=onDestroy本身无法区分系统回收、用户停止或其他销毁原因",
                arguments = mapOf(
                    "instance_id" to System.identityHashCode(this),
                    "pid" to Process.myPid(),
                    "lifetime_ms" to serviceLifetimeMs,
                    "last_start_action" to (lastStartAction.takeUnless { it == "系统重建（intent=null）" } ?: "system_recreation"),
                    "last_start_id" to lastStartId,
                    "protection_desired" to isProtectionDesired(this),
                    "monitor_active" to foregroundMonitor.isActive,
                    "destroy_reason_known" to false
                )
            )
        } catch (_: Exception) {
            // Teardown must proceed even if critical diagnostics cannot be persisted.
        }
        running.value = false
        // Every service job is a child of this scope; cancel them in one place.
        scope.cancel()
        dismissSleepPrompt()
        unregisterMotionSensor("保护服务销毁", "服务停止")
        if (sensorRegistered) {
            // One bounded retry for a transient platform unregister failure.
            unregisterMotionSensor("保护服务销毁（二次清理）", "服务停止")
        }
        if (screenReceiverRegistered) {
            try {
                unregisterReceiver(screenReceiver)
            } catch (_: IllegalArgumentException) {
                // The receiver may already have been unregistered during teardown.
            } finally {
                screenReceiverRegistered = false
            }
        }
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        ProtectionNotificationPublisher.createChannel(this, PROTECTION_NOTIFICATION_CHANNEL_ID)
    }

    private fun updateNotification(notice: ProtectionNotice, forceRefresh: Boolean = false) {
        val message = ProtectionNoticeText.render(this, notice)
        if (!forceRefresh && lastProtectionNoticeText == message) return
        val instance = System.identityHashCode(this)
        val updateStartedAt = SystemClock.elapsedRealtime()
        Log.i(TAG, "通知更新阶段=入口；instance=$instance；pid=${Process.myPid()}；内容=$message")
        SleepMateLog.addStructured(
            this,
            eventId = DiagnosticEventIds.NOTIFICATION_REFRESH_REQUESTED,
            category = DiagnosticEventCategories.NOTIFICATION,
            message = "",
            arguments = mapOf(
                "instance_id" to instance,
                "pid" to Process.myPid(),
                "notice_text" to message
            )
        )
        Log.i(
            TAG,
            "通知更新阶段=日志入队完成；instance=$instance；耗时=${SystemClock.elapsedRealtime() - updateStartedAt}ms"
        )
        try {
            ProtectionNotificationPublisher.publish(this, message, PROTECTION_NOTIFICATION_CHANNEL_ID, NOTIFICATION_ID)
            Log.i(
                TAG,
                "通知更新阶段=发布函数返回；instance=$instance；总耗时=${SystemClock.elapsedRealtime() - updateStartedAt}ms"
            )
            lastProtectionNoticeText = message
            SleepMateLog.addStructured(
                this,
                eventId = DiagnosticEventIds.NOTIFICATION_UPDATE_SUBMITTED,
                category = DiagnosticEventCategories.NOTIFICATION,
                message = "",
                arguments = mapOf("instance_id" to instance, "notice_text" to message)
            )
        } catch (e: SecurityException) {
            SleepMateLog.addStructured(
                this,
                eventId = DiagnosticEventIds.NOTIFICATION_UPDATE_FAILED,
                category = DiagnosticEventCategories.NOTIFICATION,
                message = "",
                arguments = mapOf(
                    "instance_id" to instance,
                    "exception_class" to e.javaClass.simpleName,
                    "exception_message" to e.message
                )
            )
            Log.e(TAG, "通知更新被系统拒绝", e)
        } catch (e: Exception) {
            SleepMateLog.addStructured(
                this,
                eventId = DiagnosticEventIds.NOTIFICATION_UPDATE_FAILED,
                category = DiagnosticEventCategories.NOTIFICATION,
                message = "",
                arguments = mapOf(
                    "instance_id" to instance,
                    "exception_class" to e.javaClass.simpleName,
                    "exception_message" to e.message
                )
            )
            Log.e(TAG, "通知更新失败", e)
        }
    }

    companion object {
        val running = MutableStateFlow(false)
        val protectionDesired = MutableStateFlow<Boolean?>(null)
        // Shared lifecycle request state is isolated in a pure Kotlin coordinator
        // so production transitions and JVM tests exercise the same implementation.
        private val lifecycleRequests = ProtectionLifecycleRequestCoordinator()
        @Volatile private var activeInstance: ProtectionService? = null
        private const val PREFERENCES_NAME = "sleepmate_protection_state"
        private const val KEY_PROTECTION_DESIRED = "protection_enabled"
        private const val EXTRA_START_REQUEST_ID = "protection_start_request_id"

        internal fun isProtectionDesired(context: Context): Boolean {
            return try {
                context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
                    .getBoolean(KEY_PROTECTION_DESIRED, false)
            } catch (error: Exception) {
                Log.e(TAG, "Unable to read persisted protection state; refusing automatic start", error)
                false
            }
        }

        private fun setProtectionDesired(context: Context, enabled: Boolean) {
            protectionDesired.value = enabled
            val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            val writer = ProtectionDesiredStateWriter(
                object : ProtectionDesiredStatePreferences {
                    override fun contains(key: String): Boolean = preferences.contains(key)

                    override fun getBoolean(key: String, defaultValue: Boolean): Boolean =
                        preferences.getBoolean(key, defaultValue)

                    override fun commitBoolean(key: String, value: Boolean): Boolean =
                        preferences.edit().putBoolean(key, value).commit()

                    override fun restoreBoolean(
                        key: String,
                        hadStoredValue: Boolean,
                        previousValue: Boolean
                    ) {
                        val rollback = preferences.edit()
                        if (hadStoredValue) {
                            rollback.putBoolean(key, previousValue)
                        } else {
                            rollback.remove(key)
                        }
                        // apply() restores the in-memory value immediately even if
                        // the underlying storage remains unavailable.
                        rollback.apply()
                    }
                },
                KEY_PROTECTION_DESIRED
            )
            writer.setDesired(enabled) { error ->
                Log.w(TAG, "Stored protection state is invalid; rollback baseline defaults to disabled", error)
            }
        }

        const val ACTION_START = "com.sleepmate.app.START"
        const val ACTION_RECOVER = "com.sleepmate.app.RECOVER"
        const val ACTION_SELECTION_CHANGED = "com.sleepmate.app.SELECTION_CHANGED"

        // Selection is persisted before ACTION_SELECTION_CHANGED is delivered.
        // Reject an in-flight UsageEvents read that captured the previous targets.
        fun invalidateForegroundRefreshForSelectionChange() {
            activeInstance?.foregroundRefreshGeneration?.incrementAndGet()
        }
        private const val ACTIVE_FOREGROUND_POLL_MS = 2500L
        private const val IDLE_FOREGROUND_POLL_MS = 4500L
        private const val MOTION_SENSOR_SAMPLING_PERIOD_US = 300_000
        private const val MOTION_SENSOR_MAX_REPORT_LATENCY_US = 0
        private const val PHONE_STILL_REQUIRED_MS = 8000L
        private const val INITIAL_USAGE_EVENT_HISTORY_WINDOW_MS = 60 * 60 * 1000L
        private const val INITIAL_USAGE_RECOVERY_RETRY_MS = 15_000L
        private const val USAGE_EVENT_OVERLAP_MS = 5_000L
        const val MONITOR_HEARTBEAT_LOG_INTERVAL_MS = 5 * 60_000L
        private const val SENSOR_INITIAL_SAMPLE_TIMEOUT_MS = 10_000L
        private const val SENSOR_EVENT_STALE_TIMEOUT_MS = 5_000L
        private const val INVALID_SENSOR_SAMPLE_LOG_INTERVAL_MS = 5_000L
        private const val MEDIA_PAUSE_SETTLE_MS = 250L
        private const val MOVEMENT_THRESHOLD = 1.0f
        // A 1.5 m/s² gravity-vector change is approximately a 9° device rotation.
        private const val ORIENTATION_MOVEMENT_THRESHOLD = 1.5f
        private const val TAG = "SleepMate"
        // Keep the existing channel ID so Android retains user-controlled notification settings.
        const val PROTECTION_NOTIFICATION_CHANNEL_ID = "sleepguard_protection"
        private const val USAGE_EVENTS_QUERY_TIMEOUT_MS = 8_000L
        private const val USAGE_EVENTS_QUERY_RETURN_MARGIN_MS = 100L
        private const val USAGE_EVENT_LOG_SAMPLE_LIMIT = 10
        private const val HOME_CONFIRMATION_TIMEOUT_MS = 1_500L
        private const val USAGE_EVENTS_STUCK_RECOVERY_MS = 30_000L
        private const val NOTIFICATION_ID = 1001

        private fun requestServiceStart(
            context: Context,
            action: String,
            explicitRestartAfterStop: Boolean = false
        ) {
            lifecycleRequests.withLock {
                if (lifecycleRequests.shouldSkipStart(
                        running = running.value,
                        explicitRestartAfterStop = explicitRestartAfterStop
                    )
                ) return@withLock
                val requestId = lifecycleRequests.tryMarkPending() ?: return@withLock
                val intent = Intent(context, ProtectionService::class.java)
                    .setAction(action)
                    .putExtra(EXTRA_START_REQUEST_ID, requestId)
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
                    else context.startService(intent)
                } catch (e: Exception) {
                    lifecycleRequests.clearDelivered(requestId)
                    throw e
                }
            }
        }

        // User-initiated start: persist the user's intent before starting protection.
        fun start(context: Context) {
            lifecycleRequests.withLock {
                // stopService() is asynchronous. If the user immediately starts
                // again, the old instance may still report running=true even though
                // its destruction is already queued. Preserve that transition so
                // the explicit new start is not deduplicated against the dying one.
                val restartingAfterStop = lifecycleRequests.isStopPending()
                setProtectionDesired(context, true)
                lifecycleRequests.beginExplicitStart()
                requestServiceStart(
                    context,
                    ACTION_START,
                    explicitRestartAfterStop = restartingAfterStop
                )
            }
        }

        /**
         * Publishes a recovery notice only while protection is still desired and
         * no foreground service owns the persistent notification.
         */
        internal fun notifyRecoveryRequired(context: Context, reason: ProtectionNotice.RecoveryReason) {
            val message = ProtectionNoticeText.render(context, ProtectionNotice.RecoveryRequired(reason))
            // Serialize the final state check and notification replacement with
            // startForeground() and explicit stop. A delayed recovery notice must
            // never overwrite a newly promoted foreground-service notification.
            lifecycleRequests.withLock {
                if (!lifecycleRequests.shouldRestore(isProtectionDesired(context)) || running.value) {
                    return@withLock
                }
                SleepMateLog.addStructured(
                    context,
                    eventId = DiagnosticEventIds.RECOVERY_NOTICE_REQUESTED,
                    category = DiagnosticEventCategories.NOTIFICATION,
                    message = "",
                    arguments = mapOf("notice_text" to message)
                )
                try {
                    ProtectionNotificationPublisher.publish(context, message, PROTECTION_NOTIFICATION_CHANNEL_ID, NOTIFICATION_ID)
                    SleepMateLog.addStructured(
                        context,
                        eventId = DiagnosticEventIds.RECOVERY_NOTICE_SUBMITTED,
                        category = DiagnosticEventCategories.NOTIFICATION,
                        message = "",
                        arguments = mapOf("notice_text" to message)
                    )
                } catch (error: Exception) {
                    SleepMateLog.addStructured(
                        context,
                        eventId = DiagnosticEventIds.RECOVERY_NOTICE_FAILED,
                        category = DiagnosticEventCategories.NOTIFICATION,
                        message = "",
                        arguments = mapOf(
                            "notice_text" to message,
                            "exception_class" to error.javaClass.simpleName,
                            "exception_message" to error.message
                        )
                    )
                    Log.w(TAG, "Unable to publish protection recovery notification", error)
                }
            }
        }
        // Recovery never changes the saved preference; it only reconciles a missing service.
        fun restoreIfEnabled(context: Context) {
            lifecycleRequests.withLock {
                // A failed persistence write must not let Activity recreation undo
                // an explicit stop request in the still-running process.
                if (!lifecycleRequests.shouldRestore(isProtectionDesired(context))) return@withLock
                // A foreground Service does not prove that its monitor coroutine
                // is still active. Reconcile the monitor without promoting the Service
                // again; otherwise request a normal Service recovery.
                if (running.value) {
                    activeInstance?.reconcileForegroundMonitor(
                        reason = "重新打开应用",
                        restartIfActive = false
                    )
                } else {
                    requestServiceStart(context, ACTION_RECOVER)
                }
            }
        }

        fun stop(context: Context): Boolean {
            return lifecycleRequests.withLock {
                lifecycleRequests.markStopPending()
                var desiredStatePersisted = true
                try {
                    setProtectionDesired(context, false)
                } catch (error: Exception) {
                    desiredStatePersisted = false
                    Log.e(TAG, "Unable to persist protection-disabled state; stopping the current service anyway", error)
                } finally {
                    lifecycleRequests.clear()
                    // Remove the confirmation overlay immediately on an explicit stop.
                    // onDestroy() keeps the same cleanup as a lifecycle fallback.
                    activeInstance?.dismissSleepPrompt()
                    try {
                        context.stopService(Intent(context, ProtectionService::class.java))
                    } catch (error: Exception) {
                        lifecycleRequests.clearStopPending()
                        Log.e(TAG, "Unable to stop protection service", error)
                        throw error
                    }
                    // Clear the recovery notice after stopping the service.
                    if (!running.value) {
                        try {
                            context.getSystemService(NotificationManager::class.java)
                                .cancel(NOTIFICATION_ID)
                        } catch (error: Exception) {
                            // Notification cleanup must not turn a successful stop into
                            // a reported service-stop failure.
                            Log.w(TAG, "Unable to clear protection notification after stop", error)
                        }
                    }
                }
                desiredStatePersisted
            }
        }
    }
}

// Small predicates used only by ProtectionService stay beside their call sites.
// They remain internal so JVM tests can verify the exact safety conditions.
internal fun isMotionSensorRegistrationUsable(
    sensorRegistered: Boolean,
    registrationAtElapsedMs: Long
): Boolean = sensorRegistered && registrationAtElapsedMs > 0L

internal fun isMotionSensorAccuracyReliable(accuracy: Int): Boolean =
    accuracy in SensorManager.SENSOR_STATUS_ACCURACY_LOW..SensorManager.SENSOR_STATUS_ACCURACY_HIGH

internal fun isFreshMotionSensorSample(
    sampleAtElapsedMs: Long,
    nowElapsedMs: Long,
    registrationAtElapsedMs: Long,
    staleTimeoutMs: Long
): Boolean = sampleAtElapsedMs >= registrationAtElapsedMs &&
    sampleAtElapsedMs > 0L &&
    nowElapsedMs >= sampleAtElapsedMs &&
    nowElapsedMs - sampleAtElapsedMs <= staleTimeoutMs

internal fun shouldResetStillnessForStaleSample(
    previousSampleAtElapsedMs: Long,
    currentSampleAtElapsedMs: Long,
    staleTimeoutMs: Long
): Boolean = previousSampleAtElapsedMs > 0L &&
    currentSampleAtElapsedMs - previousSampleAtElapsedMs > staleTimeoutMs

internal fun shouldContinueProtectionExecution(
    protectionJobActive: Boolean,
    stopPending: Boolean
): Boolean = protectionJobActive && !stopPending

internal fun shouldExecuteDeviceAdminLock(
    protectionJobActive: Boolean,
    stopPending: Boolean,
    adminActive: Boolean
): Boolean = shouldContinueProtectionExecution(
    protectionJobActive = protectionJobActive,
    stopPending = stopPending
) && adminActive
internal fun tryAcquireSleepConfirmation(triggered: AtomicBoolean): Boolean =
    triggered.compareAndSet(false, true)
internal fun isHomeLauncherConfirmed(
    usageQuerySucceeded: Boolean,
    freshResumedEvent: Boolean,
    latestResumedPackage: String?,
    homePackage: String
): Boolean = usageQuerySucceeded && freshResumedEvent && latestResumedPackage == homePackage
