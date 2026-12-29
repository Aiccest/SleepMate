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
import android.os.IBinder
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.os.Process
import android.media.AudioManager
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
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
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.TotalCaptureResult
import android.graphics.Bitmap
import android.graphics.Matrix
import android.view.Surface
import androidx.camera.core.CameraState
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraSelector
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Observer
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class ProtectionService : LifecycleService(), SensorEventListener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var sensorManager: SensorManager
    private val cameraExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private fun shouldCollectVerboseCameraDiagnostics(): Boolean =
        SleepMateLog.isLoggingEnabled(this) && SleepMateLog.isVerboseRuntimeDiagnosticsEnabled(this)
    private val detectorLock = Any()
    private val detectorSessions = DetectorSessionPool<SharedMlKitDetectionCore>(maxSessions = 2)
    private var detectorClosing = false
    private val inFlightDetectorTasks = AtomicInteger(0)
    @Volatile private var maxInFlightDetectorTasksInWindow = 0
    @Volatile private var totalRecoveryAttemptsInWindow = 0L
    @Volatile private var recoveryFramesInWindow = 0
    @Volatile private var totalMlKitNanosInWindow = 0L
    @Volatile private var activeImageAnalysis: ImageAnalysis? = null
    @Volatile private var activeCameraProvider: ProcessCameraProvider? = null
    @Volatile private var activeExposureController: CameraExposureController? = null
    @Volatile private var firstSuccessfulFrameArrivalElapsedMs = 0L
    @Volatile private var firstAcceptedFaceResultElapsedMs = 0L
    @Volatile private var firstMlKitResultCompletedAtElapsedMs = 0L
    @Volatile private var lastSuccessfulFrameArrivalElapsedMs = 0L
    @Volatile private var maxSuccessfulFrameGapMs = 0L
    @Volatile private var awakeConfirmedInWindow = false
    @Volatile private var lastTargetEvidenceGenerationInWindow: Long? = null
    @Volatile private var awakeEvidenceReliableFramesInWindow = 0
    @Volatile private var awakeEvidenceUnknownFramesInWindow = 0
    @Volatile private var awakeEvidenceOpenFramesInWindow = 0
    @Volatile private var awakeEvidenceClosedFramesInWindow = 0
    @Volatile private var sleepCandidateInWindow = false
    @Volatile private var firstAwakeEvidenceFrameAtElapsedMs = 0L
    @Volatile private var lastAwakeEvidenceFrameAtElapsedMs = 0L
    @Volatile private var faceMissingFramesInWindow = 0
    @Volatile private var consecutiveNoFaceFramesInWindow = 0
    @Volatile private var lowLightEnhancementUsedInWindow = false
    @Volatile private var validationRejectedFramesInWindow = 0
    @Volatile private var faceCandidatesInWindow = 0
    @Volatile private var rejectedInvalidFrameDimensionsInWindow = 0
    @Volatile private var rejectedInvalidFaceBoundsInWindow = 0
    @Volatile private var rejectedFaceBoundsOutsideImageInWindow = 0
    @Volatile private var rejectedFaceBoundsExceedImageInWindow = 0
    @Volatile private var rejectedFaceTooSmallInWindow = 0
    @Volatile private var reliableEyeFramesInWindow = 0
    @Volatile private var unknownEyeFramesInWindow = 0
    @Volatile private var unknownNoFaceFramesInWindow = 0
    @Volatile private var unknownFaceRejectedFramesInWindow = 0
    @Volatile private var unknownNoUniqueTargetFramesInWindow = 0
    @Volatile private var unknownEyeProbabilityInvalidFramesInWindow = 0
    @Volatile private var unknownOtherFramesInWindow = 0
    @Volatile private var unknownDiagnosticSamplesInWindow = 0
    @Volatile private var bothEyesOpenFramesInWindow = 0
    @Volatile private var closedEyeFramesInWindow = 0
    private val cameraInputDiagnosticFramesLoggedInWindow = AtomicInteger(0)
    private val cameraInputNullFrameLoggedInWindow = AtomicBoolean(false)
    private val mlKitResultDiagnosticSamplesInWindow = AtomicInteger(0)
    @Volatile private var eyeDiagnosticSamplesInWindow = 0
    @Volatile private var lastLeftEyeProbabilityInWindow: Float? = null
    @Volatile private var lastRightEyeProbabilityInWindow: Float? = null
    internal data class ExperimentFaceSnapshot(
        val left: Float, val top: Float, val right: Float, val bottom: Float,
        val rightEyeX: Float?, val rightEyeY: Float?, val leftEyeX: Float?, val leftEyeY: Float?
    )
    internal data class ExperimentRecognitionSnapshot(
        val frameWidth: Int, val frameHeight: Int, val faces: List<ExperimentFaceSnapshot>,
        val targetIndex: Int?, val diagnosticItems: List<Pair<String, String>>, val frameBitmap: Bitmap
    )
    private data class CameraWindowResult(val analysisWindowValid: Boolean, val awakeConfirmed: Boolean, val sleepCandidate: Boolean)
    private data class CameraFrameAdmission(
        val dropReason: String?, val detector: SharedMlKitDetectionCore?, val frameEntryCount: Int,
        val detectorLease: DetectorSessionPool.Lease<SharedMlKitDetectionCore>? = null,
        val staleCallbackCount: Long? = null, val activeWindowId: Long? = null,
        val frameArrivalElapsedMs: Long = 0L, val orientationAdmissionGeneration: Long? = null,
        val eyeEvidenceEpoch: Long = 0L
    )
    @Volatile private var cameraTaskDrainTimedOutInWindow = false
    internal val experimentRecognition = MutableStateFlow<ExperimentRecognitionSnapshot?>(null)
    internal val experimentCameraStatus = MutableStateFlow("未连接")
    @Volatile private var experimentLifecycleOwner: LifecycleOwner? = null
    @Volatile private var lastExperimentBitmapCaptureAtElapsedMs = 0L
    private val cameraWindowStateLock = Any()
    private var motionDiagnosticWindowStartedAtElapsedMs = 0L
    private var motionDiagnosticSampleCount = 0
    private var motionDiagnosticMotionSampleCount = 0
    private var motionDiagnosticStillSampleCount = 0
    private var motionDiagnosticStateTransitionCount = 0
    private var lastMotionDiagnosticClassification: Boolean? = null
    @Volatile private var analyzedFrameCount = 0
    @Volatile private var analyzeFrameEntryCountInWindow = 0
    private val staleAnalyzerCallbackCount = AtomicLong(0L)
    @Volatile private var triggeredDropCountInWindow = 0
    @Volatile private var screenOffDropCountInWindow = 0
    @Volatile private var targetForegroundDropCountInWindow = 0
    @Volatile private var detectorUnavailableCountInWindow = 0
    @Volatile private var orientationResetDropCountInWindow = 0
    @Volatile private var detectorBusyDropCountInWindow = 0
    @Volatile private var imageNullCountInWindow = 0
    @Volatile private var mlKitSubmittedCountInWindow = 0
    @Volatile private var mlKitSuccessCountInWindow = 0
    @Volatile private var mlKitFailureCountInWindow = 0
    @Volatile private var mlKitCompleteCountInWindow = 0
    @Volatile private var framesWithFaceInWindow = 0
    private var cameraJob: Job? = null
    private var sleepPromptJob: Job? = null
    private var sleepPromptView: android.view.View? = null
    private var experimentCameraJob: Job? = null
    private val cameraMutex = Mutex()
    @Volatile private var cameraWindowId = 0L
    private var cameraWindowAcceptingFrames = false
    private var eyeEvidenceEpochInWindow = 0L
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
    // Distinguishes screen-on recovery from a brand-new protection startup.
    @Volatile private var screenOnForegroundRecoveryPending = false
    // lockNow() returning is only a request; SCREEN_OFF confirms the device actually locked.
    @Volatile private var pendingDeviceLockConfirmation = false
    private var pendingDeviceLockConfirmationJob: Job? = null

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
                message = "",
                arguments = mapOf(
                    "exception_class" to error.javaClass.simpleName,
                    "exception_message" to (error.message ?: "")
                )
            )
            // An unexpected query/reducer failure means the cached foreground
            // package is no longer authoritative. Never keep sensor work
            // running on the basis of that stale snapshot.
            markForegroundStateUnknown(
                reason = "monitor_loop_failed",
                notificationReason = ProtectionNotice.ForegroundUnknownReason.RETRYING
            )
        },
        targetAppForeground = { targetAppForeground },
        onHeartbeat = {
            SleepMateLog.addStructured(
                this,
                eventId = DiagnosticEventIds.FOREGROUND_MONITOR_HEARTBEAT,
                category = DiagnosticEventCategories.FOREGROUND_MONITOR,
                message = "",
                arguments = mapOf(
                    "instance_id" to System.identityHashCode(this),
                    "process_id" to Process.myPid(),
                    "screen_interactive" to screenInteractive,
                    "foreground_state_confirmed" to (targetAppForeground != null),
                    "target_app_visible" to targetAppForeground,
                    "last_foreground_package" to (lastForegroundPackage ?: "")
                )
            )
        },
        onStarted = {
            SleepMateLog.addStructured(
                this,
                eventId = DiagnosticEventIds.FOREGROUND_MONITOR_STARTED,
                category = DiagnosticEventCategories.FOREGROUND_MONITOR,
                message = "",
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
                message = "",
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
                    val lockConfirmedByScreenOff = pendingDeviceLockConfirmation &&
                        isDeviceLockConfirmedNow() == true
                    if (lockConfirmedByScreenOff) {
                        pendingDeviceLockConfirmation = false
                        pendingDeviceLockConfirmationJob?.cancel()
                        pendingDeviceLockConfirmationJob = null
                    }
                    SleepMateLog.addStructured(
                        this@ProtectionService,
                        eventId = DiagnosticEventIds.SCREEN_TURNED_OFF,
                        category = DiagnosticEventCategories.SCREEN_STATE,
                        message = "",
                        arguments = mapOf("screen_interactive" to false, "device_lock_confirmed_by_screen_off" to lockConfirmedByScreenOff)
                    )
                    foregroundRefreshGeneration.incrementAndGet()
                    screenInteractive = false
                    screenOnForegroundRecoveryPending = false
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
                    cameraJob?.cancel()
                    cancelExperimentCamera(getString(R.string.diag_value_experiment_cancel_screen_off))
                    experimentRecognition.value = null
                    experimentCameraStatus.value = "摄像头已暂停"
                    synchronized(cameraWindowStateLock) { cameraWindowAcceptingFrames = false; cameraWindowId++ }
                    dismissSleepPrompt()
                    stillSince = 0L
                    unregisterMotionSensor("screen_off")
                    SleepMateLog.addStructured(
                        this@ProtectionService,
                        eventId = DiagnosticEventIds.SCREEN_OFF_DETECTION_PAUSED,
                        category = DiagnosticEventCategories.SCREEN_STATE,
                        message = "",
                        arguments = mapOf("screen_interactive" to false)
                    )
                }
                Intent.ACTION_SCREEN_ON -> {
                    screenInteractive = true
                    SleepMateLog.addStructured(
                        this@ProtectionService,
                        eventId = DiagnosticEventIds.SCREEN_TURNED_ON,
                        category = DiagnosticEventCategories.SCREEN_STATE,
                        message = "",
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
                        screenOnForegroundRecoveryPending = true
                        updateNotification(ProtectionNotice.ForegroundStateRecovering)
                        startForegroundMonitor()
                    } else if (experimentLifecycleOwner != null) {
                        startExperimentCamera()
                    }
                }
                Intent.ACTION_USER_PRESENT -> {
                    if (!running.value && experimentLifecycleOwner != null) {
                        startExperimentCamera()
                    }
                    runKeyguardUnlockRecovery(
                        eligible = shouldRunKeyguardUnlockRecovery(
                            protectionRunning = running.value,
                            protectionDesired = isProtectionDesired(this@ProtectionService),
                            screenInteractive = screenInteractive,
                            protectionExecutionActive = protectionJob?.isActive == true,
                            sleepAlreadyTriggered = triggered.get()
                        ),
                        requestForegroundRefresh = {
                            // SCREEN_OFF already invalidated the old snapshot. Do not
                            // cancel an in-flight UsageEvents Binder read on unlock:
                            // queue an immediate refresh behind it instead.
                            if (targetAppForeground == null) {
                                screenOnForegroundRecoveryPending = true
                                updateNotification(ProtectionNotice.ForegroundStateRecovering)
                            }
                            foregroundMonitor.refreshNow()
                            SleepMateLog.add(
                                this@ProtectionService,
                                "用户解锁后请求立即刷新所选应用状态；保留现有查询，不取消并发重启"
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
            message = "",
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
                    SleepMateLog.addStructuredCritical(this, eventId = DiagnosticEventIds.SERVICE_START_RECOVERY_REQUEST_REISSUED, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("elapsed_realtime_ms" to 250L, "protection_desired" to true, "start_id" to lastStartId))
                    try {
                        requestServiceStart(this, ACTION_RECOVER)
                    } catch (error: Exception) {
                        SleepMateLog.addStructuredCritical(this, eventId = DiagnosticEventIds.SERVICE_START_RECOVERY_REQUEST_FAILED, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("exception_class" to error.javaClass.simpleName, "exception_message" to (error.message ?: "")))
                    }
                }
            }
        }, 250L)
    }

    /**
     * Initialize service runtime dependencies once. Formal protection calls this
     * after foreground promotion; the visible experiment Activity may also bind
     * the service without starting a foreground service.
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
            SleepMateLog.addStructuredCritical(this, eventId = DiagnosticEventIds.SERVICE_OPERATION_FAILED, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("operation" to "service_instance_diagnostics", "exception_class" to error.javaClass.simpleName, "exception_message" to (error.message ?: "")))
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
            message = "",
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
            if (intent?.action == ACTION_START) {
                postSleepReentryGate.clear()
                screenOnForegroundRecoveryPending = false
                pendingDeviceLockConfirmation = false
                pendingDeviceLockConfirmationJob?.cancel()
                pendingDeviceLockConfirmationJob = null
            }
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
                if (experimentLifecycleOwner != null) {
                    cancelExperimentCamera(getString(R.string.diag_value_experiment_cancel_protection_takeover))
                    experimentCameraJob = null
                    experimentRecognition.value = null
                    experimentCameraStatus.value = "正式保护已启动"
                }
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
                        SleepMateLog.addStructuredCritical(this@ProtectionService, eventId = DiagnosticEventIds.SERVICE_OPERATION_FAILED, category = DiagnosticEventCategories.NOTIFICATION, message = "", arguments = mapOf("operation" to "foreground_notification_cleanup", "exception_class" to cleanupError.javaClass.simpleName, "exception_message" to (cleanupError.message ?: "")))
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
            reconcileForegroundMonitor(getString(R.string.diag_value_monitor_reason_service_recovery))
        } else {
            startForegroundMonitor()
        }
        scope.launch(Dispatchers.IO) {
            recordServiceCreationDiagnostics()
            SleepMateLog.addStructured(this@ProtectionService, eventId = DiagnosticEventIds.SERVICE_START_COMMAND_COMPLETED, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("instance_id" to System.identityHashCode(this@ProtectionService), "pid" to Process.myPid(), "start_id" to startId, "action" to lastStartAction, "service_recreation" to isServiceRecreation, "foreground_promotion_duration_ms" to foregroundPromotionElapsedMs, "service_creation_elapsed_ms" to (SystemClock.elapsedRealtime() - serviceCreatedAtElapsed), "monitor_active" to foregroundMonitor.isActive))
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

    // A screen-off broadcast alone is not enough: confirm both non-interactive
    // display state and a locked keyguard before treating lockNow() as successful.
    private fun isDeviceLockConfirmedNow(): Boolean? {
        return try {
            val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return null
            val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return null
            !powerManager.isInteractive && keyguardManager.isKeyguardLocked
        } catch (_: Exception) {
            null
        }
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
            SleepMateLog.addStructured(this, eventId = DiagnosticEventIds.FOREGROUND_MONITOR_RECONCILIATION, category = DiagnosticEventCategories.FOREGROUND_MONITOR, message = "", arguments = mapOf("action" to "restart", "reason" to reason, "instance_id" to System.identityHashCode(this)))
        } else {
            SleepMateLog.addStructuredCritical(this, eventId = DiagnosticEventIds.FOREGROUND_MONITOR_RECONCILIATION, category = DiagnosticEventCategories.FOREGROUND_MONITOR, message = "", arguments = mapOf("action" to "start_missing_monitor", "reason" to reason, "instance_id" to System.identityHashCode(this)))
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
        markForegroundStateUnknown("refresh_timeout")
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
            SleepMateLog.addStructured(this, eventId = DiagnosticEventIds.SELECTED_APP_CONFIGURATION_READ_FAILED, category = DiagnosticEventCategories.FOREGROUND_STATE, message = "", arguments = mapOf("exception_class" to error.javaClass.simpleName, "exception_message" to (error.message ?: ""), "selected_foreground_state" to "UNKNOWN", "detection_paused" to true))
            markForegroundStateUnknown("selected_app_configuration_read_failed")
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
            screenOnForegroundRecoveryPending = false
            setTargetAppForeground(false)
            return true
        }
        if (isKeyguardLockedSafely()) {
            markForegroundStateUnknown(
                reason = "device_locked",
                resetRecoveryThrottle = true,
                notificationReason = ProtectionNotice.ForegroundUnknownReason.WAITING_FOR_UNLOCK
            )
            return false
        }
        if (!hasUsageAccess()) {
            markForegroundStateUnknown(
                "usage_access_unavailable",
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
            SleepMateLog.addStructured(this, eventId = DiagnosticEventIds.USAGE_EVENTS_CLOCK_ROLLBACK, category = DiagnosticEventCategories.FOREGROUND_QUERY, message = "", arguments = mapOf("last_query_timestamp_ms" to lastUsageEventQueryAt, "overlap_window_ms" to USAGE_EVENT_OVERLAP_MS, "selected_foreground_state" to "UNKNOWN"))
            markForegroundStateUnknown("usage_events_clock_rollback")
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
                    SleepMateLog.addStructured(
                        logContext,
                        eventId = DiagnosticEventIds.USAGE_EVENTS_QUERY_SUMMARY,
                        category = DiagnosticEventCategories.FOREGROUND_QUERY,
                        message = "",
                        arguments = mapOf(
                            "query_start_timestamp_ms" to summary.queryStartTimestampMs,
                            "query_end_timestamp_ms" to summary.queryEndTimestampMs,
                            "query_call_elapsed_ms" to summary.queryCallElapsedMs,
                            "event_read_elapsed_ms" to summary.eventReadElapsedMs,
                            "raw_event_count" to summary.rawEventCount,
                            "lifecycle_event_count" to summary.lifecycleEventCount,
                            "recent_lifecycle_events" to summary.recentLifecycleEvents
                        )
                    )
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
                            message = ""
                        )
                        markForegroundStateUnknown("usage_events_query_returned_null")
                    }
                    return snapshots
                }
                UsageEventsQueryExecutor.Outcome.TimedOut -> {
                    if (screenInteractive && refreshGeneration == foregroundRefreshGeneration.get()) {
                        SleepMateLog.addStructured(
                            this,
                            eventId = DiagnosticEventIds.USAGE_EVENTS_QUERY_TIMED_OUT,
                            category = DiagnosticEventCategories.FOREGROUND_QUERY,
                            message = "",
                            arguments = mapOf("query_timeout_ms" to queryTimeoutMs)
                        )
                        markForegroundStateUnknown(
                            "usage_events_query_timed_out",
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
                                message = "",
                                arguments = mapOf("stuck_recovery_threshold_ms" to USAGE_EVENTS_STUCK_RECOVERY_MS)
                            )
                        } else {
                            SleepMateLog.addStructured(
                                this,
                                eventId = DiagnosticEventIds.USAGE_EVENTS_QUERY_STILL_RUNNING,
                                category = DiagnosticEventCategories.FOREGROUND_QUERY,
                                message = ""
                            )
                        }
                        markForegroundStateUnknown(
                            "usage_events_query_still_running",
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
                        message = "",
                        arguments = mapOf(
                            "exception_class" to error.javaClass.simpleName,
                            "exception_message" to (error.message ?: "")
                        )
                    )
                    markForegroundStateUnknown(
                        "usage_events_query_failed",
                        notificationReason = foregroundQueryFailureNotice(outcome)?.reason
                            ?: ProtectionNotice.ForegroundUnknownReason.CHECK_USAGE_ACCESS
                    )
                    return null
                }
                UsageEventsQueryExecutor.Outcome.Closed -> {
                    if (screenInteractive && refreshGeneration == foregroundRefreshGeneration.get()) {
                        markForegroundStateUnknown(
                            "usage_events_query_executor_closed",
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
                    reason = "history_retry_wait",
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
                    message = "",
                    arguments = mapOf(
                        "replay_window_ms" to windowMs,
                        "event_count" to candidate.size,
                        "latest_resumed_timestamp" to (recovered.latestResumedTimestamp ?: 0L)
                    )
                )
                markForegroundStateUnknown(
                    reason = "history_no_active_page",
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
                    message = "",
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
                message = "",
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
                        SleepMateLog.addStructured(this, eventId = DiagnosticEventIds.USAGE_EVENTS_DUPLICATE_SKIPPED, category = DiagnosticEventCategories.FOREGROUND_QUERY, message = "", arguments = mapOf("event_timestamp_ms" to item.timestamp, "event_type" to duplicateEventType, "package_name" to item.packageName, "activity_class" to (className ?: "<null>"), "query_start_timestamp_ms" to deduplicationWindowStart))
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
                getString(R.string.diag_value_stopped_window_match, stopKey.replace('\u0000', '/'), window.eventTimeMs, item.timestamp - window.eventTimeMs)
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
                        getString(R.string.diag_value_stopped_event_details, activityKey.replace('\u0000', '/'), item.timestamp, pausedVisibleAtStopped, replacedStopWindow)
                    } else {
                        ""
                    }
                    val correlationDiagnostic = if (diagnosticCorrelation.isNotEmpty()) {
                        getString(R.string.diag_value_correlation_event_details, diagnosticCorrelation, "${item.packageName}/${className ?: "<null>"}", eventTypeName)
                    } else {
                        ""
                    }
                    SleepMateLog.addStructured(
                        this,
                        eventId = DiagnosticEventIds.SELECTED_APP_VISIBILITY_EVENT,
                        category = DiagnosticEventCategories.FOREGROUND_STATE,
                        message = "",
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
            markForegroundStateUnknown(
                reason = "no_visible_activity",
                detail = resumedPackages,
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
            SelectedAppForegroundState.FOREGROUND -> getString(R.string.diag_value_selected_state_foreground)
            SelectedAppForegroundState.VISIBLE_NOT_FOREGROUND -> getString(R.string.diag_value_selected_state_visible_not_foreground)
            SelectedAppForegroundState.NOT_VISIBLE -> getString(R.string.diag_value_selected_state_not_visible)
            SelectedAppForegroundState.UNKNOWN -> getString(R.string.diag_value_selected_state_unknown)
        }
        val foregroundSnapshot = getString(
            R.string.diag_value_selected_app_snapshot,
            foreground ?: getString(R.string.diag_value_none_or_unknown),
            selectedForegroundLabel
        )
        if (lastLoggedForegroundSnapshot != foregroundSnapshot) {
            SleepMateLog.addStructured(
                this,
                eventId = DiagnosticEventIds.SELECTED_APP_FOREGROUND_STATE_CHANGED,
                category = DiagnosticEventCategories.FOREGROUND_STATE,
                message = "",
                arguments = mapOf(
                    "previous_snapshot" to (lastLoggedForegroundSnapshot ?: ""),
                    "current_snapshot" to foregroundSnapshot,
                    "selected_foreground_state" to when (selectedForegroundState) {
                        SelectedAppForegroundState.FOREGROUND -> getString(R.string.diag_value_selected_state_foreground)
                        SelectedAppForegroundState.VISIBLE_NOT_FOREGROUND -> getString(R.string.diag_value_selected_state_visible_not_foreground)
                        SelectedAppForegroundState.NOT_VISIBLE -> getString(R.string.diag_value_selected_state_not_visible)
                        SelectedAppForegroundState.UNKNOWN -> getString(R.string.diag_value_selected_state_unknown)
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
            message = "",
            arguments = mapOf(
                "phase" to phase,
                "selected_visible_activity_keys" to selectedVisibleKeys.joinToString("|"),
                "selected_resumed_activity_keys" to selectedResumedKeys.joinToString("|"),
                "selected_paused_visible_activity_keys" to selectedPausedVisibleKeys.joinToString("|"),
                "latest_resumed_activity_key" to latestResumed,
                "selected_foreground_state" to when (selectedForegroundState) {
                    SelectedAppForegroundState.FOREGROUND -> getString(R.string.diag_value_selected_state_foreground)
                    SelectedAppForegroundState.VISIBLE_NOT_FOREGROUND -> getString(R.string.diag_value_selected_state_visible_not_foreground)
                    SelectedAppForegroundState.NOT_VISIBLE -> getString(R.string.diag_value_selected_state_not_visible)
                    SelectedAppForegroundState.UNKNOWN -> getString(R.string.diag_value_selected_state_unknown)
                },
                "target_app_visible" to targetAppForeground,
                "stopped_event_diagnostic_windows" to stoppedDiagnosticSnapshot
            )
        )
    }

    private fun markForegroundStateUnknown(
        reason: String,
        detail: String? = null,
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
            wasKnown || detectionJob?.isActive == true || cameraJob?.isActive == true || awakeCheckOverlayController?.isShowing == true || sensorRegistered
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
            message = "",
            arguments = buildMap {
                put("reason", reason)
                if (!detail.isNullOrBlank()) put("detail", detail)
            }
        )
        detectionJob?.cancel()
        detectionJob = null
        cameraJob?.cancel()
        // Unknown is not proof that the user left the selected app; dismiss any prompt until foreground state is known again.
        dismissSleepPrompt()
        if (sensorRegistered) {
            unregisterMotionSensor("foreground_unknown")
        }
        updateNotification(ProtectionNotice.ForegroundStateUnknown(notificationReason))
    }

    private fun setTargetAppForeground(active: Boolean) {
        val previous = targetAppForeground
        if (previous == active) return
        targetAppForeground = active
        // An initial UNKNOWN -> inactive snapshot is not proof that the user
        // left the selected app. Preserve the startup notice in that case.
        // After SCREEN_ON, however, a successful inactive snapshot must finish
        // recovery instead of leaving the recovering notice stuck indefinitely.
        if (previous == null && !active) {
            if (screenOnForegroundRecoveryPending) {
                screenOnForegroundRecoveryPending = false
                updateNotification(
                    if (postSleepReentryGate.isArmed) {
                        ProtectionNotice.AwaitingForegroundReentry
                    } else {
                        ProtectionNotice.TargetAppLeft
                    }
                )
            }
            return
        }
        screenOnForegroundRecoveryPending = false
        SleepMateLog.addStructured(
            this,
            eventId = if (active) DiagnosticEventIds.SELECTED_APP_ENTERED_VISIBLE_RANGE else DiagnosticEventIds.ALL_SELECTED_APPS_LEFT_VISIBLE_RANGE,
            category = DiagnosticEventCategories.FOREGROUND_STATE,
            message = "",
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
            cameraJob?.cancel()
            dismissSleepPrompt()
            unregisterMotionSensor("selected_app_left")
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
            unregisterMotionSensor("replace_listener")
            if (sensorRegistered) {
                SleepMateLog.addStructured(
                    this,
                    eventId = DiagnosticEventIds.MOTION_SENSOR_REREGISTRATION_SKIPPED,
                    category = DiagnosticEventCategories.MOTION_SENSOR,
                    message = "",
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
                message = "",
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
                message = "",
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
                message = "",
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
            message = "",
            arguments = mapOf(
                "registered" to sensorRegistered,
                "registration_timestamp_ms" to sensorRegisteredAtElapsedMs,
                "sampling_period_us" to MOTION_SENSOR_SAMPLING_PERIOD_US,
                "max_report_latency_us" to MOTION_SENSOR_MAX_REPORT_LATENCY_US
            )
        )
    }

    private fun unregisterMotionSensor(contextCode: String, intervalMinutes: Int? = null) {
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
                    message = "",
                    arguments = buildMap {
                        put("context", contextCode)
                        put("was_registered", false)
                        intervalMinutes?.let { put("interval_minutes", it) }
                    }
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
        } catch (_: Exception) {
            // The structured unregistration result below records failure and duration.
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
                message = "",
                arguments = buildMap {
                    put("context", contextCode)
                    put("was_registered", true)
                    intervalMinutes?.let { put("interval_minutes", it) }
                    put("unregister_succeeded", unregisterSucceeded)
                    put("registration_duration_ms", registeredDurationMs)
                }
            )
        } catch (_: Exception) {
            // Teardown state must not depend on diagnostic persistence.
        }
    }

    private fun stopDetectionWhileKeyguardLocked() {
        val hadDetectionWork = detectionJob?.isActive == true ||
            cameraJob?.isActive == true ||
            stillSince != 0L ||
            sensorRegistered ||
            awakeCheckOverlayController?.isShowing == true
        detectionJob?.cancel()
        detectionJob = null
        cameraJob?.cancel()
        stillSince = 0L
        if (awakeCheckOverlayController?.isShowing == true) dismissSleepPrompt()
        if (sensorRegistered) {
            unregisterMotionSensor("keyguard_locked")
        }
        if (hadDetectionWork) {
            SleepMateLog.addStructured(
                this,
                eventId = DiagnosticEventIds.KEYGUARD_STILL_SHOWING,
                category = DiagnosticEventCategories.SCREEN_STATE,
                message = "",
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
                    message = "",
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
                message = "",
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
                message = "",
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
                    "motion_reason" to getString(when (motionReason) { "baseline" -> R.string.diag_value_motion_reason_baseline; "magnitude" -> R.string.diag_value_motion_reason_magnitude; "orientation" -> R.string.diag_value_motion_reason_orientation; else -> R.string.diag_value_motion_reason_still })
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
                    message = "",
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
            unregisterMotionSensor("phone_activity", intervalMinutes = minutes)
            updateNotification(ProtectionNotice.PhoneActive(minutes), forceRefresh = true)
            scheduleDetection(DetectionIntervalPreferences.getIntervalMs(this), requireIdle = true)
        } else if (stillSince == 0L) {
            stillSince = sampleAtElapsedMs
            SleepMateLog.addStructuredVerbose(
                this,
                eventId = DiagnosticEventIds.PHONE_BECAME_STILL,
                category = DiagnosticEventCategories.MOTION_SENSOR,
                message = "",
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

    private fun isExperimentCameraOwnerActive(owner: LifecycleOwner): Boolean {
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        return experimentLifecycleOwner === owner &&
            owner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) &&
            power.isInteractive &&
            screenInteractive &&
            !isKeyguardLockedSafely()
    }

    private fun cancelExperimentCamera(reason: String) {
        val job = experimentCameraJob ?: return
        if (job.isActive) {
            SleepMateLog.addExperimentStructured(
                this,
                eventId = DiagnosticEventIds.EXPERIMENT_CAMERA_TASK_CANCELLED,
                category = DiagnosticEventCategories.CAMERA_EXPERIMENT,
                arguments = mapOf("reason" to reason)
            )
            job.cancel(java.util.concurrent.CancellationException(reason))
        }
    }

    /**
     * A pending explicit stop is authoritative even if persisting the disabled
     * preference failed. Serialize this decision with start/stop delivery so a
     * bound experiment client can keep its camera after formal protection stops.
     */
    private fun startExperimentCamera() {
        val owner = experimentLifecycleOwner ?: return
        if (!isExperimentCameraOwnerActive(owner) || experimentCameraJob?.isActive == true) return
        if (!canRunExperimentCamera(this)) {
            experimentCameraStatus.value =
                if (running.value) "正式保护正在运行" else "正式保护状态切换中，实验摄像头暂不可用"
            return
        }
        experimentRecognition.value = null
        experimentCameraStatus.value = "正在启动摄像头…"
        experimentCameraJob = scope.launch {
            val thisJob = currentCoroutineContext()[Job]
            try {
                while (isActive && isExperimentCameraOwnerActive(owner) &&
                    canRunExperimentCamera(this@ProtectionService)
                ) {
                    try {
                        runCameraWindow(experimentOnly = true, cameraLifecycleOwner = owner)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        // Camera privacy controls or temporary camera-service failures can
                        // interrupt an active window without changing CAMERA permission.
                        // Keep the experiment session alive and retry while its owner remains active.
                        SleepMateLog.addExperimentStructured(
                            this@ProtectionService,
                            eventId = DiagnosticEventIds.EXPERIMENT_CAMERA_WINDOW_FAILED_RETRY,
                            category = DiagnosticEventCategories.CAMERA_EXPERIMENT,
                            severity = "error",
                            arguments = mapOf(
                                "exception_class" to error.javaClass.simpleName,
                                "exception_message" to (error.message ?: "no message")
                            )
                        )
                        experimentRecognition.value = null
                        experimentCameraStatus.value = "摄像头暂不可用，正在等待恢复"
                        delay(5_000L)
                    }
                    if (isActive && experimentLifecycleOwner === owner &&
                        canRunExperimentCamera(this@ProtectionService)
                    ) {
                        delay(250L)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                SleepMateLog.addExperimentStructured(
                    this@ProtectionService,
                    eventId = DiagnosticEventIds.EXPERIMENT_CAMERA_RECOGNITION_STOPPED,
                    category = DiagnosticEventCategories.CAMERA_EXPERIMENT,
                    severity = "error",
                    arguments = mapOf(
                        "exception_class" to error.javaClass.simpleName,
                        "exception_message" to (error.message ?: "no message")
                    )
                )
                experimentRecognition.value = null
                experimentCameraStatus.value = "摄像头启动或识别失败：${error.javaClass.simpleName}"
            } finally {
                if (experimentCameraJob === thisJob) {
                    experimentCameraJob = null
                    if (experimentCameraStatus.value == "正在启动摄像头…" ||
                        experimentCameraStatus.value == "摄像头已启动，等待首帧识别" ||
                        experimentCameraStatus.value == "摄像头已启动，正在识别") {
                        experimentCameraStatus.value = "摄像头已暂停"
                    }
                }
            }
        }
    }

    private fun startCameraCheck() {
        if (cameraJob?.isActive == true) return
        if (isKeyguardLockedSafely()) {
            stopDetectionWhileKeyguardLocked()
            return
        }
        cameraJob = scope.launch {
            updateNotification(ProtectionNotice.WaitingForMonitoringConditions)
            SleepMateLog.record(this@ProtectionService, getString(R.string.diag_log_camera_round_started, CAMERA_WINDOW_MS))
            var roundResult: CameraWindowResult? = null
            var failureReason: String? = null
            try {
                roundResult = runCameraWindow()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failureReason = e.javaClass.simpleName + ": " + (e.message ?: "no message")
                SleepMateLog.record(
                    this@ProtectionService,
                    getString(R.string.diag_log_camera_round_technical_failure, failureReason ?: "")
                )
            } finally {
                if (!triggered.get()) unregisterMotionSensor("camera_finished")
            }

            if (!isActive || !screenInteractive || targetAppForeground == null ||
                targetAppForeground != true || isKeyguardLockedSafely() || triggered.get()
            ) {
                return@launch
            }
            val targetPackage = lastForegroundPackage ?: return@launch

            val retryIntervalMs = DetectionIntervalPreferences.getIntervalMs(this@ProtectionService)
            val result = roundResult
            when {
                result != null && result.analysisWindowValid && result.sleepCandidate -> {
                    SleepMateLog.record(this@ProtectionService, getString(R.string.diag_log_camera_sleep_confirmed))
                    onSleepConfirmed("reliable_bilateral_closed_eye_evidence")
                }

                result != null && result.analysisWindowValid && result.awakeConfirmed -> {
                    val minutes = DetectionIntervalPreferences.getMinutes(this@ProtectionService)
                    SleepMateLog.record(
                        this@ProtectionService,
                        getString(R.string.diag_log_camera_awake_confirmed, minutes)
                    )
                    updateNotification(ProtectionNotice.AwakeConfirmed(minutes))
                    scheduleDetection(retryIntervalMs)
                }

                else -> {
                    val reason = when {
                        result == null -> getString(R.string.diag_value_camera_decision_reason_no_result) +
                            ": " + (failureReason ?: getString(R.string.diag_value_camera_decision_reason_unknown))
                        !result.analysisWindowValid ->
                            getString(R.string.diag_value_camera_decision_reason_invalid_analysis_window)
                        else ->
                            getString(R.string.diag_value_camera_decision_reason_eye_state_not_reliably_classified)
                    }
                    SleepMateLog.record(this@ProtectionService, getString(R.string.diag_log_camera_decision_unresolved, reason))
                    showSleepPrompt()
                }
            }
        }
    }

    private fun recordCameraExperimentFailure(
        context: Context,
        experimentOnly: Boolean,
        operation: String,
        error: Throwable,
        fallbackMessage: String,
        windowId: Long? = null,
        verbose: Boolean = false
    ) {
        if (experimentOnly) {
            val arguments = linkedMapOf<String, Any>(
                "operation" to operation,
                "exception_class" to error.javaClass.simpleName,
                "exception_message" to (error.message ?: "no message")
            )
            if (windowId != null) arguments["window_id"] = windowId
            if (verbose) {
                SleepMateLog.addExperimentCameraVerboseStructured(
                    context,
                    eventId = DiagnosticEventIds.EXPERIMENT_CAMERA_OPERATION_FAILED,
                    category = DiagnosticEventCategories.CAMERA_EXPERIMENT,
                    severity = "error",
                    arguments = arguments
                )
            } else {
                SleepMateLog.addExperimentStructured(
                    context,
                    eventId = DiagnosticEventIds.EXPERIMENT_CAMERA_OPERATION_FAILED,
                    category = DiagnosticEventCategories.CAMERA_EXPERIMENT,
                    severity = "error",
                    arguments = arguments
                )
            }
        } else if (verbose) {
            SleepMateLog.addVerbose(context, fallbackMessage)
        } else {
            SleepMateLog.record(context, fallbackMessage)
        }
    }

    @androidx.annotation.OptIn(markerClass = [ExperimentalCamera2Interop::class])
    private suspend fun runCameraWindow(
        experimentOnly: Boolean = false,
        cameraLifecycleOwner: LifecycleOwner = this
    ): CameraWindowResult = cameraMutex.withLock {
        var windowId = 0L
        val cameraRecord: (Context, String) -> Unit = { context, message ->
            SleepMateLog.record(context, message)
        }
        val cameraEvent: (String, Map<String, *>, String) -> Unit = { eventId, arguments, fallbackMessage ->
            if (experimentOnly) {
                SleepMateLog.addExperimentStructured(
                    this,
                    eventId = eventId,
                    category = DiagnosticEventCategories.CAMERA_EXPERIMENT,
                    arguments = arguments
                )
            } else {
                cameraRecord(this, fallbackMessage)
            }
        }
        val cameraVerboseEvent: (String, Map<String, *>, String) -> Unit = { eventId, arguments, fallbackMessage ->
            synchronized(cameraWindowStateLock) {
                if (cameraWindowId == windowId) {
                    if (experimentOnly) {
                        SleepMateLog.addExperimentCameraVerboseStructured(
                            this,
                            eventId = eventId,
                            category = DiagnosticEventCategories.CAMERA_EXPERIMENT,
                            arguments = arguments
                        )
                    } else {
                        SleepMateLog.addCameraVerbose(this, fallbackMessage)
                    }
                }
            }
        }
        // The previous window closes frame admission before draining. Wait for
        // leases on its active detector session; on timeout, retire that session.
        // Its outstanding Tasks keep their own leases and remain isolated from a
        // replacement session, subject to the pool's bounded session capacity.
        val activeSessionLeasesDrained = withTimeoutOrNull(CAMERA_TASK_DRAIN_TIMEOUT_MS) {
            while (detectorSessions.activeLeaseCount() != 0) delay(25L)
            true
        } ?: false
        if (!activeSessionLeasesDrained) {
            // Detach a wedged session from future admissions. Its existing leases
            // retain the old core and MediaImage ownership until their Tasks finish.
            detectorSessions.retireActive()
        }
        // A previous detach failure must never be followed by a second bound
        // ImageAnalysis use case. Retry the retained binding before opening a window.
        val leftoverAnalysis = activeImageAnalysis
        if (leftoverAnalysis != null) {
            val leftoverProvider = activeCameraProvider
            val detached = withContext(NonCancellable + Dispatchers.Main) {
                runCameraCleanupStep("retry_previous_analyzer_clear_before_new_window") {
                    leftoverAnalysis?.clearAnalyzer()
                }
                // A successful unbind detaches the use case from CameraX even if
                // clearAnalyzer itself failed; do not keep a stale active binding.
                runCameraCleanupStep("retry_previous_analysis_unbind_before_new_window") {
                    leftoverProvider?.unbind(leftoverAnalysis)
                        ?: throw IllegalStateException("Previous camera provider reference is unavailable")
                }
            }
            if (!detached) {
                throw IllegalStateException(
                    "Previous CameraX analysis could not be detached; refusing to bind another window"
                )
            }
            if (activeImageAnalysis === leftoverAnalysis) activeImageAnalysis = null
            if (activeCameraProvider === leftoverProvider) activeCameraProvider = null
        }
        // CameraX provider initialization is independent of ML Kit's serialized
        // session reset. Start it now so both cold-start operations can progress
        // concurrently; the camera is still not bound until the reset completes.
        if (checkSelfPermission(android.Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("CAMERA permission not granted")
        }
        val providerRequestAtElapsedMs = SystemClock.elapsedRealtime()
        val future = ProcessCameraProvider.getInstance(this)
        val detectorResetStartedAtElapsedMs = SystemClock.elapsedRealtime()
        val sessionReset = submitDetectorSessionReset()
            ?: throw IllegalStateException("No detector session capacity is available")
        val resetCompleted = withTimeoutOrNull(CAMERA_TASK_DRAIN_TIMEOUT_MS) {
            suspendCancellableCoroutine<Unit> { continuation ->
                sessionReset.addOnCompleteListener { completed ->
                    if (completed.isSuccessful) continuation.resume(Unit)
                    else continuation.resumeWithException(
                        completed.exception ?: IllegalStateException("Unable to reset ML Kit camera session")
                    )
                }
            }
        } != null
        if (!resetCompleted) {
            // Retire this session. Its reset lease keeps the old core alive
            // until the Task is terminal; the next window may use a fresh core.
            detectorSessions.retireActive()
            throw IllegalStateException(
                "ML Kit camera session reset did not complete within " +
                    "${CAMERA_TASK_DRAIN_TIMEOUT_MS}ms; refusing to start this window"
            )
        }
        val detectorResetCompletedAtElapsedMs = SystemClock.elapsedRealtime()
        // A failed asynchronous orientation reset invalidates this window even
        // if enough valid frames were accumulated before the failure.
        val cameraWindowInvalidated = AtomicBoolean(false)
        windowId = synchronized(cameraWindowStateLock) {
            resetOpenEyeConfirmationLocked()
            analyzedFrameCount = 0
            analyzeFrameEntryCountInWindow = 0
            triggeredDropCountInWindow = 0
            screenOffDropCountInWindow = 0
            targetForegroundDropCountInWindow = 0
            detectorUnavailableCountInWindow = 0
            orientationResetDropCountInWindow = 0
            detectorBusyDropCountInWindow = 0
            imageNullCountInWindow = 0
            mlKitSubmittedCountInWindow = 0
            maxInFlightDetectorTasksInWindow = inFlightDetectorTasks.get()
            totalRecoveryAttemptsInWindow = 0L
            recoveryFramesInWindow = 0
            totalMlKitNanosInWindow = 0L
            mlKitSuccessCountInWindow = 0
            mlKitFailureCountInWindow = 0
            mlKitCompleteCountInWindow = 0
            framesWithFaceInWindow = 0
            faceMissingFramesInWindow = 0
            consecutiveNoFaceFramesInWindow = 0
            lowLightEnhancementUsedInWindow = false
            validationRejectedFramesInWindow = 0
            faceCandidatesInWindow = 0
            rejectedInvalidFrameDimensionsInWindow = 0
            rejectedInvalidFaceBoundsInWindow = 0
            rejectedFaceBoundsOutsideImageInWindow = 0
            rejectedFaceBoundsExceedImageInWindow = 0
            rejectedFaceTooSmallInWindow = 0
            reliableEyeFramesInWindow = 0
            unknownEyeFramesInWindow = 0
            unknownNoFaceFramesInWindow = 0
            unknownFaceRejectedFramesInWindow = 0
            unknownNoUniqueTargetFramesInWindow = 0
            unknownEyeProbabilityInvalidFramesInWindow = 0
            unknownOtherFramesInWindow = 0
            unknownDiagnosticSamplesInWindow = 0
            bothEyesOpenFramesInWindow = 0
            closedEyeFramesInWindow = 0
            cameraInputDiagnosticFramesLoggedInWindow.set(0)
            cameraInputNullFrameLoggedInWindow.set(false)
            eyeDiagnosticSamplesInWindow = 0
            mlKitResultDiagnosticSamplesInWindow.set(0)
            lastLeftEyeProbabilityInWindow = null
            lastRightEyeProbabilityInWindow = null
            lastTargetEvidenceGenerationInWindow = null
            eyeEvidenceEpochInWindow = 0L
            awakeEvidenceReliableFramesInWindow = 0
            awakeEvidenceUnknownFramesInWindow = 0
            awakeEvidenceOpenFramesInWindow = 0
            awakeEvidenceClosedFramesInWindow = 0
            sleepCandidateInWindow = false
            firstAwakeEvidenceFrameAtElapsedMs = 0L
            lastAwakeEvidenceFrameAtElapsedMs = 0L
            firstSuccessfulFrameArrivalElapsedMs = 0L
            firstAcceptedFaceResultElapsedMs = 0L
            firstMlKitResultCompletedAtElapsedMs = 0L
            lastSuccessfulFrameArrivalElapsedMs = 0L
            maxSuccessfulFrameGapMs = 0L
            cameraTaskDrainTimedOutInWindow = false
            ++cameraWindowId
            // The preceding session reset completed before this window was opened.
            cameraWindowAcceptingFrames = true
            cameraWindowId
        }
        var analysis: ImageAnalysis? = null
        var provider: ProcessCameraProvider? = null
        val exposureControllerRef = AtomicReference<CameraExposureController?>(null)
        var exposureSummary: String? = null
        var displayManager: android.hardware.display.DisplayManager? = null
        var displayRotationListener: android.hardware.display.DisplayManager.DisplayListener? = null
        var orientationEventListener: android.view.OrientationEventListener? = null
        var analysisDetached = false
        var frameAdmissionForCleanup: OrientationFrameAdmission? = null
        cameraEvent(
            DiagnosticEventIds.CAMERA_WINDOW_OPENING,
            mapOf(
                "window_id" to windowId,
                "camera_mode" to if (experimentOnly) "experiment" else "formal",
                "verbose_enabled" to shouldCollectVerboseCameraDiagnostics()
            ),
            getString(
                R.string.diag_log_camera_window_opening,
                windowId,
                getString(if (experimentOnly) R.string.diag_value_camera_mode_experiment else R.string.diag_value_camera_mode_formal),
                getString(if (shouldCollectVerboseCameraDiagnostics()) R.string.diag_value_yes else R.string.diag_value_no)
            )
        )
        try {
            cameraEvent(
                DiagnosticEventIds.CAMERA_PERMISSION_CONFIRMED,
                emptyMap<String, Any?>(),
                getString(R.string.diag_log_camera_permission_granted)
            )
            if (shouldCollectVerboseCameraDiagnostics()) {
                cameraVerboseEvent(
                    DiagnosticEventIds.CAMERA_MLKIT_DETECTOR_CONFIG,
                    emptyMap<String, Any?>(),
                    getString(R.string.diag_log_camera_mlkit_detector_config)
                )
            }
            val providerWaitRemainingMs = (
                CAMERA_PROVIDER_TIMEOUT_MS -
                    (SystemClock.elapsedRealtime() - providerRequestAtElapsedMs)
                ).coerceAtLeast(0L)
            cameraEvent(
                DiagnosticEventIds.CAMERA_PROVIDER_WAITING,
                mapOf("timeout_ms" to CAMERA_PROVIDER_TIMEOUT_MS, "remaining_ms" to providerWaitRemainingMs),
                getString(R.string.diag_log_camera_provider_waiting, CAMERA_PROVIDER_TIMEOUT_MS, providerWaitRemainingMs)
            )
            val resolvedProvider = if (future.isDone) {
                // The provider may have finished while the independent ML Kit reset
                // was running. Accept that completed result even if the reset itself
                // consumed the provider's original wait budget.
                future.get()
            } else {
                withTimeoutOrNull(providerWaitRemainingMs) {
                    suspendCancellableCoroutine<ProcessCameraProvider> { cont ->
                        // A timed-out provider future may finish much later. Drop the
                        // continuation reference on cancellation so its listener cannot
                        // retain this service/camera window until global CameraX init ends.
                        val continuationRef =
                            AtomicReference<kotlinx.coroutines.CancellableContinuation<ProcessCameraProvider>?>(cont)
                        cont.invokeOnCancellation { continuationRef.set(null) }
                        future.addListener({
                            val continuation = continuationRef.getAndSet(null)
                                ?: return@addListener
                            try {
                                continuation.resume(future.get())
                            } catch (e: Exception) {
                                continuation.resumeWithException(e)
                            }
                        // Provider initialization can outlive a timed-out/cancelled camera window.
                        // Do not schedule this tiny completion handoff on cameraExecutor: service
                        // teardown may shut that executor down while the provider future is pending.
                        }, java.util.concurrent.Executor { command -> command.run() })
                    }
                } ?: throw IllegalStateException("Camera provider initialization timed out")
            }
            provider = resolvedProvider
            val providerReadyAtElapsedMs = SystemClock.elapsedRealtime()
            val frontCameraAvailable = resolvedProvider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)
            cameraEvent(
                DiagnosticEventIds.CAMERA_PROVIDER_READY,
                mapOf("front_camera_available" to frontCameraAvailable),
                getString(R.string.diag_log_camera_provider_ready, getString(if (frontCameraAvailable) R.string.diag_value_yes else R.string.diag_value_no))
            )

            if (!frontCameraAvailable) throw IllegalStateException("Front camera is unavailable")
            // Each protection camera window is bound afresh. Read the current display
            // rotation at bind time so formal monitoring uses the same CameraX
            // target-rotation convention as the experiment page.
            @Suppress("DEPRECATION")
            val cameraTargetRotation = (getSystemService(WINDOW_SERVICE) as WindowManager)
                .defaultDisplay.rotation
            val imageAnalysisBuilder = ImageAnalysis.Builder()
                .setTargetRotation(cameraTargetRotation)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            // Use the same orientation admission behavior in formal and experiment camera windows.
            // Camera-window ownership and task draining remain service responsibilities.
            val frameAdmission = OrientationFrameAdmission(cameraTargetRotation)
            frameAdmissionForCleanup = frameAdmission
            Camera2Interop.Extender(imageAnalysisBuilder).setSessionCaptureCallback(
                object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        result: TotalCaptureResult
                    ) {
                        try {
                            exposureControllerRef.get()?.onCaptureResult(result)
                        } catch (exposureError: Exception) {
                            try {
                                recordCameraExperimentFailure(
                                    this@ProtectionService, experimentOnly, "exposure_capture_feedback", exposureError,
                                    getString(R.string.diag_log_camera_exposure_capture_feedback_failed, exposureError.javaClass.simpleName, exposureError.message ?: ""),
                                    windowId,
                                    verbose = true
                                )
                            } catch (_: Exception) {
                                // Exposure diagnostics must never interrupt camera capture.
                            }
                        }
                    }
                }
            )
            val imageAnalysis = imageAnalysisBuilder.build()
            analysis = imageAnalysis
            activeCameraProvider = resolvedProvider
            activeImageAnalysis = imageAnalysis

            // Display rotation alone may not change when the app/device locks
            // reverse-portrait orientation. CameraX recommends an orientation listener
            // in that case so ImageAnalysis receives the actual physical device heading.
            val rotationManager = getSystemService(Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager
            val rotationHandler = android.os.Handler(android.os.Looper.getMainLooper())
            // Once a physical sensor reading is available, it takes precedence over
            // a possibly locked display rotation for the remainder of this camera window.
            val physicalOrientationTargetRotation = java.util.concurrent.atomic.AtomicInteger(-1)
            // Preserve physical-orientation transitions even when queued callbacks
            // coalesce A→B→A before CameraX targetRotation is updated.
            val physicalOrientationEventGeneration = AtomicLong(0L)
            val appliedPhysicalOrientationEventGeneration = AtomicLong(0L)
            fun invalidateOrientationWindow(
                updatedRotation: Int,
                resetTicket: OrientationFrameAdmission.ResetTicket,
                retireDetectorSession: Boolean = false,
                claimCompletion: AtomicBoolean? = null
            ): Boolean {
                val invalidated = synchronized(cameraWindowStateLock) {
                    if (cameraWindowId == windowId &&
                        activeImageAnalysis === imageAnalysis &&
                        imageAnalysis.targetRotation == updatedRotation &&
                        frameAdmission.isResetCurrent(resetTicket) &&
                        (claimCompletion == null || claimCompletion.compareAndSet(false, true))
                    ) {
                        // Validate the ticket and perform every destructive action
                        // under the same lock used by synchronous sensor requests.
                        // A newer A→B→A request therefore cannot be invalidated by
                        // this older reset's timeout or failure callback.
                        if (retireDetectorSession) detectorSessions.retireActive()
                        cameraWindowAcceptingFrames = false
                        cameraWindowInvalidated.set(true)
                        cameraWindowId++
                        resetOpenEyeConfirmationLocked()
                        true
                    } else false
                }
                if (invalidated) {
                    try {
                        cameraEvent(
                            DiagnosticEventIds.CAMERA_WINDOW_INVALIDATED_ORIENTATION_RESET,
                            mapOf("window_id" to windowId),
                            getString(R.string.diag_log_camera_window_invalidated_orientation_reset, windowId)
                        )
                    } catch (_: Exception) {
                        // Diagnostics must not interrupt camera analysis.
                    }
                }
                return invalidated
            }
            val applyTargetRotation: (Int, String) -> Unit = rotationUpdate@{ updatedRotation, source ->
                val requestedPhysicalGeneration = physicalOrientationEventGeneration.get()
                val physicalDirectionChanged = source == "physical device orientation" &&
                    requestedPhysicalGeneration != appliedPhysicalOrientationEventGeneration.get()
                val targetRotationChanged = imageAnalysis.targetRotation != updatedRotation
                if (activeImageAnalysis === imageAnalysis &&
                    cameraWindowId == windowId &&
                    (targetRotationChanged || physicalDirectionChanged)
                ) {
                    // Close frame admission before changing the coordinate space.
                    // The analyzer uses the same cameraExecutor, while the shared-core
                    // reset completes asynchronously on its detector/validation executors.
                    val resetState = synchronized(cameraWindowStateLock) {
                        if (cameraWindowId != windowId ||
                            activeImageAnalysis !== imageAnalysis ||
                            (source == "physical device orientation" &&
                                !FaceOrientationRecoveryPolicy.isCurrentPhysicalOrientationRequest(
                                    requestedRotation = updatedRotation,
                                    requestedGeneration = requestedPhysicalGeneration,
                                    currentRotation = physicalOrientationTargetRotation.get(),
                                    currentGeneration = physicalOrientationEventGeneration.get()
                                ))
                        ) {
                            // A newer sensor callback may arrive after this queued
                            // camera-thread update read its rotation. Do not let the
                            // stale update overwrite the synchronous admission request.
                            null
                        } else {
                            // Keep lock order consistent with frame admission:
                            // cameraWindowStateLock before the shared gate monitor.
                            frameAdmission.requestRotation(updatedRotation)
                            val ticket = frameAdmission.beginReset(updatedRotation)
                                ?: return@synchronized null
                            // The frame gate advances its generation and closes admission atomically.
                            // Capture one input snapshot after each completed orientation reset,
                            // rather than only the first frame of the whole camera window.
                            cameraInputDiagnosticFramesLoggedInWindow.set(0)
                            mlKitResultDiagnosticSamplesInWindow.set(0)
                            eyeDiagnosticSamplesInWindow = 0
                            consecutiveNoFaceFramesInWindow = 0
                            if (source == "physical device orientation") {
                                appliedPhysicalOrientationEventGeneration.set(requestedPhysicalGeneration)
                            }
                            ticket
                        }
                    } ?: return@rotationUpdate
                    val resetTicket = resetState
                    imageAnalysis.targetRotation = updatedRotation
                    val orientationResetRequestedAtElapsedMs = SystemClock.elapsedRealtime()
                    val orientationReset = try {
                        submitDetectorSessionReset()
                    } catch (resetError: Throwable) {
                        if (resetError is Error) {
                            // The frame gate is already closed. Mark this window invalid
                            // before propagating a fatal failure; never reinterpret it as
                            // an ordinary unavailable-detector result.
                            synchronized(cameraWindowStateLock) {
                                if (cameraWindowId == windowId) {
                                    cameraWindowAcceptingFrames = false
                                    cameraWindowInvalidated.set(true)
                                    cameraWindowId++
                                }
                            }
                            throw resetError
                        }
                        try {
                            recordCameraExperimentFailure(
                                this@ProtectionService, experimentOnly, "orientation_reset_submission", resetError,
                                getString(R.string.diag_log_camera_orientation_reset_submission_failed,
                                    getString(if (source == "physical device orientation") R.string.diag_value_camera_rotation_source_physical else R.string.diag_value_camera_rotation_source_display),
                                    resetError.javaClass.simpleName,
                                    resetError.message ?: ""),
                                windowId
                            )
                        } catch (_: Exception) {
                            // Rotation diagnostics must not interrupt camera analysis.
                        }
                        null
                    }
                    if (orientationReset == null) {
                        // A live camera window without its shared detector is not a
                        // healthy session. Never reopen admission without a completed reset.
                        invalidateOrientationWindow(updatedRotation, resetTicket)
                        try {
                            if (experimentOnly) {
                                SleepMateLog.addExperimentStructured(
                                    this@ProtectionService,
                                    eventId = DiagnosticEventIds.EXPERIMENT_CAMERA_OPERATION_FAILED,
                                    category = DiagnosticEventCategories.CAMERA_EXPERIMENT,
                                    severity = "error",
                                    arguments = mapOf(
                                        "operation" to "orientation_reset_not_submitted",
                                        "window_id" to windowId,
                                        "camera_rotation_source" to if (source == "physical device orientation") "physical" else "display"
                                    )
                                )
                            } else {
                                cameraRecord(
                                    this@ProtectionService,
                                    getString(R.string.diag_log_camera_orientation_reset_not_submitted, getString(if (source == "physical device orientation") R.string.diag_value_camera_rotation_source_physical else R.string.diag_value_camera_rotation_source_display))
                                )
                            }
                        } catch (_: Exception) {
                            // Diagnostics must not interrupt camera analysis.
                        }
                    } else {
                        val resetCompletionHandled = AtomicBoolean(false)
                        // A hung reset must not keep this window's frame gate closed forever.
                        // Retire only if this exact reset ticket is still current.
                        val resetTimeoutJob = scope.launch {
                            delay(CAMERA_TASK_DRAIN_TIMEOUT_MS)
                            // Keep the reset-ticket check, timeout claim, and session retirement
                            // inside the same window-state critical section. Otherwise a newer
                            // physical rotation can submit its reset between the check and
                            // retireActive(), allowing this stale timeout to retire the new session.
                            val retiredCurrentSession = invalidateOrientationWindow(
                                updatedRotation,
                                resetTicket,
                                retireDetectorSession = true,
                                claimCompletion = resetCompletionHandled
                            )
                            if (retiredCurrentSession) {
                                try {
                                    recordCameraExperimentFailure(
                                        this@ProtectionService, experimentOnly, "orientation_reset_timeout",
                                        java.util.concurrent.TimeoutException("Detector session reset timed out after $CAMERA_TASK_DRAIN_TIMEOUT_MS ms"),
                                        getString(R.string.diag_log_camera_orientation_reset_timed_out, CAMERA_TASK_DRAIN_TIMEOUT_MS),
                                        windowId
                                    )
                                } catch (_: Exception) {
                                    // Timeout recovery must not depend on diagnostics.
                                }
                            }
                        }
                        orientationReset.addOnCompleteListener(java.util.concurrent.Executor { command -> command.run() }) { completed ->
                            // The timeout is only a fallback for a genuinely unfinished reset.
                            // Do not keep a delayed coroutine alive after the Task has terminated.
                            resetTimeoutJob.cancel()
                            try {
                                cameraExecutor.execute {
                                    if (!resetCompletionHandled.compareAndSet(false, true)) return@execute
                                    if (completed.isSuccessful) {
                                        val reopened = synchronized(cameraWindowStateLock) {
                                            // The reset ticket is valid only for its originating
                                            // window and current orientation reset.
                                            if (cameraWindowId == windowId &&
                                                activeImageAnalysis === imageAnalysis &&
                                                imageAnalysis.targetRotation == updatedRotation
                                            ) {
                                                val gateResult = frameAdmission.completeReset(resetTicket, true)
                                                if (gateResult == OrientationFrameAdmission.ResetResult.REOPENED) {
                                                    true
                                                } else false
                                            } else false
                                        }
                                        if (reopened) {
                                            try {
                                                cameraEvent(
                                                    DiagnosticEventIds.CAMERA_ORIENTATION_RESET_REOPENED,
                                                    mapOf(
                                                        "camera_rotation_source" to if (source == "physical device orientation") "physical" else "display",
                                                        "window_id" to windowId,
                                                        "elapsed_ms" to SystemClock.elapsedRealtime() - orientationResetRequestedAtElapsedMs
                                                    ),
                                                    getString(
                                                        R.string.diag_log_camera_orientation_reset_reopened,
                                                        getString(if (source == "physical device orientation") R.string.diag_value_camera_rotation_source_physical else R.string.diag_value_camera_rotation_source_display),
                                                        windowId,
                                                        SystemClock.elapsedRealtime() - orientationResetRequestedAtElapsedMs
                                                    )
                                                )
                                            } catch (_: Exception) {
                                                // Diagnostics must not interrupt camera analysis.
                                            }
                                        }
                                    } else {
                                        val error = completed.exception
                                            ?: IllegalStateException("ML Kit orientation reset failed")
                                        invalidateOrientationWindow(updatedRotation, resetTicket)
                                        try {
                                            recordCameraExperimentFailure(
                                                this@ProtectionService, experimentOnly, "orientation_reset",
                                                error,
                                                getString(R.string.diag_log_camera_orientation_reset_failed,
                                                    getString(if (source == "physical device orientation") R.string.diag_value_camera_rotation_source_physical else R.string.diag_value_camera_rotation_source_display),
                                                    SystemClock.elapsedRealtime() - orientationResetRequestedAtElapsedMs,
                                                    error.javaClass.simpleName,
                                                    error.message ?: ""),
                                                windowId
                                            )
                                        } catch (_: Exception) {
                                            // Rotation diagnostics must not interrupt camera analysis.
                                        }
                                    }
                                }
                            } catch (_: java.util.concurrent.RejectedExecutionException) {
                                // The camera window is already shutting down; its finalizer closes admission.
                            }
                        }
                    }
                    cameraEvent(
                        DiagnosticEventIds.CAMERA_ROTATION_UPDATED,
                        mapOf(
                            "camera_rotation_source" to if (source == "physical device orientation") "physical" else "display",
                            "window_id" to windowId,
                            "rotation" to updatedRotation
                        ),
                        getString(
                            R.string.diag_log_camera_rotation_updated,
                            getString(if (source == "physical device orientation") R.string.diag_value_camera_rotation_source_physical else R.string.diag_value_camera_rotation_source_display),
                            windowId,
                            updatedRotation
                        )
                    )
                }
            }
            val rotationListener = object : android.hardware.display.DisplayManager.DisplayListener {
                override fun onDisplayAdded(displayId: Int) = Unit
                override fun onDisplayRemoved(displayId: Int) = Unit
                override fun onDisplayChanged(displayId: Int) {
                    if (displayId != android.view.Display.DEFAULT_DISPLAY) return
                    rotationHandler.post {
                        try {
                            cameraExecutor.execute {
                                val display = rotationManager.getDisplay(displayId) ?: return@execute
                                val physicalRotation = physicalOrientationTargetRotation.get()
                                if (physicalRotation >= 0) {
                                    applyTargetRotation(physicalRotation, "physical device orientation")
                                } else {
                                    applyTargetRotation(display.rotation, "display")
                                }
                            }
                        } catch (rejected: java.util.concurrent.RejectedExecutionException) {
                            try {
                                cameraEvent(
                                    DiagnosticEventIds.CAMERA_DISPLAY_ROTATION_UPDATE_SKIPPED,
                                    mapOf("window_id" to windowId),
                                    getString(R.string.diag_log_camera_display_rotation_update_skipped, windowId)
                                )
                            } catch (_: Exception) {
                                // Diagnostics must not interrupt camera cleanup.
                            }
                        }
                    }
                }
            }
            try {
                rotationManager.registerDisplayListener(rotationListener, rotationHandler)
                displayManager = rotationManager
                displayRotationListener = rotationListener
            } catch (rotationError: Exception) {
                recordCameraExperimentFailure(
                    this, experimentOnly, "display_rotation_listener_registration", rotationError,
                    getString(R.string.diag_log_camera_display_rotation_listener_registration_failed, rotationError.javaClass.simpleName, rotationError.message ?: ""),
                    windowId
                )
            }

            val orientationListener = object : android.view.OrientationEventListener(this) {
                override fun onOrientationChanged(orientation: Int) {
                    val currentPhysicalRotation = physicalOrientationTargetRotation.get()
                        .takeIf { it >= 0 } ?: imageAnalysis.targetRotation
                    val updatedRotation = FaceOrientationRecoveryPolicy
                        .cameraTargetRotationForDeviceOrientation(orientation, currentPhysicalRotation) ?: return
                    val previousRequestedRotation = physicalOrientationTargetRotation.getAndSet(updatedRotation)
                    val changedFromKnownDirection = if (previousRequestedRotation >= 0) {
                        previousRequestedRotation != updatedRotation
                    } else {
                        // The first sensor sample establishes the physical baseline;
                        // only count it as a transition when it differs from bind-time
                        // CameraX orientation.
                        imageAnalysis.targetRotation != updatedRotation
                    }
                    if (changedFromKnownDirection) {
                        physicalOrientationEventGeneration.incrementAndGet()
                        // Close admission synchronously: queued A→B→A updates must not
                        // leave a frame window open in an obsolete coordinate space.
                        synchronized(cameraWindowStateLock) {
                            if (cameraWindowId == windowId && activeImageAnalysis === imageAnalysis) {
                                frameAdmission.requestRotation(updatedRotation)
                            }
                        }
                    }
                    rotationHandler.post {
                        try {
                            cameraExecutor.execute {
                                // Coalesce queued sensor events: apply the newest requested
                                // orientation, not a stale value captured by an older callback.
                                val latestRotation = physicalOrientationTargetRotation.get()
                                if (latestRotation >= 0) {
                                    applyTargetRotation(latestRotation, "physical device orientation")
                                }
                            }
                        } catch (rejected: java.util.concurrent.RejectedExecutionException) {
                            try {
                                cameraEvent(
                                    DiagnosticEventIds.CAMERA_PHYSICAL_ORIENTATION_UPDATE_SKIPPED,
                                    mapOf("window_id" to windowId),
                                    getString(R.string.diag_log_camera_physical_orientation_update_skipped, windowId)
                                )
                            } catch (_: Exception) {
                                // Diagnostics must not interrupt camera cleanup.
                            }
                        }
                    }
                }
            }
            try {
                if (orientationListener.canDetectOrientation()) {
                    orientationListener.enable()
                    orientationEventListener = orientationListener
                    cameraEvent(
                        DiagnosticEventIds.CAMERA_PHYSICAL_ORIENTATION_LISTENER_ENABLED,
                        mapOf("window_id" to windowId),
                        getString(R.string.diag_log_camera_physical_orientation_listener_enabled, windowId)
                    )
                } else {
                    cameraEvent(
                        DiagnosticEventIds.CAMERA_PHYSICAL_ORIENTATION_LISTENER_UNAVAILABLE,
                        emptyMap<String, Any?>(),
                        getString(R.string.diag_log_camera_physical_orientation_listener_unavailable)
                    )
                }
            } catch (orientationError: Exception) {
                recordCameraExperimentFailure(
                    this, experimentOnly, "physical_orientation_listener_registration", orientationError,
                    getString(R.string.diag_log_camera_physical_orientation_listener_registration_failed, orientationError.javaClass.simpleName, orientationError.message ?: ""),
                    windowId
                )
            }

            imageAnalysis.setAnalyzer(cameraExecutor) { proxy ->
                analyzeFrame(proxy, windowId, frameAdmission, experimentOnly, exposureControllerRef)
            }
            // Provider initialization may finish at the same time that the
            // screen/foreground state invalidates this window. Re-check both
            // coroutine cancellation and the window token immediately before
            // the main-thread bind so an obsolete window cannot acquire CameraX.
            currentCoroutineContext().ensureActive()
            val windowStillEligible = synchronized(cameraWindowStateLock) {
                windowId == cameraWindowId &&
                    cameraWindowAcceptingFrames &&
                    screenInteractive &&
                    (experimentOnly || targetAppForeground == true) &&
                    (!experimentOnly || (isExperimentCameraOwnerActive(cameraLifecycleOwner) && canRunExperimentCamera(this))) &&
                    !isKeyguardLockedSafely() &&
                    !triggered.get()
            }
            if (!windowStillEligible) {
                throw CancellationException("Camera window was invalidated before CameraX bind")
            }
            cameraEvent(
                DiagnosticEventIds.CAMERA_BINDING_FRONT_CAMERA,
                emptyMap<String, Any?>(),
                getString(R.string.diag_log_camera_binding_front_camera)
            )
            val bindStartedAtElapsedMs = SystemClock.elapsedRealtime()
            val boundCamera = withContext(Dispatchers.Main) {
                resolvedProvider.bindToLifecycle(
                    cameraLifecycleOwner,
                    CameraSelector.DEFAULT_FRONT_CAMERA,
                    imageAnalysis
                )
            }
            val bindCompletedAtElapsedMs = SystemClock.elapsedRealtime()
            cameraEvent(
                DiagnosticEventIds.CAMERA_STARTUP_TIMING,
                mapOf(
                    "detector_reset_ms" to detectorResetCompletedAtElapsedMs - detectorResetStartedAtElapsedMs,
                    "provider_wait_ms" to providerReadyAtElapsedMs - providerRequestAtElapsedMs,
                    "bind_wait_ms" to bindStartedAtElapsedMs - providerReadyAtElapsedMs,
                    "bind_duration_ms" to bindCompletedAtElapsedMs - bindStartedAtElapsedMs,
                    "startup_total_ms" to bindCompletedAtElapsedMs - providerRequestAtElapsedMs,
                    "still_delay_ms" to if (stillSince > 0L) providerRequestAtElapsedMs - stillSince else -1L
                ),
                getString(
                    R.string.diag_log_camera_startup_timing,
                    detectorResetCompletedAtElapsedMs - detectorResetStartedAtElapsedMs,
                    providerReadyAtElapsedMs - providerRequestAtElapsedMs,
                    bindStartedAtElapsedMs - providerReadyAtElapsedMs,
                    bindCompletedAtElapsedMs - bindStartedAtElapsedMs,
                    bindCompletedAtElapsedMs - providerRequestAtElapsedMs,
                    if (stillSince > 0L) providerRequestAtElapsedMs - stillSince else -1L
                )
            )
            val createdExposureController = try {
                CameraExposureController(boundCamera) { message ->
                    if (shouldCollectVerboseCameraDiagnostics()) {
                        cameraVerboseEvent(
                            DiagnosticEventIds.CAMERA_EXPOSURE_DIAGNOSTIC,
                            mapOf("detail" to message),
                            message
                        )
                    }
                }
            } catch (exposureError: Exception) {
                try {
                    recordCameraExperimentFailure(
                        this@ProtectionService, experimentOnly, "exposure_initialization", exposureError,
                        getString(R.string.diag_log_camera_exposure_initialization_failed, exposureError.javaClass.simpleName, exposureError.message ?: ""),
                        windowId
                    )
                } catch (_: Exception) {
                    // Exposure diagnostics must not block formal face detection.
                }
                null
            }
            exposureControllerRef.set(createdExposureController)
            activeExposureController = createdExposureController
            if (experimentOnly) experimentCameraStatus.value = "摄像头已启动，等待首帧识别"
            cameraEvent(
                DiagnosticEventIds.CAMERA_EXPERIMENT_BOUND,
                emptyMap<String, Any?>(),
                getString(if (experimentOnly) R.string.diag_log_camera_experiment_bound else R.string.diag_log_camera_formal_bound)
            )

            val windowStartedAtElapsedMs = SystemClock.elapsedRealtime()
            while (
                SystemClock.elapsedRealtime() - windowStartedAtElapsedMs < CAMERA_WINDOW_MS &&
                !awakeConfirmedInWindow &&
                !sleepCandidateInWindow &&
                !triggered.get() &&
                !cameraWindowInvalidated.get() &&
                (!experimentOnly || (isExperimentCameraOwnerActive(cameraLifecycleOwner) && canRunExperimentCamera(this)))
            ) {
                delay(50L)
            }
            // The timestamp and admission cutoff share the same lock. A frame
            // admitted before this point belongs to the window; a later callback
            // is rejected and cannot extend the observation past its deadline.
            val windowEndedAtElapsedMs = synchronized(cameraWindowStateLock) {
                if (cameraWindowId == windowId) cameraWindowAcceptingFrames = false
                SystemClock.elapsedRealtime()
            }
            val endedEarlyForAwake = awakeConfirmedInWindow
            val endedEarlyForSleepCandidate = sleepCandidateInWindow
            val endReason = when {
                experimentOnly -> "experiment"
                endedEarlyForAwake -> "awake"
                endedEarlyForSleepCandidate -> "sleep"
                else -> "timeout"
            }
            cameraEvent(
                DiagnosticEventIds.CAMERA_ANALYSIS_ENDED,
                mapOf(
                    "camera_end_reason" to endReason,
                    "duration_ms" to windowEndedAtElapsedMs - windowStartedAtElapsedMs
                ),
                getString(
                    R.string.diag_log_camera_analysis_ended,
                    getString(when {
                        experimentOnly -> R.string.diag_value_camera_end_reason_experiment
                        endedEarlyForAwake -> R.string.diag_value_camera_end_reason_awake
                        endedEarlyForSleepCandidate -> R.string.diag_value_camera_end_reason_sleep
                        else -> R.string.diag_value_camera_end_reason_timeout
                    }),
                    windowEndedAtElapsedMs - windowStartedAtElapsedMs
                )
            )
            // Stop new frames first, then wait boundedly for leases on the active
            // detector session. Retired sessions may still finish independently;
            // their Tasks cannot contribute results to this window.
            withContext(NonCancellable + Dispatchers.Main) {
                val closingExposureController = exposureControllerRef.get()
                runCameraCleanupStep("capture_window_exposure_summary") {
                    exposureSummary = closingExposureController?.summary()
                }
                runCameraCleanupStep("close_window_exposure_controller") {
                    closingExposureController?.close()
                }
                if (activeExposureController === closingExposureController) activeExposureController = null
                // Capture callbacks close over this local variable. Release the closed
                // controller even if CameraX later rejects use-case unbinding.
                exposureControllerRef.set(null)
                analysisDetached = analysis?.let { useCase ->
                    runCameraCleanupStep("clear_window_analyzer") {
                        useCase.clearAnalyzer()
                    }
                    val analysisUnbound = runCameraCleanupStep("unbind_window_use_cases") {
                        provider?.let { cameraProvider ->
                            cameraProvider.unbind(useCase)
                        } ?: throw IllegalStateException("Window camera provider reference is unavailable")
                    }
                    // Unbind is the decisive CameraX detachment boundary. A
                    // clearAnalyzer failure is logged, but cannot keep an already-
                    // unbound use case marked as active or block executor shutdown.
                    if (analysisUnbound) {
                        if (activeImageAnalysis === useCase) activeImageAnalysis = null
                        if (activeCameraProvider === provider) activeCameraProvider = null
                    }
                    analysisUnbound
                } ?: true
            }
            // Both detach operations are attempted independently. A failed
            // unbind is retried in finally and cannot skip the in-flight task drain.
            val activeSessionLeasesDrained = withTimeoutOrNull(CAMERA_TASK_DRAIN_TIMEOUT_MS) {
                while (detectorSessions.activeLeaseCount() != 0) delay(25L)
                true
            } ?: false
            if (!activeSessionLeasesDrained) {
                cameraTaskDrainTimedOutInWindow = true
                detectorSessions.retireActive()
            }
            synchronized(cameraWindowStateLock) {
                if (cameraWindowId == windowId) {
                    cameraWindowAcceptingFrames = false
                    cameraWindowId++
                }
            }
            val coverageMs = if (firstSuccessfulFrameArrivalElapsedMs > 0L) {
                lastSuccessfulFrameArrivalElapsedMs - firstSuccessfulFrameArrivalElapsedMs
            } else {
                0L
            }
            val leadingGapMs = if (firstSuccessfulFrameArrivalElapsedMs > 0L) {
                firstSuccessfulFrameArrivalElapsedMs - windowStartedAtElapsedMs
            } else {
                Long.MAX_VALUE
            }
            val trailingGapMs = if (lastSuccessfulFrameArrivalElapsedMs > 0L) {
                windowEndedAtElapsedMs - lastSuccessfulFrameArrivalElapsedMs
            } else {
                Long.MAX_VALUE
            }
            val maximumWindowGapMs = maxOf(maxSuccessfulFrameGapMs, leadingGapMs, trailingGapMs)
            val windowValid = !cameraWindowInvalidated.get() &&
                analyzedFrameCount >= MIN_VALID_ANALYZED_FRAMES &&
                coverageMs >= MIN_VALID_ANALYSIS_COVERAGE_MS &&
                maximumWindowGapMs <= MAX_VALID_ANALYSIS_FRAME_GAP_MS &&
                !cameraTaskDrainTimedOutInWindow
            if (experimentOnly) {
                cameraEvent(
                    DiagnosticEventIds.EXPERIMENT_CAMERA_SESSION_ENDED,
                    mapOf(
                        "window_id" to windowId,
                        "duration_ms" to windowEndedAtElapsedMs - windowStartedAtElapsedMs
                    ),
                    getString(R.string.diag_log_experiment_camera_session_ended, windowId, windowEndedAtElapsedMs - windowStartedAtElapsedMs)
                )
            } else if (shouldCollectVerboseCameraDiagnostics()) {
                cameraRecord(
                    this,
                    "camera window #$windowId summary: valid=$windowValid verboseCameraDiagnostics=${shouldCollectVerboseCameraDiagnostics()} frames=$analyzedFrameCount " +
                        "analyzeEntries=$analyzeFrameEntryCountInWindow " +
                        "drops(staleCallbacksTotal=${staleAnalyzerCallbackCount.get()},triggered=$triggeredDropCountInWindow,screenOff=$screenOffDropCountInWindow,targetBackground=$targetForegroundDropCountInWindow) " +
                        "detectorUnavailable=$detectorUnavailableCountInWindow imageNull=$imageNullCountInWindow " +
                        "admissionDrops(orientationReset=$orientationResetDropCountInWindow,detectorBusy=$detectorBusyDropCountInWindow) " +
                        "mlKit(submitted=$mlKitSubmittedCountInWindow,success=$mlKitSuccessCountInWindow,failed=$mlKitFailureCountInWindow,complete=$mlKitCompleteCountInWindow) " +
                        "performance(maxInFlight=$maxInFlightDetectorTasksInWindow,recoveryFrames=$recoveryFramesInWindow,totalRecoveryAttempts=$totalRecoveryAttemptsInWindow,avgMlKitMs=${if (mlKitSuccessCountInWindow > 0) totalMlKitNanosInWindow / mlKitSuccessCountInWindow / 1_000_000.0 else 0.0}) " +
                        "framesWithFace=$framesWithFaceInWindow " +
                        "coverageMs=$coverageMs maxGapMs=$maximumWindowGapMs drainTimeout=$cameraTaskDrainTimedOutInWindow " +
                        "faceMissing=$faceMissingFramesInWindow validationRejected=$validationRejectedFramesInWindow " +
                        "faceCandidates=$faceCandidatesInWindow reject(invalidFrameDimensions=$rejectedInvalidFrameDimensionsInWindow,invalidFaceBounds=$rejectedInvalidFaceBoundsInWindow,boundsOutside=$rejectedFaceBoundsOutsideImageInWindow,boundsExceed=$rejectedFaceBoundsExceedImageInWindow,tooSmall=$rejectedFaceTooSmallInWindow) " +
                        "openFrames=$bothEyesOpenFramesInWindow closedEyeFrames=$closedEyeFramesInWindow validEyeFrames=$reliableEyeFramesInWindow unknownEyeFrames=$unknownEyeFramesInWindow " +
                        "recognitionQuality(faceFramePct=${if (analyzedFrameCount > 0) String.format(java.util.Locale.US, "%.1f", framesWithFaceInWindow.toFloat() / analyzedFrameCount * 100f) else "0.0"}," +
                        "validBilateralEyePct=${if (analyzedFrameCount > 0) String.format(java.util.Locale.US, "%.1f", reliableEyeFramesInWindow.toFloat() / analyzedFrameCount * 100f) else "0.0"}) " +
                        "unknownCause(noFace=$unknownNoFaceFramesInWindow,faceRejected=$unknownFaceRejectedFramesInWindow,noUniqueTarget=$unknownNoUniqueTargetFramesInWindow,eyeProbabilityInvalid=$unknownEyeProbabilityInvalidFramesInWindow,other=$unknownOtherFramesInWindow) " +
                        "awakeRatio=${if (reliableEyeFramesInWindow > 0) String.format(java.util.Locale.US, "%.1f", bothEyesOpenFramesInWindow.toFloat() / reliableEyeFramesInWindow * 100f) else "0.0"}% " +
                        "unknownRatio=${if (reliableEyeFramesInWindow + unknownEyeFramesInWindow > 0) String.format(java.util.Locale.US, "%.1f", unknownEyeFramesInWindow.toFloat() / (reliableEyeFramesInWindow + unknownEyeFramesInWindow) * 100f) else "100.0"}% " +
                        "lastLeft=$lastLeftEyeProbabilityInWindow lastRight=$lastRightEyeProbabilityInWindow " +
                        "awakeAtWindowEnd=$awakeConfirmedInWindow thresholds=${SharedMlKitDetectionCore.LEFT_EYE_OPEN_THRESHOLD}/${SharedMlKitDetectionCore.RIGHT_EYE_OPEN_THRESHOLD}"
                )
            } else {
                cameraRecord(
                    this,
                    "camera window #$windowId: valid=$windowValid frames=$analyzedFrameCount " +
                        "faceFrames=$framesWithFaceInWindow validEyeFrames=$reliableEyeFramesInWindow " +
                        "unknownFrames=$unknownEyeFramesInWindow awakeConfirmed=$awakeConfirmedInWindow sleepCandidate=$sleepCandidateInWindow " +
                        "firstMlKitResultMs=${if (firstMlKitResultCompletedAtElapsedMs > 0L) firstMlKitResultCompletedAtElapsedMs - windowStartedAtElapsedMs else -1L} " +
                        "firstAcceptedFaceMs=${if (firstAcceptedFaceResultElapsedMs > 0L) firstAcceptedFaceResultElapsedMs - windowStartedAtElapsedMs else -1L} " +
                        "coverageMs=$coverageMs maxGapMs=$maximumWindowGapMs"
                )
            }
            if (shouldCollectVerboseCameraDiagnostics()) {
                cameraVerboseEvent(
                    DiagnosticEventIds.CAMERA_EXPOSURE_WINDOW_SUMMARY,
                    mapOf("exposure_summary" to exposureSummary),
                    getString(R.string.diag_log_camera_exposure_window_summary, exposureSummary ?: getString(R.string.diag_value_unavailable))
                )
            }
            CameraWindowResult(
                analysisWindowValid = windowValid,
                awakeConfirmed = awakeConfirmedInWindow,
                sleepCandidate = sleepCandidateInWindow
            )
        } catch (cancelled: CancellationException) {
            cameraEvent(
                DiagnosticEventIds.CAMERA_WINDOW_CANCELLED,
                mapOf("window_id" to windowId, "exception_message" to (cancelled.message ?: "")),
                getString(R.string.diag_log_camera_window_cancelled, windowId, cancelled.message ?: "")
            )
            throw cancelled
        } catch (e: Exception) {
            recordCameraExperimentFailure(
                this, experimentOnly, "camera_window", e,
                getString(R.string.diag_log_camera_window_failed, windowId, e.javaClass.simpleName, e.message ?: ""),
                windowId
            )
            throw e
        } finally {
            // Close frame admission and invalidate the window before unregistering.
            // Any already-posted rotation callback will then fail its window-token check.
            synchronized(cameraWindowStateLock) {
                if (cameraWindowId == windowId) {
                    cameraWindowAcceptingFrames = false
                    cameraWindowId++
                }
            }
            // Close the per-window orientation gate on every exit path, including
            // exceptions and cancellation before normal cleanup. Late ML Kit reset
            // completions must never reopen a torn-down camera window.
            frameAdmissionForCleanup?.close()

            // Disable physical-orientation callbacks before detaching the analyzer so
            // no late sensor event can retarget a later camera window.
            orientationEventListener?.let { listener ->
                runCameraCleanupStep("disable_physical_device_orientation_listener") {
                    listener.disable()
                }
            }
            orientationEventListener = null

            // Unregister before camera teardown; no stale callback may retarget a later window.
            val rotationManager = displayManager
            val rotationListener = displayRotationListener
            if (rotationManager != null && rotationListener != null) {
                runCameraCleanupStep("unregister_display_rotation_listener") {
                    rotationManager.unregisterDisplayListener(rotationListener)
                }
            }
            displayRotationListener = null
            displayManager = null

            withContext(NonCancellable + Dispatchers.Main) {
                val closingExposureController = exposureControllerRef.get()
                if (closingExposureController != null) {
                    if (exposureSummary == null) {
                        runCameraCleanupStep("capture_window_exposure_summary_in_finally") {
                            exposureSummary = closingExposureController.summary()
                        }
                    }
                    runCameraCleanupStep("close_window_exposure_controller_in_finally") {
                        closingExposureController.close()
                    }
                    if (activeExposureController === closingExposureController) activeExposureController = null
                    // A failed unbind may retain the use case and its capture callback.
                    // Do not let that callback retain the already-closed controller.
                    exposureControllerRef.set(null)
                }
                if (!analysisDetached) {
                    analysis?.let { useCase ->
                        runCameraCleanupStep("clear_window_analyzer_in_finally") { useCase.clearAnalyzer() }
                        val analysisUnbound = runCameraCleanupStep("unbind_window_analysis_in_finally") {
                            provider?.unbind(useCase)
                                ?: throw IllegalStateException("Window camera provider reference is unavailable")
                        }
                        if (analysisUnbound) {
                            if (activeImageAnalysis === useCase) activeImageAnalysis = null
                            if (activeCameraProvider === provider) activeCameraProvider = null
                        }
                    }
                }
            }
            withContext(NonCancellable) {
                val activeSessionLeasesDrained = withTimeoutOrNull(CAMERA_TASK_DRAIN_TIMEOUT_MS) {
                    while (detectorSessions.activeLeaseCount() != 0) delay(25L)
                    true
                } ?: false
                if (!activeSessionLeasesDrained) detectorSessions.retireActive()
            }
            if (experimentOnly) {
                runCameraCleanupStep("flush_experiment_camera_diagnostics") {
                    SleepMateLog.flushExperimentCameraBatch(this@ProtectionService)
                }
            }
        }
    }

    // CameraX cleanup steps are independent: one failing operation must not
    // prevent unbinding, draining in-flight detector tasks, or closing the detector.
    private fun runCameraCleanupStep(label: String, action: () -> Unit): Boolean {
        return try {
            action()
            true
        } catch (error: Exception) {
            SleepMateLog.addStructuredCritical(this@ProtectionService, eventId = DiagnosticEventIds.SERVICE_OPERATION_FAILED, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("operation" to "camera_cleanup_step", "step" to label, "exception_class" to error.javaClass.simpleName, "exception_message" to (error.message ?: "")))
            false
        }
    }

    // A detector task outlives the coroutine that opened the camera window. Keep
    // the detector and its executor alive until every submitted ML Kit Task completes.
    private fun beginDetectorTask(): DetectorSessionPool.Lease<SharedMlKitDetectionCore>? =
        synchronized(detectorLock) {
            if (detectorClosing) return@synchronized null
            val lease = detectorSessions.acquireOrCreate {
                SharedMlKitDetectionCore(applicationContext)
            } ?: return@synchronized null
            val inFlight = inFlightDetectorTasks.incrementAndGet()
            if (inFlight > maxInFlightDetectorTasksInWindow) maxInFlightDetectorTasksInWindow = inFlight
            lease
        }

    /**
     * Reset is itself a session-owned operation. Its lease is released only when
     * the underlying reset Task completes, including after the caller times out.
     */
    private fun submitDetectorSessionReset(): com.google.android.gms.tasks.Task<Void>? =
        synchronized(detectorLock) {
            if (detectorClosing) return@synchronized null
            val lease = detectorSessions.acquireOrCreate {
                SharedMlKitDetectionCore(applicationContext)
            } ?: return@synchronized null
            val task = try {
                lease.resource.resetSessionAsync()
            } catch (error: Throwable) {
                lease.close()
                throw error
            }
            try {
                task.addOnCompleteListener(java.util.concurrent.Executor { command -> command.run() }) {
                    lease.close()
                }
            } catch (registrationError: Throwable) {
                // Retry with the Task API's default completion executor. The first
                // registration normally uses an inline executor, but an exceptional
                // registration failure should not permanently pin a completed reset
                // lease when the platform can still accept a main-thread callback.
                var fatalRegistrationError = registrationError as? Error
                try {
                    task.addOnCompleteListener { lease.close() }
                } catch (fallbackError: Throwable) {
                    if (fatalRegistrationError == null) {
                        fatalRegistrationError = fallbackError as? Error
                    }
                    // Never release a lease while the reset may still be running.
                    // If both registrations fail, retain it as a bounded safety barrier.
                    if (task.isComplete) lease.close()
                }
                // Cleanup remains scheduled where possible, but fatal VM/runtime
                // failures must still reach the service's fatal-error path.
                fatalRegistrationError?.let { throw it }
            }
            task
        }

    // Reject obvious false-positive boxes without requiring a fixed screen position,
    // frontal pose, or a particular face size. A profile may expose only one eye;
    // at least one eye landmark plus a nose or mouth landmark is therefore enough.
    private fun finishDetectorTask(lease: DetectorSessionPool.Lease<SharedMlKitDetectionCore>?) {
        // Every admitted frame reserves once and releases through its once-guarded
        // terminal path; the pre-submission failure path can release only once as well.
        inFlightDetectorTasks.decrementAndGet()
        try {
            lease?.close()
        } finally {
            // A fatal detector-close error must not skip the independent camera
            // executor shutdown gate after the final in-flight task is released.
            closeDetectorIfIdle()
        }
    }

    private fun closeDetectorIfIdle() {
        synchronized(detectorLock) {
            if (!detectorClosing) return
            // Retire detector sessions now. Outstanding leases keep their cores alive
            // until their Tasks reach terminal state; executor shutdown remains gated below.
            // A fatal close error must not skip the independent executor shutdown.
            var fatalCleanupError: Throwable? = null
            try {
                detectorSessions.closeAll()
            } catch (error: Throwable) {
                fatalCleanupError = error
            }
            // shutdown() drains callbacks already queued before detachment, but
            // must not reject callbacks CameraX may still enqueue while an active
            // use case is failing to detach from the destroyed lifecycle.
            try {
                val executorCanStop = shouldShutdownCameraExecutor(
                    inFlightDetectorTasks = inFlightDetectorTasks.get(),
                    cameraAnalysisDetached = activeImageAnalysis == null
                )
                if (executorCanStop && !cameraExecutor.isShutdown) {
                    runCameraCleanupStep("shutdown_camera_executor") {
                        cameraExecutor.shutdown()
                    }
                }
            } catch (error: Throwable) {
                val previous = fatalCleanupError
                if (previous == null) fatalCleanupError = error
                else if (previous !== error) previous.addSuppressed(error)
            }
            fatalCleanupError?.let { throw it }
        }
    }

    private fun resetOpenEyeConfirmationLocked(preserveAwakeConfirmation: Boolean = false) {
        // Per-frame state is not accumulated across frames. Preserve an already
        // confirmed window when an asynchronous technical failure occurs.
        if (!preserveAwakeConfirmation) awakeConfirmedInWindow = false
    }

    private fun resetEyeEvidenceAfterTechnicalFailureLocked() {
        // A failed frame is not UNKNOWN eye evidence. Break the accumulated
        // sequence so CLOSED frames around a technical failure cannot combine.
        eyeEvidenceEpochInWindow++
        lastTargetEvidenceGenerationInWindow = null
        awakeEvidenceReliableFramesInWindow = 0
        awakeEvidenceUnknownFramesInWindow = 0
        awakeEvidenceOpenFramesInWindow = 0
        awakeEvidenceClosedFramesInWindow = 0
        firstAwakeEvidenceFrameAtElapsedMs = 0L
        lastAwakeEvidenceFrameAtElapsedMs = 0L
        sleepCandidateInWindow = false
    }

    private fun buildCameraInputDiagnostic(proxy: ImageProxy): String {
        val planes = proxy.planes
        val planeLayout = planes.mapIndexed { index, plane ->
            "p$index(rowStride=${plane.rowStride},pixelStride=${plane.pixelStride},limit=${plane.buffer.limit()})"
        }.joinToString("|")
        val yPlane = if (proxy.format == android.graphics.ImageFormat.YUV_420_888) planes.firstOrNull() else null
        val lumaSummary = if (proxy.format != android.graphics.ImageFormat.YUV_420_888) {
            "skipped_non_yuv_420_888"
        } else if (yPlane == null) {
            "unavailable"
        } else {
            val buffer = yPlane.buffer.duplicate()
            val xStep = maxOf(1, proxy.width / 16)
            val yStep = maxOf(1, proxy.height / 12)
            var minimum = 255
            var maximum = 0
            var sum = 0L
            var sumSquares = 0L
            var samples = 0
            for (y in 0 until proxy.height step yStep) {
                for (x in 0 until proxy.width step xStep) {
                    val offset = y * yPlane.rowStride + x * yPlane.pixelStride
                    if (offset >= 0 && offset < buffer.limit()) {
                        val value = buffer.get(offset).toInt() and 0xFF
                        minimum = minOf(minimum, value)
                        maximum = maxOf(maximum, value)
                        sum += value.toLong()
                        sumSquares += value.toLong() * value.toLong()
                        samples++
                    }
                }
            }
            val mean = if (samples > 0) sum.toDouble() / samples else 0.0
            val variance = if (samples > 0) {
                (sumSquares.toDouble() / samples - mean * mean).coerceAtLeast(0.0)
            } else {
                0.0
            }
            val standardDeviation = kotlin.math.sqrt(variance)
            "samples=$samples,min=$minimum,max=$maximum,mean=${String.format(java.util.Locale.US, "%.1f", mean)}," +
                "stddev=${String.format(java.util.Locale.US, "%.1f", standardDeviation)}"
        }
        val rotation = proxy.imageInfo.rotationDegrees
        val orientedWidth = if (rotation == 90 || rotation == 270) proxy.height else proxy.width
        val orientedHeight = if (rotation == 90 || rotation == 270) proxy.width else proxy.height
        val configurationOrientation = when (resources.configuration.orientation) {
            android.content.res.Configuration.ORIENTATION_LANDSCAPE -> "LANDSCAPE"
            android.content.res.Configuration.ORIENTATION_PORTRAIT -> "PORTRAIT"
            else -> "UNDEFINED"
        }
        val displayRotation = (getSystemService(Context.WINDOW_SERVICE) as? android.view.WindowManager)?.defaultDisplay?.rotation ?: -1
        return "camera input diagnostic: configOrientation=$configurationOrientation displayRotation=$displayRotation " +
            "size=${proxy.width}x${proxy.height} orientedSize=${orientedWidth}x${orientedHeight} " +
            "rotation=$rotation timestampNs=${proxy.imageInfo.timestamp} cropRect=${proxy.cropRect.toShortString()} " +
            "format=${proxy.format} planes=${planes.size} planeLayout=$planeLayout yLuma={$lumaSummary}"
    }

    @androidx.annotation.OptIn(markerClass = [androidx.camera.core.ExperimentalGetImage::class])
    private fun captureExperimentFrameBitmap(proxy: ImageProxy, experimentOnly: Boolean): Bitmap? {
        // Formal protection must never pay for or publish experiment preview frames.
        // Also reject late experiment callbacks after formal protection takes over.
        if (!experimentOnly || !canRunExperimentCamera(this) || experimentLifecycleOwner == null) return null
        val now = SystemClock.elapsedRealtime()
        if (now - lastExperimentBitmapCaptureAtElapsedMs < 200L) return null
        lastExperimentBitmapCaptureAtElapsedMs = now

        var ownedBitmap: Bitmap? = null
        try {
            var bitmap = proxy.toBitmap()
            ownedBitmap = bitmap
            val rotation = normalizeCameraRotationDegrees(proxy.imageInfo.rotationDegrees)
            if (rotation != 0) {
                val rotated = Bitmap.createBitmap(
                    bitmap,
                    0,
                    0,
                    bitmap.width,
                    bitmap.height,
                    Matrix().apply { postRotate(rotation.toFloat()) },
                    true
                )
                if (rotated !== bitmap) {
                    bitmap.recycle()
                    bitmap = rotated
                    ownedBitmap = bitmap
                }
            }
            val scale = minOf(1f, 640f / maxOf(bitmap.width, bitmap.height).toFloat())
            val scaledWidth = (bitmap.width * scale).toInt().coerceAtLeast(1)
            val scaledHeight = (bitmap.height * scale).toInt().coerceAtLeast(1)
            if (scaledWidth != bitmap.width || scaledHeight != bitmap.height) {
                val scaled = Bitmap.createScaledBitmap(bitmap, scaledWidth, scaledHeight, true)
                if (scaled !== bitmap) {
                    bitmap.recycle()
                    bitmap = scaled
                    ownedBitmap = bitmap
                }
            }
            return bitmap
        } catch (_: Exception) {
            ownedBitmap?.recycle()
            return null
        } catch (_: OutOfMemoryError) {
            ownedBitmap?.recycle()
            return null
        }
    }

    @androidx.annotation.OptIn(markerClass = [androidx.camera.core.ExperimentalGetImage::class])
    private fun analyzeFrame(
        proxy: ImageProxy,
        windowId: Long,
        orientationAdmission: OrientationFrameAdmission,
        experimentOnly: Boolean,
        exposureControllerRef: AtomicReference<CameraExposureController?>
    ) {
        val cameraVerboseEvent: (String, Map<String, *>, String) -> Unit = { eventId, arguments, fallbackMessage ->
            if (experimentOnly) {
                SleepMateLog.addExperimentCameraVerboseStructured(
                    this,
                    eventId = eventId,
                    category = if (eventId == DiagnosticEventIds.CAMERA_FACE_BOX ||
                        eventId == DiagnosticEventIds.CAMERA_UNKNOWN_EYE_CAUSE ||
                        eventId == DiagnosticEventIds.CAMERA_EYE_FRAME_DIAGNOSTIC ||
                        eventId == DiagnosticEventIds.CAMERA_EYE_DECISION_EVIDENCE
                    ) DiagnosticEventCategories.EYES else DiagnosticEventCategories.CAMERA_EXPERIMENT,
                    arguments = arguments
                )
            } else {
                SleepMateLog.addVerbose(this, fallbackMessage)
            }
        }

        // Analyzer callbacks and display-rotation boundaries share cameraExecutor.
        // Capture the epoch before submission; late Task callbacks from an older
        // epoch are ignored while their resources are still released normally.
        // A keyguard transition can occur between foreground polling ticks while
        // the display remains interactive. Recheck at frame admission so a stale
        // foreground snapshot cannot feed ML Kit from the lock screen.
        val keyguardLocked = isKeyguardLockedSafely()
        // Screen broadcasts update the cached state, but can arrive after a queued
        // analyzer callback. Confirm the system's live interactive state as well.
        val deviceInteractive = try {
            (getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive ?: false
        } catch (_: Exception) {
            false
        }
        val proxyClosed = AtomicBoolean(false)
        val detectorTaskFinished = AtomicBoolean(false)
        // Success, failure, and partial listener-registration failure share one result gate.
        val frameResultHandled = AtomicBoolean(false)

        // Admission and window invalidation share one lock. A callback must
        // either reserve its in-flight detector reference while its window is
        // current, or be rejected as stale. This closes the check-then-submit
        // gap where an old analyzer callback could submit after session reset.
        var admittedDetectorLease: DetectorSessionPool.Lease<SharedMlKitDetectionCore>? = null
        val admission = try {
            synchronized(cameraWindowStateLock) {
                if (windowId != cameraWindowId) {
                    // A stale callback belongs to neither the old completed summary nor
                    // the new active window. Track it globally without touching window counters.
                    CameraFrameAdmission(
                        dropReason = "stale_window",
                        detector = null,
                        frameEntryCount = 0,
                        staleCallbackCount = staleAnalyzerCallbackCount.incrementAndGet(),
                        activeWindowId = cameraWindowId
                    )
                } else if (!cameraWindowAcceptingFrames) {
                    CameraFrameAdmission(
                        dropReason = "window_closed",
                        detector = null,
                        frameEntryCount = 0
                    )
                } else {
                    analyzeFrameEntryCountInWindow++
                    val frameEntryCount = analyzeFrameEntryCountInWindow
                    val orientationAdmissionGeneration =
                        orientationAdmission.tryBeginFrame(activeImageAnalysis?.targetRotation ?: -1)
                    val dropReason = when {
                        orientationAdmissionGeneration == null -> "orientation_reset"
                        triggered.get() -> "protection_triggered"
                        !screenInteractive || !deviceInteractive -> "screen_off"
                        experimentOnly && (!canRunExperimentCamera(this@ProtectionService) || experimentLifecycleOwner == null) -> "experiment_owner_inactive"
                        (!experimentOnly && !shouldAdmitForegroundCameraFrame(
                            screenInteractive = screenInteractive,
                            deviceInteractive = deviceInteractive,
                            targetAppForeground = targetAppForeground == true,
                            keyguardLocked = keyguardLocked
                        )) || (experimentOnly && keyguardLocked) -> "target_not_foreground"
                        // Keep single-flight sampling: do not queue stale camera frames behind an unfinished inference.
                        detectorSessions.activeLeaseCount() > 0 -> "detector_busy"
                        else -> null
                    }
                    if (dropReason != null) {
                        when (dropReason) {
                            "orientation_reset" -> orientationResetDropCountInWindow++
                            "detector_busy" -> detectorBusyDropCountInWindow++
                            "protection_triggered" -> triggeredDropCountInWindow++
                            "screen_off" -> screenOffDropCountInWindow++
                            "target_not_foreground" -> targetForegroundDropCountInWindow++
                        }
                        CameraFrameAdmission(dropReason, null, frameEntryCount)
                    } else {
                        val detectorLease = beginDetectorTask()
                        admittedDetectorLease = detectorLease
                        CameraFrameAdmission(
                            dropReason = null,
                            detector = detectorLease?.resource,
                            frameEntryCount = frameEntryCount,
                            detectorLease = detectorLease,
                            // Capture arrival while admission and window cutoff share
                            // cameraWindowStateLock; otherwise a paused analyzer could
                            // timestamp an already-admitted frame after window end.
                            frameArrivalElapsedMs = SystemClock.elapsedRealtime(),
                            orientationAdmissionGeneration = orientationAdmissionGeneration,
                            eyeEvidenceEpoch = eyeEvidenceEpochInWindow
                        )
                    }
                }
            }
        } catch (error: Throwable) {
            // Detector construction/admission happens before the main frame try.
            // If it fails, close the proxy and undo any reservation made before
            // an allocation failure while constructing the admission record.
            try {
                admittedDetectorLease?.let { lease ->
                    runCameraCleanupStep("release_detector_lease_after_admission_failure") {
                        finishDetectorTask(lease)
                    }
                }
            } finally {
                runCameraCleanupStep("close_image_proxy_after_admission_failure") {
                    proxy.close()
                }
            }
            synchronized(cameraWindowStateLock) {
                if (windowId == cameraWindowId) {
                    mlKitFailureCountInWindow++
                    consecutiveNoFaceFramesInWindow = 0
                    resetEyeEvidenceAfterTechnicalFailureLocked()
                    resetOpenEyeConfirmationLocked(preserveAwakeConfirmation = true)
                }
            }
            if (error is Error) throw error
            try {
                recordCameraExperimentFailure(
                    this@ProtectionService, experimentOnly, "frame_admission", error,
                    getString(R.string.diag_log_camera_frame_admission_failed, error.javaClass.simpleName, error.message ?: ""),
                    windowId
                )
            } catch (_: Exception) {}
            return
        }
        val dropReason = admission.dropReason
        if (dropReason != null) {
            try {
                if (dropReason == "detector_busy") {
                    // Busy frames are dropped for ML Kit, but still feed the shared 500 ms exposure sampler.
                    try {
                        exposureControllerRef.get()?.onImageFrame(proxy)
                    } catch (exposureError: Exception) {
                        try {
                            recordCameraExperimentFailure(
                                this@ProtectionService, experimentOnly, "exposure_busy_frame_sampling", exposureError,
                                getString(R.string.diag_log_camera_exposure_busy_frame_sampling_failed, exposureError.javaClass.simpleName, exposureError.message ?: ""),
                                windowId,
                                verbose = true
                            )
                        } catch (_: Exception) {
                            // Exposure diagnostics must not interrupt proxy release.
                        }
                    }
                }
                if (dropReason == "stale_window") {
                    if (shouldCollectVerboseCameraDiagnostics()) {
                        cameraVerboseEvent(
                            DiagnosticEventIds.CAMERA_ANALYZER_STALE_CALLBACK,
                            mapOf(
                                "window_id" to windowId,
                                "active_window_id" to admission.activeWindowId,
                                "stale_callback_count" to admission.staleCallbackCount
                            ),
                            getString(R.string.diag_log_camera_analyzer_stale_callback, windowId, admission.activeWindowId, admission.staleCallbackCount)
                        )
                    }
                } else if (shouldCollectVerboseCameraDiagnostics() && admission.frameEntryCount <= 3) {
                    cameraVerboseEvent(
                        DiagnosticEventIds.CAMERA_ANALYZER_FRAME_DROPPED,
                        mapOf(
                            "window_id" to windowId,
                            "frame_entry_count" to admission.frameEntryCount,
                            "drop_reason" to dropReason
                        ),
                        getString(R.string.diag_log_camera_analyzer_frame_dropped, windowId, admission.frameEntryCount, dropReason)
                    )
                }
            } finally {
                // A diagnostic failure must never leak the rejected ImageProxy.
                proxy.close()
            }
            return
        }
        val frameArrivalElapsedMs = admission.frameArrivalElapsedMs
        val activeDetector = admission.detector
        val detectorLease = admission.detectorLease
        if (activeDetector == null || detectorLease == null) {
            val unavailableCount = synchronized(cameraWindowStateLock) {
                if (windowId == cameraWindowId) {
                    detectorUnavailableCountInWindow++
                    consecutiveNoFaceFramesInWindow = 0
                    resetEyeEvidenceAfterTechnicalFailureLocked()
                    resetOpenEyeConfirmationLocked(preserveAwakeConfirmation = true)
                    detectorUnavailableCountInWindow
                } else null
            }
            try {
                if (unavailableCount != null && shouldCollectVerboseCameraDiagnostics() && unavailableCount <= 3) {
                    cameraVerboseEvent(
                        DiagnosticEventIds.CAMERA_ANALYZER_FRAME_REJECTED,
                        mapOf("window_id" to windowId, "drop_reason" to "detector_unavailable_or_closing"),
                        getString(R.string.diag_log_camera_analyzer_frame_rejected, windowId, "detector_unavailable_or_closing")
                    )
                }
            } finally {
                // The detector was not reserved; this callback still owns the proxy.
                proxy.close()
            }
            return
        }
        var submittedMlKitTask: com.google.android.gms.tasks.Task<MlKitRecognizedFrame>? = null
        val taskCompletionExecutor = java.util.concurrent.Executor { command -> command.run() }

        fun releaseFrameResources() {
            if (proxyClosed.compareAndSet(false, true)) proxy.close()
        }

        fun finishDetectorTaskOnce() {
            if (detectorTaskFinished.compareAndSet(false, true)) {
                finishDetectorTask(detectorLease)
            }
        }

        fun recordDetectorFailure() {
            synchronized(cameraWindowStateLock) {
                if (windowId == cameraWindowId &&
                    admission.orientationAdmissionGeneration?.let {
                        orientationAdmission.isGenerationCurrent(it)
                    } == true
                ) {
                    mlKitFailureCountInWindow++
                    consecutiveNoFaceFramesInWindow = 0
                    resetEyeEvidenceAfterTechnicalFailureLocked()
                    resetOpenEyeConfirmationLocked(preserveAwakeConfirmation = true)
                }
            }
        }

        fun dispatchFrameCleanup(fatalError: Throwable? = null) {
            val cleanup = {
                try {
                    releaseFrameResources()
                } finally {
                    val shouldFinish = detectorTaskFinished.compareAndSet(false, true)
                    try {
                        if (shouldFinish) finishDetectorTask(detectorLease)
                    } finally {
                        if (shouldFinish && fatalError != null) throw fatalError
                    }
                }
            }
            try {
                cameraExecutor.execute(cleanup)
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                cleanup()
            }
        }

        fun deferFrameCleanupUntilTaskCompletes(
            task: com.google.android.gms.tasks.Task<MlKitRecognizedFrame>,
            fatalError: Throwable?
        ) {
            try {
                task.addOnCompleteListener(taskCompletionExecutor) {
                    dispatchFrameCleanup(fatalError)
                }
            } catch (registrationError: Exception) {
                val waitDispatched = try {
                    dispatchMlKitTaskTerminalWait(task = task) {
                        dispatchFrameCleanup(fatalError)
                    }
                } catch (waitError: Exception) {
                    try {
                        SleepMateLog.addStructuredCritical(this@ProtectionService, eventId = DiagnosticEventIds.SERVICE_OPERATION_FAILED, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("operation" to "mlkit_terminal_waiter_start", "exception_class" to waitError.javaClass.simpleName, "exception_message" to (waitError.message ?: "")))
                    } catch (_: Exception) { }
                    false
                }
                if (!waitDispatched) {
                    try {
                        SleepMateLog.addStructuredCritical(this@ProtectionService, eventId = DiagnosticEventIds.SERVICE_OPERATION_FAILED, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("operation" to "mlkit_terminal_waiter_unavailable", "exception_class" to registrationError.javaClass.simpleName, "exception_message" to (registrationError.message ?: "")))
                    } catch (_: Exception) { }
                }
            }
        }

        try {
            val collectVerboseDiagnostics = shouldCollectVerboseCameraDiagnostics()
            if (collectVerboseDiagnostics &&
                cameraInputDiagnosticFramesLoggedInWindow.getAndIncrement() == 0
            ) {
                try {
                    val inputDiagnostic = buildCameraInputDiagnostic(proxy)
                    cameraVerboseEvent(
                        DiagnosticEventIds.CAMERA_INPUT_DIAGNOSTIC,
                        mapOf("detail" to inputDiagnostic),
                        inputDiagnostic
                    )
                } catch (diagnosticError: Exception) {
                    recordCameraExperimentFailure(
                        this@ProtectionService, experimentOnly, "camera_input_diagnostic", diagnosticError,
                        getString(R.string.diag_log_camera_input_diagnostic_failed, diagnosticError.javaClass.simpleName, diagnosticError.message ?: ""),
                        windowId,
                        verbose = true
                    )
                }
            }
            // Hardware exposure feedback always samples the untouched camera Y plane.
            try {
                exposureControllerRef.get()?.onImageFrame(proxy)
            } catch (exposureError: Exception) {
                try {
                    recordCameraExperimentFailure(
                        this@ProtectionService, experimentOnly, "exposure_frame_feedback", exposureError,
                        getString(R.string.diag_log_camera_exposure_frame_feedback_failed, exposureError.javaClass.simpleName, exposureError.message ?: ""),
                        windowId,
                        verbose = true
                    )
                } catch (_: Exception) {
                    // Exposure diagnostics must not block formal face detection.
                }
            }

            // Formal and experiment sessions use the same recognition parameters:
            // keep the raw frame by default, then allow one Gamma + CLAHE fallback
            // frame per window only after repeated no-face results in genuine low light.
            // Both modes use the same bounded base-frame and evidence-gated orientation recovery.
            val enableLowLightFallback = synchronized(cameraWindowStateLock) {
                if (windowId == cameraWindowId &&
                    consecutiveNoFaceFramesInWindow >= LOW_LIGHT_ENHANCEMENT_AFTER_NO_FACE_FRAMES &&
                    !lowLightEnhancementUsedInWindow &&
                    exposureControllerRef.get()?.isLowLightForRecognitionFallback == true
                ) {
                    // Reserve this fallback decision for the current analyzer callback.
                    // Commit the one-shot flag only after detectFormalFrame actually submits
                    // an ML Kit task; preparation failures must not consume the fallback.
                    true
                } else false
            }
            if (!enableLowLightFallback && proxy.image == null) {
                val belongsToCurrentWindow = synchronized(cameraWindowStateLock) {
                    if (windowId == cameraWindowId) {
                        imageNullCountInWindow++
                        consecutiveNoFaceFramesInWindow = 0
                        resetEyeEvidenceAfterTechnicalFailureLocked()
                        resetOpenEyeConfirmationLocked(preserveAwakeConfirmation = true)
                        true
                    } else false
                }
                if (belongsToCurrentWindow && collectVerboseDiagnostics &&
                    cameraInputNullFrameLoggedInWindow.compareAndSet(false, true)
                ) {
                    cameraVerboseEvent(
                        DiagnosticEventIds.CAMERA_INPUT_IMAGE_NULL,
                        mapOf(
                            "detail" to "width=${proxy.width} height=${proxy.height} format=${proxy.format} rotationDegrees=${proxy.imageInfo.rotationDegrees} planes=${proxy.planes.size}"
                        ),
                        getString(R.string.diag_log_camera_input_image_null, proxy.width, proxy.height, proxy.format, proxy.imageInfo.rotationDegrees, proxy.planes.size)
                    )
                }
                try {
                    releaseFrameResources()
                } finally {
                    finishDetectorTaskOnce()
                }
                return
            }
            // Normal formal frames stay on the direct MediaImage path; low-light
            // enhancement uses an owned NV21 buffer. Sideways recovery changes
            // rotation metadata and maps results, without materializing a Bitmap.
            // Both the formal service and the recognition monitor enter the
            // exact same frame-preparation/inference path here.
            val formalSubmission = activeDetector.detectFormalFrame(
                proxy,
                enableLowLightFallback
            ) { task ->
                // Capture ownership inside the core before it allocates the
                // FormalFrameSubmission wrapper that returns to this analyzer.
                submittedMlKitTask = task
                if (enableLowLightFallback) {
                    synchronized(cameraWindowStateLock) {
                        if (windowId == cameraWindowId) lowLightEnhancementUsedInWindow = true
                    }
                }
            }
            val preparedFrame = formalSubmission.preparedFrame
            if (collectVerboseDiagnostics &&
                preparedFrame?.enhancementDiagnostic != null &&
                (mlKitSubmittedCountInWindow < 3 || mlKitSubmittedCountInWindow % 30 == 0)
            ) {
                val enhancementDetail =
                    "window=$windowId frame=${mlKitSubmittedCountInWindow + 1} " +
                        "enhancement=${preparedFrame.enhancementDiagnostic ?: ""} algorithm=Y_PLANE_GAMMA_CLAHE " +
                        "preparationMs=${String.format(java.util.Locale.US, "%.2f", preparedFrame.preparationNanos / 1_000_000.0)} " +
                        "samplingMs=${String.format(java.util.Locale.US, "%.2f", preparedFrame.samplingNanos / 1_000_000.0)} " +
                        "enhancementMs=${String.format(java.util.Locale.US, "%.2f", preparedFrame.enhancementNanos / 1_000_000.0)} " +
                        "packingMs=${String.format(java.util.Locale.US, "%.2f", preparedFrame.packingNanos / 1_000_000.0)}"
                cameraVerboseEvent(
                    DiagnosticEventIds.CAMERA_FRAME_ENHANCEMENT,
                    mapOf("detail" to enhancementDetail),
                    getString(
                        R.string.diag_log_camera_frame_enhancement,
                        windowId,
                        mlKitSubmittedCountInWindow + 1,
                        preparedFrame.enhancementDiagnostic ?: "",
                        "Y_PLANE_GAMMA_CLAHE",
                        String.format(java.util.Locale.US, "%.2f", preparedFrame.preparationNanos / 1_000_000.0),
                        String.format(java.util.Locale.US, "%.2f", preparedFrame.samplingNanos / 1_000_000.0),
                        String.format(java.util.Locale.US, "%.2f", preparedFrame.enhancementNanos / 1_000_000.0),
                        String.format(java.util.Locale.US, "%.2f", preparedFrame.packingNanos / 1_000_000.0)
                    )
                )
            }
            // detectFormalFrame retains the CameraX frame until the same ML Kit
            // task completes; low-light fallback remains bounded by the formal window.
            val mlKitTask = formalSubmission.task
            synchronized(cameraWindowStateLock) {
                if (windowId == cameraWindowId) mlKitSubmittedCountInWindow++
            }
            mlKitTask
                .addOnSuccessListener(cameraExecutor) { recognizedFrame ->
                    if (!frameResultHandled.compareAndSet(false, true)) return@addOnSuccessListener
                    val experimentBitmap = captureExperimentFrameBitmap(proxy, experimentOnly)
                    var experimentBitmapPublished = false
                    try {
                        val detection = recognizedFrame.detection
                        val currentTargetEvidenceGeneration = recognizedFrame.targetEvidenceGeneration
                        val orientedWidth = recognizedFrame.frameWidth
                        val orientedHeight = recognizedFrame.frameHeight
                        val faces = detection.faces
                        val deferredCameraLogMessages = mutableListOf<Pair<String, Map<String, *>>>()
                        var deferredAwakeConfirmationLog: String? = null
                        var deferredEyeDecisionArguments: Map<String, String>? = null
                        synchronized(cameraWindowStateLock) {
                            if (windowId != cameraWindowId ||
                                admission.orientationAdmissionGeneration?.let {
                                    orientationAdmission.isGenerationCurrent(it)
                                } != true
                            ) return@synchronized
                            // Publish the experiment view from this frame, then continue through
                            // the same target-evidence evaluation used by formal monitoring.
                            // The experiment caller discards the decision and performs no protection action.
                            if (experimentOnly && canRunExperimentCamera(this@ProtectionService) && experimentLifecycleOwner != null) {
                                experimentCameraStatus.value = "摄像头已启动，正在识别"
                            }
                            fun validEyePoint(point: MlKitFacePoint?): Pair<Float, Float>? =
                                point?.takeIf {
                                    it.x.isFinite() && it.y.isFinite() &&
                                        it.x in 0f..orientedWidth.toFloat() &&
                                        it.y in 0f..orientedHeight.toFloat()
                                }?.let { it.x to it.y }
                            if (experimentOnly && canRunExperimentCamera(this@ProtectionService) && experimentLifecycleOwner != null && experimentBitmap != null) {
                                experimentRecognition.value = ExperimentRecognitionSnapshot(
                                    frameWidth = orientedWidth,
                                    frameHeight = orientedHeight,
                                    faces = faces.map { face ->
                                        val rightEye = validEyePoint(face.keypoints.getOrNull(0))
                                        val leftEye = validEyePoint(face.keypoints.getOrNull(1))
                                        ExperimentFaceSnapshot(
                                            left = face.left,
                                            top = face.top,
                                            right = face.right,
                                            bottom = face.bottom,
                                            rightEyeX = rightEye?.first,
                                            rightEyeY = rightEye?.second,
                                            leftEyeX = leftEye?.first,
                                            leftEyeY = leftEye?.second
                                        )
                                    },
                                    targetIndex = recognizedFrame.quality.targetIndex,
                                    diagnosticItems = buildList {
                                        val quality = recognizedFrame.quality
                                        val validation = recognizedFrame.validation
                                        val left = quality.leftEyeProbability
                                            ?.takeIf { it.isFinite() && it in 0f..1f }
                                            ?.let { String.format(java.util.Locale.US, "%.2f", it) } ?: "—"
                                        val right = quality.rightEyeProbability
                                            ?.takeIf { it.isFinite() && it in 0f..1f }
                                            ?.let { String.format(java.util.Locale.US, "%.2f", it) } ?: "—"
                                        add(getString(R.string.diag_input_frame) to "${proxy.width}×${proxy.height}")
                                        add(getString(R.string.diag_recognition_frame) to "${orientedWidth}×${orientedHeight}")
                                        add(getString(R.string.diag_face_accepted) to "${quality.faceCount} / ${quality.acceptedFaceCount}")
                                        add(getString(R.string.diag_target) to (quality.targetIndex?.let { "F${it + 1}" } ?: getString(R.string.diag_none)))
                                        add(getString(R.string.diag_left_eye_probability) to left)
                                        add(getString(R.string.diag_right_eye_probability) to right)
                                        add(getString(R.string.diag_mlkit_duration) to String.format(java.util.Locale.US, "%.1f ms", detection.elapsedNanos / 1_000_000.0))
                                        val localizedFrameState = when (quality.frameState) {
                                            "UNKNOWN" -> getString(R.string.diag_frame_unknown)
                                            "OPEN" -> getString(R.string.diag_frame_open)
                                            "CLOSED" -> getString(R.string.diag_frame_closed)
                                            "NOT_BOTH_OPEN" -> getString(R.string.diag_frame_not_both_open)
                                            else -> quality.frameState
                                        }
                                        val localizedUnknownCause = when (quality.unknownCause) {
                                            "NO_FACE" -> getString(R.string.diag_reason_no_face)
                                            "FACE_REJECTED" -> getString(R.string.diag_reason_face_rejected)
                                            "NO_UNIQUE_TARGET" -> getString(R.string.diag_reason_no_unique_target)
                                            "EYE_PROBABILITY_INVALID" -> getString(R.string.diag_reason_eye_probability_invalid)
                                            null -> getString(R.string.diag_none)
                                            else -> quality.unknownCause
                                        }
                                        add(getString(R.string.diag_recognition_status) to localizedFrameState)
                                        add(getString(R.string.diag_unknown_reason) to localizedUnknownCause)
                                        add(getString(R.string.diag_camerax_rotation) to "${normalizeCameraRotationDegrees(proxy.imageInfo.rotationDegrees)}°")
                                        add(getString(R.string.diag_evidence_orientation) to "${detection.evidenceOrientationDegrees}°")
                                        add(getString(R.string.diag_recovery_attempts) to detection.recoveryAttempts.toString())
                                        validation.rejectionReasons.forEachIndexed { index, reason ->
                                            val localizedReason = when (reason) {
                                                "invalid_frame_dimensions" -> getString(R.string.diag_reason_invalid_frame_dimensions)
                                                "invalid_face_bounds" -> getString(R.string.diag_reason_invalid_face_bounds)
                                                "face_bounds_outside_image" -> getString(R.string.diag_reason_face_bounds_outside_image)
                                                "face_bounds_exceed_image" -> getString(R.string.diag_reason_face_bounds_exceed_image)
                                                "face_too_small" -> getString(R.string.diag_reason_face_too_small)
                                                null -> getString(R.string.diag_passed)
                                                else -> reason
                                            }
                                            add(getString(R.string.diag_candidate, index + 1) to localizedReason)
                                        }
                                        if (validation.rejectionReasons.isEmpty()) {
                                            add(getString(R.string.diag_candidate_validation) to getString(R.string.diag_no_face_detected))
                                        }
                                    },
                                    frameBitmap = experimentBitmap
                                )
                                experimentBitmapPublished = true
                            }
                            // Keep the shared low-light fallback cadence identical in
                            // experiment mode; this counter is recognition input, not sleep evidence.
                            consecutiveNoFaceFramesInWindow =
                                if (faces.isEmpty()) consecutiveNoFaceFramesInWindow + 1 else 0
                            // Both entry points continue through the same per-frame evidence path.
                            // All callback diagnostics are attributed to the window that
                            // submitted this task, never whichever window is currently active.
                            totalMlKitNanosInWindow += detection.elapsedNanos
                            if (detection.recoveryAttempts > 0) {
                                recoveryFramesInWindow++
                                totalRecoveryAttemptsInWindow += detection.recoveryAttempts.toLong()
                            }
                            mlKitSuccessCountInWindow++
                            // Awake confirmation is a terminal decision for this camera window.
                            // Later in-flight frames may still complete, but must not let a
                            // target-generation change revoke the already-confirmed result.
                            if (admission.eyeEvidenceEpoch != eyeEvidenceEpochInWindow) {
                                // A task submitted before a technical failure may complete afterward.
                                // It may refresh the experiment preview, but cannot restore old sleep evidence.
                                return@synchronized
                            }
                            if ((!experimentOnly &&
                                    (!screenInteractive || targetAppForeground == null || targetAppForeground != true)) ||
                                (experimentOnly && !canRunExperimentCamera(this@ProtectionService)) ||
                                triggered.get() || awakeConfirmedInWindow || sleepCandidateInWindow
                            ) return@synchronized
                            if (lastTargetEvidenceGenerationInWindow != currentTargetEvidenceGeneration) {
                                // Never combine eye evidence across distinct single-face evidence generations or coordinate spaces.
                                lastTargetEvidenceGenerationInWindow = currentTargetEvidenceGeneration
                                awakeConfirmedInWindow = false
                                awakeEvidenceReliableFramesInWindow = 0
                                awakeEvidenceUnknownFramesInWindow = 0
                                awakeEvidenceOpenFramesInWindow = 0
                                awakeEvidenceClosedFramesInWindow = 0
                                sleepCandidateInWindow = false
                                firstAwakeEvidenceFrameAtElapsedMs = 0L
                                lastAwakeEvidenceFrameAtElapsedMs = 0L
                            }

                            if (faces.isEmpty()) {
                                faceMissingFramesInWindow++
                            }
                            // The detector recovery executor and validation executor are both
                            // single-threaded, so successful frame callbacks preserve submission order.
                            val resultCompletedAtElapsedMs = SystemClock.elapsedRealtime()
                            if (firstMlKitResultCompletedAtElapsedMs == 0L) {
                                firstMlKitResultCompletedAtElapsedMs = resultCompletedAtElapsedMs
                            }
                            if (analyzedFrameCount == 0) {
                                firstSuccessfulFrameArrivalElapsedMs = frameArrivalElapsedMs
                            } else {
                                val frameGap = frameArrivalElapsedMs - lastSuccessfulFrameArrivalElapsedMs
                                if (frameGap > maxSuccessfulFrameGapMs) maxSuccessfulFrameGapMs = frameGap
                            }
                            lastSuccessfulFrameArrivalElapsedMs = frameArrivalElapsedMs
                            analyzedFrameCount++
                            if (collectVerboseDiagnostics &&
                                (mlKitResultDiagnosticSamplesInWindow.getAndIncrement() < 3 || analyzedFrameCount % 30 == 0)
                            ) {
                                deferredCameraLogMessages.add(
                                    DiagnosticEventIds.MLKIT_FACE_RESULT to mapOf(
                                        "detail" to "window=$windowId frame=$analyzedFrameCount faces=${faces.size} " +
                                            "input=${proxy.width}x${proxy.height} oriented=${orientedWidth}x${orientedHeight} " +
                                            "resolutionAtLeast480x360=${maxOf(proxy.width, proxy.height) >= 480 && minOf(proxy.width, proxy.height) >= 360} " +
                                            "format=${proxy.format} rotation=${proxy.imageInfo.rotationDegrees} " +
                                            "captureTimestampNs=${proxy.imageInfo.timestamp} " +
                                            "completionLatencyMs=${(SystemClock.elapsedRealtime() - frameArrivalElapsedMs).coerceAtLeast(0L)} " +
                                            "mlKitElapsedMs=${detection.elapsedNanos / 1_000_000.0} " +
                                            "configOrientation=${resources.configuration.orientation} displayRotation=${(getSystemService(Context.WINDOW_SERVICE) as? android.view.WindowManager)?.defaultDisplay?.rotation ?: -1}"
                                    )
                                )
                            }

                            val rotation = proxy.imageInfo.rotationDegrees

                            if (collectVerboseDiagnostics && faces.isNotEmpty() &&
                                eyeDiagnosticSamplesInWindow < 3
                            ) {
                                eyeDiagnosticSamplesInWindow++
                                val snapshot = activeDetector.diagnosticSnapshot(faces, orientedWidth, orientedHeight)
                                deferredCameraLogMessages.add(
                                    DiagnosticEventIds.CAMERA_FACE_BOX to mapOf(
                                        "detail" to "window=$windowId sample=$eyeDiagnosticSamplesInWindow frame=$analyzedFrameCount image=${orientedWidth}x${orientedHeight} rotation=$rotation $snapshot"
                                    )
                                )
                            }

                            // Geometric admission and current-frame unique-face selection are
                            // performed once by the shared recognition core.
                            val quality = recognizedFrame.quality
                            recognizedFrame.validation.rejectionReasons.forEach { rejectionReason ->
                                faceCandidatesInWindow++
                                when (rejectionReason) {
                                    "invalid_frame_dimensions" -> rejectedInvalidFrameDimensionsInWindow++
                                    "invalid_face_bounds" -> rejectedInvalidFaceBoundsInWindow++
                                    "face_bounds_outside_image" -> rejectedFaceBoundsOutsideImageInWindow++
                                    "face_bounds_exceed_image" -> rejectedFaceBoundsExceedImageInWindow++
                                    "face_too_small" -> rejectedFaceTooSmallInWindow++
                                }
                            }
                            if (faces.isNotEmpty() && quality.acceptedFaceCount == 0) validationRejectedFramesInWindow++
                            if (quality.acceptedFaceCount > 0) {
                                framesWithFaceInWindow++
                                if (firstAcceptedFaceResultElapsedMs == 0L) {
                                    firstAcceptedFaceResultElapsedMs = resultCompletedAtElapsedMs
                                }
                            }
                            val targetIndex = quality.targetIndex
                            val targetFace = recognizedFrame.targetFace
                            val left = quality.leftEyeProbability
                            val right = quality.rightEyeProbability
                            val probabilitiesValid = quality.probabilitiesValid
                            val frameState = quality.frameState
                            val unknownCause = quality.unknownCause
                            val faceEvidence = if (targetFace != null) {
                                listOf(Triple(targetIndex!!, targetFace, frameState))
                            } else emptyList()
                            lastLeftEyeProbabilityInWindow = if (probabilitiesValid) left else null
                            lastRightEyeProbabilityInWindow = if (probabilitiesValid) right else null
                            when (frameState) {
                                "OPEN" -> {
                                    bothEyesOpenFramesInWindow++
                                    reliableEyeFramesInWindow++
                                    awakeEvidenceOpenFramesInWindow++
                                    awakeEvidenceReliableFramesInWindow++
                                }
                                "CLOSED" -> {
                                    reliableEyeFramesInWindow++
                                    closedEyeFramesInWindow++
                                    awakeEvidenceReliableFramesInWindow++
                                    awakeEvidenceClosedFramesInWindow++
                                }
                                "NOT_BOTH_OPEN" -> {
                                    reliableEyeFramesInWindow++
                                    awakeEvidenceReliableFramesInWindow++
                                }
                                else -> {
                                    awakeEvidenceUnknownFramesInWindow++
                                    unknownEyeFramesInWindow++
                                    when (unknownCause) {
                                        "NO_FACE" -> unknownNoFaceFramesInWindow++
                                        "FACE_REJECTED" -> unknownFaceRejectedFramesInWindow++
                                        "NO_UNIQUE_TARGET" -> unknownNoUniqueTargetFramesInWindow++
                                        "EYE_PROBABILITY_INVALID" -> unknownEyeProbabilityInvalidFramesInWindow++
                                        else -> unknownOtherFramesInWindow++
                                    }
                                    if (collectVerboseDiagnostics && unknownDiagnosticSamplesInWindow < 8) {
                                        unknownDiagnosticSamplesInWindow++
                                        val targetBox = targetFace?.let { "[${it.left.toInt()},${it.top.toInt()}-${it.right.toInt()},${it.bottom.toInt()}]" } ?: "none"
                                        deferredCameraLogMessages.add(
                                            DiagnosticEventIds.CAMERA_UNKNOWN_EYE_CAUSE to mapOf(
                                                "detail" to "window=$windowId frame=$analyzedFrameCount cause=$unknownCause faces=${faces.size} accepted=${quality.acceptedFaceCount} targetIndex=${targetIndex ?: "none"} targetBox=$targetBox leftProb=$left rightProb=$right"
                                            )
                                        )
                                    }
                                }
                            }
                            // Window statistics include every classified frame in this camera window.
                            // Decision evidence remains scoped to the current target generation below.
                            val windowEyeStateFrames = reliableEyeFramesInWindow + unknownEyeFramesInWindow
                            val windowAwakeRatio = if (reliableEyeFramesInWindow > 0) {
                                bothEyesOpenFramesInWindow.toFloat() / reliableEyeFramesInWindow
                            } else 0f
                            val windowUnknownRatio = if (windowEyeStateFrames > 0) {
                                unknownEyeFramesInWindow.toFloat() / windowEyeStateFrames
                            } else 1f
                            val eyeStateFrames = awakeEvidenceReliableFramesInWindow + awakeEvidenceUnknownFramesInWindow
                            val awakeRatio = if (awakeEvidenceReliableFramesInWindow > 0) {
                                awakeEvidenceOpenFramesInWindow.toFloat() / awakeEvidenceReliableFramesInWindow
                            } else 0f
                            val unknownRatio = if (eyeStateFrames > 0) {
                                awakeEvidenceUnknownFramesInWindow.toFloat() / eyeStateFrames
                            } else 1f
                            if (frameState == "OPEN" || frameState == "CLOSED" || frameState == "NOT_BOTH_OPEN") {
                                // Observation duration follows capture timestamps, not callback
                                // execution time; ML Kit may deliver completed tasks out of order.
                                if (firstAwakeEvidenceFrameAtElapsedMs == 0L ||
                                    frameArrivalElapsedMs < firstAwakeEvidenceFrameAtElapsedMs
                                ) firstAwakeEvidenceFrameAtElapsedMs = frameArrivalElapsedMs
                                if (frameArrivalElapsedMs > lastAwakeEvidenceFrameAtElapsedMs) {
                                    lastAwakeEvidenceFrameAtElapsedMs = frameArrivalElapsedMs
                                }
                            }
                            val eyeStateDuration = if (
                                firstAwakeEvidenceFrameAtElapsedMs > 0L &&
                                lastAwakeEvidenceFrameAtElapsedMs >= firstAwakeEvidenceFrameAtElapsedMs
                            ) {
                                lastAwakeEvidenceFrameAtElapsedMs - firstAwakeEvidenceFrameAtElapsedMs
                            } else 0L
                            if (collectVerboseDiagnostics) {
                                val faceDetails = faceEvidence.joinToString("|") { (index, face, state) ->
                                    "i$index:$state,pL=${face.leftEyeOpenProbability},pR=${face.rightEyeOpenProbability},box=[${face.left.toInt()},${face.top.toInt()}-${face.right.toInt()},${face.bottom.toInt()}]"
                                }.take(1000)
                                deferredCameraLogMessages.add(
                                    DiagnosticEventIds.CAMERA_EYE_FRAME_DIAGNOSTIC to mapOf(
                                        "detail" to "camera frame window=$windowId frame=$analyzedFrameCount image=${orientedWidth}x${orientedHeight} rotation=$rotation faces=${faces.size} accepted=${quality.acceptedFaceCount} class=$frameState windowOpen=$bothEyesOpenFramesInWindow windowValid=$reliableEyeFramesInWindow windowUnknown=$unknownEyeFramesInWindow windowAwakePct=${String.format(java.util.Locale.US, "%.1f", windowAwakeRatio * 100f)} windowUnknownPct=${String.format(java.util.Locale.US, "%.1f", windowUnknownRatio * 100f)} candidates=$faceDetails"
                                    )
                                )
                            }
                            val hasMinimumAwakeEvidence =
                                awakeEvidenceReliableFramesInWindow >= MIN_VALID_EYE_FRAMES &&
                                eyeStateDuration >= MIN_AWAKE_OBSERVATION_DURATION_MS
                            val awakeConfirmationReason = evaluateAwakeConfirmationReason(
                                hasMinimumEvidence = hasMinimumAwakeEvidence,
                                awakeRatio = awakeRatio,
                                unknownRatio = unknownRatio,
                                openFrames = awakeEvidenceOpenFramesInWindow,
                                unknownFrames = awakeEvidenceUnknownFramesInWindow,
                                minimumAwakeRatio = MIN_AWAKE_RATIO,
                                maximumUnknownRatio = MAX_AWAKE_UNKNOWN_FRAME_RATIO
                            )
                            val sleepCandidateReason = evaluateSleepCandidateReason(
                                reliableEyeFrames = awakeEvidenceReliableFramesInWindow,
                                closedEyeFrames = awakeEvidenceClosedFramesInWindow,
                                observationDurationMs = eyeStateDuration,
                                unknownRatio = unknownRatio,
                                minimumReliableFrames = MIN_VALID_EYE_FRAMES,
                                minimumObservationDurationMs = MIN_AWAKE_OBSERVATION_DURATION_MS,
                                minimumClosedRatio = MIN_SLEEP_CLOSED_EYE_RATIO,
                                maximumUnknownRatio = MAX_SLEEP_UNKNOWN_FRAME_RATIO
                            )
                            val awakeConfirmedNow =
                                awakeConfirmationReason != null && sleepCandidateReason == null
                            val eyeDecisionReason = sleepCandidateReason ?: awakeConfirmationReason
                            if (awakeConfirmedNow && !awakeConfirmedInWindow) {
                                awakeConfirmedInWindow = true
                                // Close frame admission immediately. Already-submitted
                                // tasks are drained by the normal window cleanup, but no
                                // additional camera frames are admitted after confirmation.
                                cameraWindowAcceptingFrames = false
                                deferredEyeDecisionArguments = mapOf(
                                    "decision" to "awake_confirmed",
                                    "detail" to "window=$windowId reason=${eyeDecisionReason ?: ""} " +
                                        "windowOpenFrames=$bothEyesOpenFramesInWindow windowValidFrames=$reliableEyeFramesInWindow " +
                                        "windowUnknownFrames=$unknownEyeFramesInWindow windowAwakePct=${String.format(java.util.Locale.US, "%.1f", windowAwakeRatio * 100f)} " +
                                        "windowUnknownPct=${String.format(java.util.Locale.US, "%.1f", windowUnknownRatio * 100f)} " +
                                        "decisionOpenFrames=$awakeEvidenceOpenFramesInWindow decisionReliableFrames=$awakeEvidenceReliableFramesInWindow " +
                                        "decisionUnknownFrames=$awakeEvidenceUnknownFramesInWindow observationDurationMs=$eyeStateDuration"
                                )
                                deferredAwakeConfirmationLog = getString(
                                    R.string.diag_log_camera_awake_confirmed_evidence,
                                    windowId,
                                    eyeDecisionReason ?: "",
                                    bothEyesOpenFramesInWindow,
                                    reliableEyeFramesInWindow,
                                    unknownEyeFramesInWindow,
                                    String.format(java.util.Locale.US, "%.1f", windowAwakeRatio * 100f),
                                    String.format(java.util.Locale.US, "%.1f", windowUnknownRatio * 100f),
                                    awakeEvidenceOpenFramesInWindow,
                                    awakeEvidenceReliableFramesInWindow,
                                    awakeEvidenceUnknownFramesInWindow,
                                    eyeStateDuration
                                )
                            }
                            if (sleepCandidateReason != null && !sleepCandidateInWindow) {
                                sleepCandidateInWindow = true
                                // Repeated bilateral CLOSED observations are sufficient
                                // to end this window early. UNKNOWN and one-eye-closed
                                // NOT_BOTH_OPEN frames are never counted as sleep evidence.
                                cameraWindowAcceptingFrames = false
                                deferredEyeDecisionArguments = mapOf(
                                    "decision" to "sleep_candidate",
                                    "detail" to "window=$windowId reason=${sleepCandidateReason ?: ""} " +
                                        "windowClosedFrames=$closedEyeFramesInWindow windowValidFrames=$reliableEyeFramesInWindow " +
                                        "windowUnknownFrames=$unknownEyeFramesInWindow windowClosedPct=${String.format(java.util.Locale.US, "%.1f", closedEyeFramesInWindow.toFloat() / reliableEyeFramesInWindow.coerceAtLeast(1) * 100f)} " +
                                        "windowUnknownPct=${String.format(java.util.Locale.US, "%.1f", windowUnknownRatio * 100f)} " +
                                        "decisionClosedFrames=$awakeEvidenceClosedFramesInWindow decisionReliableFrames=$awakeEvidenceReliableFramesInWindow " +
                                        "decisionUnknownFrames=$awakeEvidenceUnknownFramesInWindow observationDurationMs=$eyeStateDuration"
                                )
                                deferredAwakeConfirmationLog = getString(
                                    R.string.diag_log_camera_sleep_candidate_evidence,
                                    windowId,
                                    sleepCandidateReason ?: "",
                                    closedEyeFramesInWindow,
                                    reliableEyeFramesInWindow,
                                    unknownEyeFramesInWindow,
                                    String.format(java.util.Locale.US, "%.1f", closedEyeFramesInWindow.toFloat() / reliableEyeFramesInWindow.coerceAtLeast(1) * 100f),
                                    String.format(java.util.Locale.US, "%.1f", windowUnknownRatio * 100f),
                                    awakeEvidenceClosedFramesInWindow,
                                    awakeEvidenceReliableFramesInWindow,
                                    awakeEvidenceUnknownFramesInWindow,
                                    eyeStateDuration
                                )
                            }
                        }
                        deferredCameraLogMessages.forEach { (eventId, arguments) ->
                            cameraVerboseEvent(eventId, arguments, "")
                        }
                        deferredEyeDecisionArguments?.let { arguments ->
                            if (experimentOnly) {
                                SleepMateLog.addExperimentStructured(
                                    this@ProtectionService,
                                    eventId = DiagnosticEventIds.CAMERA_EYE_DECISION_EVIDENCE,
                                    category = DiagnosticEventCategories.EYES,
                                    arguments = arguments
                                )
                            } else {
                                deferredAwakeConfirmationLog?.let { message ->
                                    SleepMateLog.record(this@ProtectionService, message)
                                }
                            }
                        }
                    } catch (error: Throwable) {
                        try {
                            recordDetectorFailure()
                        } catch (_: Exception) {
                            // Failure accounting must not block task completion cleanup.
                        }
                        try {
                            recordCameraExperimentFailure(
                                this@ProtectionService, experimentOnly, "success_callback", error,
                                getString(R.string.diag_log_camera_success_callback_failed, error.javaClass.simpleName, error.message ?: ""),
                                windowId
                            )
                        } catch (_: Exception) {
                            // Diagnostics must not block the completion listener.
                        }
                        if (error is Error) throw error
                    } finally {
                        if (experimentBitmap != null && !experimentBitmapPublished) {
                            experimentBitmap.recycle()
                        }
                    }
                }
                .addOnFailureListener(cameraExecutor) { e ->
                    if (!frameResultHandled.compareAndSet(false, true)) return@addOnFailureListener
                    recordDetectorFailure()
                    recordCameraExperimentFailure(
                        this@ProtectionService, experimentOnly, "mlkit_frame", e,
                        getString(R.string.diag_log_camera_mlkit_frame_failed, e.javaClass.simpleName, e.message ?: ""),
                        windowId
                    )
                }
                // The completion signal itself must not depend on cameraExecutor:
                // that executor may be shutting down while the ML Kit Task completes.
                // Queue cleanup behind already-enqueued success/failure callbacks;
                // if the executor rejects it, clean up on this completion thread.
                .addOnCompleteListener(taskCompletionExecutor) {
                    synchronized(cameraWindowStateLock) {
                        if (windowId == cameraWindowId) mlKitCompleteCountInWindow++
                    }
                    dispatchFrameCleanup()
                }
        } catch (error: Throwable) {
            val submittedTask = submittedMlKitTask
            if (frameResultHandled.compareAndSet(false, true)) {
                try {
                    recordDetectorFailure()
                } catch (_: Exception) {
                    // Failure accounting must not prevent resource release.
                }
            }

            val fatalError = error.takeIf { it is Error && it !is OutOfMemoryError }
            if (submittedTask != null) {
                deferFrameCleanupUntilTaskCompletes(submittedTask, fatalError)
                try {
                    recordCameraExperimentFailure(
                        this@ProtectionService, experimentOnly, "analyzer_after_submission", error,
                        getString(R.string.diag_log_camera_analyzer_failed_after_submission, error.javaClass.simpleName, error.message ?: ""),
                        windowId
                    )
                } catch (_: Exception) { }
                return
            }

            try {
                releaseFrameResources()
            } finally {
                try {
                    finishDetectorTaskOnce()
                } finally {
                    if (fatalError != null) throw fatalError
                }
            }
            try {
                recordCameraExperimentFailure(
                    this@ProtectionService, experimentOnly, "analyzer_before_submission", error,
                    getString(R.string.diag_log_camera_analyzer_failed_before_submission, error.javaClass.simpleName, error.message ?: ""),
                    windowId
                )
            } catch (_: Exception) { }
        }
    }


    private fun scheduleDetection(delayMs: Long, requireIdle: Boolean = false) {
        SleepMateLog.addStructuredVerbose(
            this,
            eventId = DiagnosticEventIds.DETECTION_SCHEDULED,
            category = DiagnosticEventCategories.DETECTION_SCHEDULE,
            message = "",
            arguments = mapOf(
                "delay_ms" to delayMs.coerceAtLeast(0L),
                "require_idle" to requireIdle,
                "target_app_visible" to targetAppForeground,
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
                    unregisterMotionSensor("interval_incomplete")
                    val remainingMinutes = ((remainingMs + 59_999L) / 60_000L).coerceAtLeast(1L)
                    SleepMateLog.addStructured(
                        this@ProtectionService,
                        eventId = DiagnosticEventIds.WAITING_FOR_FULL_DETECTION_INTERVAL,
                        category = DiagnosticEventCategories.DETECTION_SCHEDULE,
                        message = "",
                        arguments = mapOf("remaining_wait_ms" to remainingMs, "idle_duration_ms" to idleFor)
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
                    message = "",
                    arguments = mapOf(
                        "sensor_registered" to sensorRegistered,
                        "sensor_registered_at_elapsed_ms" to sensorRegisteredAtElapsedMs
                    )
                )
            }
            if (!isMotionSensorRegistrationUsable(sensorRegistered, sensorRegisteredAtElapsedMs)) {
                registerMotionSensor()
                if (!isMotionSensorRegistrationUsable(sensorRegistered, sensorRegisteredAtElapsedMs)) {
                    val retryIntervalMs = DetectionIntervalPreferences.getIntervalMs(this@ProtectionService)
                    SleepMateLog.addStructured(
                        this@ProtectionService,
                        eventId = DiagnosticEventIds.MOTION_SENSOR_UNAVAILABLE_RETRY_SCHEDULED,
                        category = DiagnosticEventCategories.MOTION_SENSOR,
                        message = "",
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
                    SleepMateLog.addStructured(
                        this@ProtectionService,
                        eventId = DiagnosticEventIds.WAITING_FOR_FIRST_MOTION_SAMPLE,
                        category = DiagnosticEventCategories.MOTION_SENSOR,
                        message = "",
                        arguments = mapOf(
                            "registration_age_ms" to sensorRegistrationAgeMs,
                            "remaining_wait_ms" to remainingSampleWaitMs
                        )
                    )
                    scheduleDetection(remainingSampleWaitMs.coerceAtLeast(250L), requireIdle)
                    return@launch
                }
                val retryIntervalMs = DetectionIntervalPreferences.getIntervalMs(this@ProtectionService)
                unregisterMotionSensor("sample_invalid")
                SleepMateLog.addStructured(
                    this@ProtectionService,
                    eventId = DiagnosticEventIds.MOTION_SENSOR_SAMPLE_INVALID_RETRY_SCHEDULED,
                    category = DiagnosticEventCategories.MOTION_SENSOR,
                    message = "",
                    arguments = mapOf(
                        "sensor_sample_fresh" to sensorSampleIsFresh,
                        "registration_age_ms" to sensorRegistrationAgeMs,
                        "last_sensor_event_elapsed_ms" to lastSensorEventAtElapsedMs,
                        "sensor_registered_at_elapsed_ms" to sensorRegisteredAtElapsedMs,
                        "sensor_check_timestamp_ms" to sensorCheckNow,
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
                SleepMateLog.record(this@ProtectionService, getString(R.string.diag_log_sleep_prompt_skipped_screen_off))
                return@launch
            }
            SleepMateLog.record(this@ProtectionService, getString(R.string.diag_log_phone_still_showing_prompt, stillFor))
            startCameraCheck()
        }
    }

    /** Shows a non-camera confirmation overlay after the normal idle + stillness gates. */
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
                message = ""
            )
            unregisterMotionSensor("overlay_permission")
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
            unregisterMotionSensor("user_awake")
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
                    message = "",
                    arguments = mapOf("exception_class" to error.javaClass.simpleName, "exception_message" to (error.message ?: ""))
                )
                SleepMateLog.addStructured(
                    this@ProtectionService,
                    eventId = DiagnosticEventIds.SLEEP_CONFIRMATION_OVERLAY_RETRY_SCHEDULED,
                    category = DiagnosticEventCategories.SLEEP_CONFIRMATION,
                    message = "",
                    arguments = mapOf("retry_interval_ms" to DetectionIntervalPreferences.getIntervalMs(this@ProtectionService))
                )
                unregisterMotionSensor("overlay_failed")
                scheduleDetection(DetectionIntervalPreferences.getIntervalMs(this@ProtectionService))
            }
        )
        if (!shown) return
        SleepMateLog.addStructured(
            this,
            eventId = DiagnosticEventIds.SLEEP_CONFIRMATION_OVERLAY_WAITING,
            category = DiagnosticEventCategories.SLEEP_CONFIRMATION,
            message = "",
            arguments = mapOf("timeout_ms" to 10_000L)
        )
        SleepMateLog.addStructured(
            this,
            eventId = DiagnosticEventIds.SLEEP_CONFIRMATION_OVERLAY_SHOWN,
            category = DiagnosticEventCategories.SLEEP_CONFIRMATION,
            message = "",
            arguments = mapOf("overlay_style" to "deep_graphite", "timeout_ms" to 10_000L)
        )
        unregisterMotionSensor("overlay_shown")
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
        // Camera evidence and overlay timeout can converge here. Commit the
        // decision exactly once before creating a protection job.
        if (!tryAcquireSleepConfirmation(triggered)) {
            SleepMateLog.addStructured(this, eventId = DiagnosticEventIds.SLEEP_CONFIRMATION_DUPLICATE_IGNORED, category = DiagnosticEventCategories.PROTECTION_EXECUTION, message = "", arguments = mapOf("reason" to reason))
            return
        }
        SleepMateLog.addStructured(this, eventId = DiagnosticEventIds.SLEEP_CONFIRMED, category = DiagnosticEventCategories.PROTECTION_EXECUTION, message = "", arguments = mapOf("reason" to reason))
        if (!launchProtectionExecution()) {
            // A previous execution can still be in its final completion window
            // after releasing the trigger (for example, HOME-only handling).
            // Do not leave a newly acquired trigger latched without a new job.
            triggered.compareAndSet(true, false)
            SleepMateLog.addStructured(this, eventId = DiagnosticEventIds.SLEEP_CONFIRMATION_IGNORED_EXECUTION_FINISHING, category = DiagnosticEventCategories.PROTECTION_EXECUTION, message = "", arguments = mapOf("reason" to reason))
        }
    }

    private suspend fun performProtection() {
        val currentJob = currentCoroutineContext()[Job]
        // The prompt timeout commits the sleep-protection sequence. Only an
        // explicit stop or cancellation of this execution may interrupt it.
        detectionJob?.cancel()
        unregisterMotionSensor("sleep_confirmed")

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
                        SleepMateLog.addStructured(
                            this,
                            eventId = DiagnosticEventIds.MEDIA_PAUSE_ATTEMPT_FAILED,
                            category = DiagnosticEventCategories.PROTECTION_EXECUTION,
                            message = "",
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
                message = ""
            )
            return
        }
        // Media pause is best-effort; allow the player a brief moment to react.
        // Cancellation during this wait must end the protection sequence.
        delay(MEDIA_PAUSE_SETTLE_MS)
        val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        SleepMateLog.addStructured(this, eventId = DiagnosticEventIds.PROTECTION_EXECUTION_STARTED, category = DiagnosticEventCategories.PROTECTION_EXECUTION, message = "", arguments = mapOf("last_foreground_package" to (lastForegroundPackage ?: ""), "target_app_visible" to targetAppForeground))

        val homeIntent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_HOME)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        val homeHandler = homeIntent.resolveActivity(packageManager)
        SleepMateLog.addStructured(
            this,
            eventId = DiagnosticEventIds.HOME_HANDLER_RESOLVED,
            category = DiagnosticEventCategories.PROTECTION_EXECUTION,
            message = "",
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
                    message = "",
                    arguments = mapOf("home_launch_requested" to false)
                )
                return
            }
            SleepMateLog.addStructured(this, eventId = DiagnosticEventIds.HOME_LAUNCH_REQUESTED, category = DiagnosticEventCategories.PROTECTION_EXECUTION, message = "", arguments = mapOf("home_component" to homeHandler.flattenToString()))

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
                SleepMateLog.addStructured(
                    this,
                    eventId = DiagnosticEventIds.HOME_CONFIRMATION_CHECK,
                    category = DiagnosticEventCategories.PROTECTION_EXECUTION,
                    message = "",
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
            SleepMateLog.addStructured(this, eventId = DiagnosticEventIds.HOME_LAUNCH_FAILED, category = DiagnosticEventCategories.PROTECTION_EXECUTION, message = "", arguments = mapOf("exception_class" to e.javaClass.simpleName, "exception_message" to (e.message ?: ""), "lock_check_continues" to true))
        }

        if (!returnedToLauncher) {
            SleepMateLog.addStructured(
                this,
                eventId = DiagnosticEventIds.HOME_NOT_CONFIRMED_LOCK_CHECK_CONTINUES,
                category = DiagnosticEventCategories.PROTECTION_EXECUTION,
                message = "",
                arguments = mapOf("home_confirmed" to false, "lock_check_continues" to true)
            )
        } else {
            SleepMateLog.addStructured(
                this,
                eventId = DiagnosticEventIds.HOME_CONFIRMED,
                category = DiagnosticEventCategories.PROTECTION_EXECUTION,
                message = "",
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
                        pendingDeviceLockConfirmation = true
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
                        message = "",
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
                    message = "",
                    arguments = mapOf("lock_request_allowed" to false, "screen_interactive" to screenInteractive, "reentry_gate_armed" to true, "reentry_gate_waits_for_visibility_change" to true)
                )
                return
            }
            SleepMateLog.addStructured(this, eventId = DiagnosticEventIds.DEVICE_LOCK_REQUESTED, category = DiagnosticEventCategories.PROTECTION_EXECUTION, message = "", arguments = mapOf("lock_now_invoked" to true, "screen_off_confirmation_pending" to true))
            triggered.set(false)
            pendingDeviceLockConfirmationJob?.cancel()
            pendingDeviceLockConfirmationJob = scope.launch {
                delay(DEVICE_LOCK_SCREEN_OFF_CONFIRMATION_TIMEOUT_MS)
                if (!pendingDeviceLockConfirmation) return@launch
                val lockConfirmed = isDeviceLockConfirmedNow() == true
                pendingDeviceLockConfirmation = false
                pendingDeviceLockConfirmationJob = null
                if (!isProtectionDesired(this@ProtectionService) || lifecycleRequests.isStopPending()) return@launch
                if (lockConfirmed) {
                    SleepMateLog.addStructured(
                        this@ProtectionService,
                        eventId = DiagnosticEventIds.DEVICE_LOCK_REQUESTED,
                        category = DiagnosticEventCategories.PROTECTION_EXECUTION,
                        message = "",
                        arguments = mapOf("lock_now_invoked" to true, "screen_off_confirmed" to true, "confirmation_source" to "state_recheck", "reentry_gate_armed" to false)
                    )
                    return@launch
                }
                postSleepReentryGate.arm(MediaAppPreferences.getSelectedPackages(this@ProtectionService))
                updateNotification(ProtectionNotice.AwaitingForegroundReentry, forceRefresh = true)
                SleepMateLog.addStructured(
                    this@ProtectionService,
                    eventId = DiagnosticEventIds.DEVICE_LOCK_REQUESTED,
                    category = DiagnosticEventCategories.PROTECTION_EXECUTION,
                    message = "",
                    arguments = mapOf("lock_now_invoked" to true, "screen_off_confirmed" to false, "reentry_gate_armed" to true)
                )
            }
        } catch (e: Exception) {
            pendingDeviceLockConfirmation = false
            pendingDeviceLockConfirmationJob?.cancel()
            pendingDeviceLockConfirmationJob = null
            SleepMateLog.addStructured(this, eventId = DiagnosticEventIds.DEVICE_LOCK_FAILED, category = DiagnosticEventCategories.PROTECTION_EXECUTION, message = "", arguments = mapOf("exception_class" to e.javaClass.simpleName, "exception_message" to (e.message ?: ""), "reentry_gate_armed" to true))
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
                message = "",
                arguments = mapOf("media_pause_key_down_dispatched" to true, "media_pause_key_up_dispatched" to true, "playback_pause_confirmed" to false)
            )
        } catch (error: Exception) {
            SleepMateLog.addStructured(
                this,
                eventId = DiagnosticEventIds.MEDIA_PAUSE_DISPATCH_FAILED,
                category = DiagnosticEventCategories.PROTECTION_EXECUTION,
                message = "",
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
            message = "",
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
            reconcileForegroundMonitor(getString(R.string.diag_value_monitor_reason_task_removed))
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
                message = "",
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
        unregisterMotionSensor("service_destroyed")
        if (sensorRegistered) {
            // One bounded retry for a transient platform unregister failure.
            unregisterMotionSensor("service_cleanup")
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
        synchronized(cameraWindowStateLock) {
            cameraWindowAcceptingFrames = false
            cameraWindowId++
            resetOpenEyeConfirmationLocked()
        }
        // Close exposure feedback synchronously before service teardown. An analyzer
        // callback may already have passed frame admission and still be sampling luma;
        // close() prevents it from submitting a control request to the dying camera.
        runCameraCleanupStep("close_exposure_controller_during_service_destroy") {
            activeExposureController?.close()
        }
        activeExposureController = null
        // Stop new frames before marking the detector as closing. Even if
        // CameraX rejects analyzer detachment, detector shutdown must continue.
        val analysisAtDestroy = activeImageAnalysis
        val providerAtDestroy = activeCameraProvider
        runCameraCleanupStep("clear_analyzer_during_service_destroy") {
            analysisAtDestroy?.clearAnalyzer()
        }
        val analysisUnboundAtDestroy = runCameraCleanupStep("unbind_analysis_during_service_destroy") {
            analysisAtDestroy?.let { analysis ->
                providerAtDestroy?.unbind(analysis)
                    ?: throw IllegalStateException("Active camera provider reference is unavailable during service destroy")
            }
        }
        // A successful unbind is the decisive boundary: even if clearAnalyzer()
        // failed, CameraX can no longer submit new callbacks for this use case.
        // Keep the references only when unbind itself failed so the executor
        // shutdown gate can protect callbacks queued during lifecycle teardown.
        if (analysisUnboundAtDestroy) {
            if (activeImageAnalysis === analysisAtDestroy) activeImageAnalysis = null
            if (activeCameraProvider === providerAtDestroy) activeCameraProvider = null
        }
        synchronized(detectorLock) {
            // Stop all future session acquisition immediately. closeDetectorIfIdle()
            // retires the pool after LifecycleService reaches DESTROYED; outstanding
            // frame/reset leases keep their own sessions alive until terminal completion.
            detectorClosing = true
        }
        // Let LifecycleService publish DESTROYED before the camera executor is
        // shut down. CameraX may still be detaching lifecycle-bound use cases
        // after an explicit clearAnalyzer/unbind failure; queued callbacks must
        // retain a live executor long enough to close their ImageProxy instances.
        try {
            super.onDestroy()
        } finally {
            // LifecycleService now reports DESTROYED, allowing CameraX to detach
            // lifecycle-bound use cases. Retry once after that transition before
            // deciding whether analyzer callbacks can no longer arrive.
            val lingeringAnalysis = activeImageAnalysis
            if (lingeringAnalysis != null) {
                val lingeringProvider = activeCameraProvider
                val analyzerClearedAfterDestroy = runCameraCleanupStep("retry_analyzer_clear_after_lifecycle_destroy") {
                    lingeringAnalysis?.clearAnalyzer()
                }
                val detachedAfterDestroy = runCameraCleanupStep("retry_analysis_unbind_after_lifecycle_destroy") {
                    lingeringProvider?.unbind(lingeringAnalysis)
                        ?: throw IllegalStateException("Camera provider reference is unavailable after lifecycle destroy")
                }
                // CameraX automatically removes lifecycle-bound use cases when the
                // LifecycleOwner reaches DESTROYED. If explicit unbind still failed,
                // verify the provider's actual binding state before retaining the
                // executor forever. shutdown() still drains callbacks already queued.
                val providerReportsDetached = if (
                    !detachedAfterDestroy && !analyzerClearedAfterDestroy && lingeringProvider != null
                ) {
                    runCameraCleanupStep("verify_analysis_detached_by_destroyed_lifecycle") {
                        if (lingeringProvider.isBound(lingeringAnalysis)) {
                            throw IllegalStateException("CameraX still reports the analysis use case as bound")
                        }
                    }
                } else false
                if (isCameraAnalysisDetached(
                        unbindSucceeded = detachedAfterDestroy,
                        providerReportsDetached = providerReportsDetached,
                        analyzerCleared = analyzerClearedAfterDestroy
                    )
                ) {
                    // A successful clearAnalyzer() is sufficient for executor safety:
                    // no new analyzer callbacks can be submitted. shutdown() drains
                    // callbacks already queued, while in-flight ML Kit leases are gated
                    // separately. Keep the provider unbind attempt independent.
                    if (activeImageAnalysis === lingeringAnalysis) activeImageAnalysis = null
                    if (activeCameraProvider === lingeringProvider) activeCameraProvider = null
                }
            }
            closeDetectorIfIdle()
        }
    }

    private fun createNotificationChannel() {
        ProtectionNotificationPublisher.createChannel(this, PROTECTION_NOTIFICATION_CHANNEL_ID)
    }

    private fun updateNotification(notice: ProtectionNotice, forceRefresh: Boolean = false) {
        val message = ProtectionNoticeText.render(this, notice)
        if (!forceRefresh && lastProtectionNoticeText == message) return
        val instance = System.identityHashCode(this)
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
        try {
            ProtectionNotificationPublisher.publish(this, message, PROTECTION_NOTIFICATION_CHANNEL_ID, NOTIFICATION_ID)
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
        }
    }

    private val experimentBinder = ExperimentBinder()

    inner class ExperimentBinder : android.os.Binder() {
        fun service(): ProtectionService = this@ProtectionService
        fun attachObserver(owner: LifecycleOwner) {
            if (experimentLifecycleOwner !== owner) {
                cancelExperimentCamera(getString(R.string.diag_value_experiment_cancel_observer_replaced))
                experimentCameraJob = null
                synchronized(cameraWindowStateLock) { cameraWindowAcceptingFrames = false; cameraWindowId++ }
            }
            experimentLifecycleOwner = owner
            lastExperimentBitmapCaptureAtElapsedMs = 0L
            experimentRecognition.value = null
            experimentCameraStatus.value = "正在启动摄像头…"
            if (!running.value) startExperimentCamera()
        }
        fun detachObserver(owner: LifecycleOwner) {
            if (experimentLifecycleOwner !== owner) return
            synchronized(cameraWindowStateLock) { cameraWindowAcceptingFrames = false; cameraWindowId++ }
            experimentLifecycleOwner = null
            cancelExperimentCamera(getString(R.string.diag_value_experiment_cancel_observer_stopped))
            experimentCameraJob = null
            experimentRecognition.value = null
            experimentCameraStatus.value = "未连接"
        }
    }

    override fun onBind(intent: Intent): IBinder? {
        super.onBind(intent)
        if (!runtimeInitialized) initializeRuntimeIfNeeded()
        SleepMateLog.addStructuredCritical(
            this,
            eventId = DiagnosticEventIds.SERVICE_BOUND,
            category = DiagnosticEventCategories.LIFECYCLE,
            message = "",
            arguments = mapOf(
                "instance_id" to System.identityHashCode(this),
                "pid" to Process.myPid(),
                "action" to intent.action,
                "elapsed_realtime_ms" to SystemClock.elapsedRealtime() - serviceCreatedAtElapsed,
                "start_id" to lastStartId
            )
        )
        return experimentBinder
    }

    override fun onUnbind(intent: Intent): Boolean {
        experimentLifecycleOwner?.let(experimentBinder::detachObserver)
        SleepMateLog.addStructuredCritical(
            this,
            eventId = DiagnosticEventIds.SERVICE_UNBOUND,
            category = DiagnosticEventCategories.LIFECYCLE,
            message = "",
            arguments = mapOf(
                "instance_id" to System.identityHashCode(this),
                "pid" to Process.myPid(),
                "action" to intent.action,
                "elapsed_realtime_ms" to SystemClock.elapsedRealtime() - serviceCreatedAtElapsed,
                "start_id" to lastStartId
            )
        )
        return super.onUnbind(intent)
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
                SleepMateLog.addStructuredCritical(context, eventId = DiagnosticEventIds.SERVICE_OPERATION_FAILED, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("operation" to "protection_desired_state_read", "exception_class" to error.javaClass.simpleName, "exception_message" to (error.message ?: "")))
                false
            }
        }

        internal fun canRunExperimentCamera(context: Context): Boolean {
            if (running.value) return false
            val persistedProtectionDesired = try {
                context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
                    .getBoolean(KEY_PROTECTION_DESIRED, false)
            } catch (error: Exception) {
                SleepMateLog.addStructuredCritical(context, eventId = DiagnosticEventIds.SERVICE_OPERATION_FAILED, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("operation" to "experiment_camera_protection_state_read", "exception_class" to error.javaClass.simpleName, "exception_message" to (error.message ?: "")))
                return false
            }
            return !persistedProtectionDesired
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
                SleepMateLog.addStructuredCritical(context, eventId = DiagnosticEventIds.SERVICE_OPERATION_FAILED, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("operation" to "protection_desired_state_invalid", "exception_class" to error.javaClass.simpleName, "exception_message" to (error.message ?: "")))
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
        private const val MIN_VALID_ANALYZED_FRAMES = 5
        private const val MIN_VALID_ANALYSIS_COVERAGE_MS = 1000L
        private const val MAX_VALID_ANALYSIS_FRAME_GAP_MS = 1500L
        private const val MIN_VALID_EYE_FRAMES = 5
        private const val MIN_AWAKE_OBSERVATION_DURATION_MS = 1000L
        private const val MIN_SLEEP_CLOSED_EYE_RATIO = 0.80f
        private const val MIN_AWAKE_RATIO = 0.25f
        private const val MAX_AWAKE_UNKNOWN_FRAME_RATIO = 0.60f
        private const val MAX_SLEEP_UNKNOWN_FRAME_RATIO = 0.50f
        private const val CAMERA_WINDOW_MS = 5_000L
        private const val CAMERA_PROVIDER_TIMEOUT_MS = 10_000L
        private const val CAMERA_TASK_DRAIN_TIMEOUT_MS = 5_000L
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
        // Keep the existing channel ID so Android retains user-controlled notification settings.
        const val PROTECTION_NOTIFICATION_CHANNEL_ID = "sleepguard_protection"
        private const val USAGE_EVENTS_QUERY_TIMEOUT_MS = 8_000L
        private const val USAGE_EVENTS_QUERY_RETURN_MARGIN_MS = 100L
        private const val USAGE_EVENT_LOG_SAMPLE_LIMIT = 10
        private const val HOME_CONFIRMATION_TIMEOUT_MS = 1_500L
        private const val DEVICE_LOCK_SCREEN_OFF_CONFIRMATION_TIMEOUT_MS = 3_000L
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
                        reason = "app_reopened",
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
                    SleepMateLog.addStructuredCritical(context, eventId = DiagnosticEventIds.SERVICE_OPERATION_FAILED, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("operation" to "protection_desired_state_write", "exception_class" to error.javaClass.simpleName, "exception_message" to (error.message ?: "")))
                } finally {
                    lifecycleRequests.clear()
                    // Remove the confirmation overlay immediately on an explicit stop.
                    // onDestroy() keeps the same cleanup as a lifecycle fallback.
                    activeInstance?.dismissSleepPrompt()
                    try {
                        context.stopService(Intent(context, ProtectionService::class.java))
                    } catch (error: Exception) {
                        lifecycleRequests.clearStopPending()
                        SleepMateLog.addStructuredCritical(context, eventId = DiagnosticEventIds.SERVICE_OPERATION_FAILED, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("operation" to "protection_service_stop", "exception_class" to error.javaClass.simpleName, "exception_message" to (error.message ?: "")))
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
                            SleepMateLog.addStructuredCritical(context, eventId = DiagnosticEventIds.SERVICE_OPERATION_FAILED, category = DiagnosticEventCategories.NOTIFICATION, message = "", arguments = mapOf("operation" to "notification_clear_after_stop", "exception_class" to error.javaClass.simpleName, "exception_message" to (error.message ?: "")))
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
internal fun shouldAdmitForegroundCameraFrame(
    screenInteractive: Boolean,
    deviceInteractive: Boolean,
    targetAppForeground: Boolean,
    keyguardLocked: Boolean
): Boolean = screenInteractive && deviceInteractive && targetAppForeground && !keyguardLocked

internal fun shouldShutdownCameraExecutor(
    inFlightDetectorTasks: Int,
    cameraAnalysisDetached: Boolean
): Boolean = inFlightDetectorTasks == 0 && cameraAnalysisDetached

internal fun isCameraAnalysisDetached(
    unbindSucceeded: Boolean,
    providerReportsDetached: Boolean,
    analyzerCleared: Boolean = false
): Boolean = unbindSucceeded || providerReportsDetached || analyzerCleared


internal fun tryAcquireSleepConfirmation(triggered: AtomicBoolean): Boolean =
    triggered.compareAndSet(false, true)
internal fun isHomeLauncherConfirmed(
    usageQuerySucceeded: Boolean,
    freshResumedEvent: Boolean,
    latestResumedPackage: String?,
    homePackage: String
): Boolean = usageQuerySucceeded && freshResumedEvent && latestResumedPackage == homePackage
