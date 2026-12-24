package com.sleepmate.app

import android.app.ActivityManager
import android.app.Notification
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.TotalCaptureResult
import android.os.Build
import android.media.AudioManager
import android.view.KeyEvent
import android.os.IBinder
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.os.Process
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.graphics.Bitmap
import android.graphics.Matrix
import android.view.Surface
import android.view.WindowManager
import androidx.camera.core.CameraState
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraSelector
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Observer
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.LinkedHashSet
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class ProtectionService : LifecycleService(), SensorEventListener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val cameraExecutor: ExecutorService = Executors.newSingleThreadExecutor()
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
    private lateinit var sensorManager: SensorManager
    private lateinit var usageStatsManager: UsageStatsManager
    private val usageEventsQueryExecutor = ProcessUsageEventsQueryExecutor.instance
    private var screenReceiverRegistered = false
    private var runtimeInitialized = false

    @Volatile private var targetAppForeground = false
    // False means selected-app visibility is unknown, not that it is confirmed invisible.
    @Volatile private var foregroundStateKnown = false
    private var lastForegroundPackage: String? = null
    private var lastForegroundEventTimestamp = 0L
    private var lastUsageEventQueryAt = 0L
    private var lastInitialUsageRecoveryAttemptElapsedMs = 0L
    // After an empty 24-hour reconstruction, do not convert "no known Activity"
    // into a confirmed background state until a fresh lifecycle event arrives.
    private var awaitingForegroundLifecycleEventAfterRecovery = false
    // A delayed historical lifecycle record must not release a recovery wait.
    private var awaitingForegroundLifecycleEventAfterTimestamp = 0L
    // Shared lifecycle state for startup replay and incremental UsageEvents.
    private var usageActivityState = UsageActivityState()
    // Older resumed records can become stale when an OEM/force-stop path omits PAUSED.
    private val latestResumedActivityKey get() = usageActivityState.latestActivityKey
    private val processedUsageEvents = LinkedHashSet<String>()
    private var foregroundMonitorJob: Job? = null
    private var lastMonitorHeartbeatAt = 0L
    private var lastLoggedForegroundPackage: String? = null
    private var lastStartAction: String = "尚未收到启动请求"
    private var lastStartId: Int = 0
    private var sensorRegistered = false
    private var motionSensorAccuracyReliable = true
    private var motionReference: AccelerometerReference? = null
    private var motionDiagnosticSampleCountInRound = 0
    private var sensorRegisteredAtElapsedMs = 0L
    @Volatile private var lastSensorEventAtElapsedMs = 0L
    private var lastInvalidMotionSampleLogAtElapsedMs = 0L
    @Volatile private var firstSuccessfulFrameArrivalElapsedMs = 0L
    @Volatile private var firstAcceptedFaceResultElapsedMs = 0L
    @Volatile private var firstMlKitResultCompletedAtElapsedMs = 0L
    @Volatile private var lastSuccessfulFrameArrivalElapsedMs = 0L
    @Volatile private var maxSuccessfulFrameGapMs = 0L
    @Volatile private var awakeConfirmedInWindow = false
    // Decision evidence is scoped to one usable single-face evidence generation; diagnostic totals remain window-wide.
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
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
        val rightEyeX: Float?,
        val rightEyeY: Float?,
        val leftEyeX: Float?,
        val leftEyeY: Float?
    )

    internal data class ExperimentRecognitionSnapshot(
        val frameWidth: Int,
        val frameHeight: Int,
        val faces: List<ExperimentFaceSnapshot>,
        val targetIndex: Int?,
        val diagnosticItems: List<Pair<String, String>>,
        val frameBitmap: Bitmap
    )

    private data class CameraWindowResult(
        val analysisWindowValid: Boolean,
        val awakeConfirmed: Boolean,
        val sleepCandidate: Boolean
    )
    private data class CameraFrameAdmission(
        val dropReason: String?,
        val detector: SharedMlKitDetectionCore?,
        val frameEntryCount: Int,
        val detectorLease: DetectorSessionPool.Lease<SharedMlKitDetectionCore>? = null,
        val staleCallbackCount: Long? = null,
        val activeWindowId: Long? = null,
        val frameArrivalElapsedMs: Long = 0L,
        val orientationAdmissionGeneration: Long? = null,
        val eyeEvidenceEpoch: Long = 0L
    )
    @Volatile private var cameraTaskDrainTimedOutInWindow = false
    internal val experimentRecognition = MutableStateFlow<ExperimentRecognitionSnapshot?>(null)
    internal val experimentCameraStatus = MutableStateFlow("未连接")
    @Volatile private var experimentLifecycleOwner: LifecycleOwner? = null
    @Volatile private var lastExperimentBitmapCaptureAtElapsedMs = 0L
    private val cameraWindowStateLock = Any()
    private var lastActivityAt = 0L
    private var stillSince = 0L
    private var motionDiagnosticWindowStartedAtElapsedMs = 0L
    private var motionDiagnosticSampleCount = 0
    private var motionDiagnosticMotionSampleCount = 0
    private var motionDiagnosticStillSampleCount = 0
    private var motionDiagnosticStateTransitionCount = 0
    private var lastMotionDiagnosticClassification: Boolean? = null
    @Volatile private var analyzedFrameCount = 0
    @Volatile private var analyzeFrameEntryCountInWindow = 0
    // Stale callbacks belong to no active window; keep only a process-wide diagnostic count.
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
    private var serviceCreatedAtElapsed = 0L
    private val triggered = AtomicBoolean(false)

    // Read diagnostic switches once per admitted frame. A user toggle takes
    // effect on the next frame without repeated preference reads in callback locks.
    private fun shouldCollectVerboseCameraDiagnostics(): Boolean =
        SleepMateLog.isLoggingEnabled(this) &&
            SleepMateLog.isVerboseCameraDiagnosticsEnabled(this)
    @Volatile private var screenInteractive = true
    @Volatile private var lastNotificationMessage: String? = null

    private var detectionJob: Job? = null
    private var cameraJob: Job? = null
    private var sleepPromptJob: Job? = null
    private var sleepPromptView: android.view.View? = null
    private var experimentCameraJob: Job? = null
    private var protectionJob: Job? = null
    private val cameraMutex = Mutex()
    // Foreground refresh can be requested by both the monitor and service reconciliation.
    // Keep state reconstruction serialized while UsageEvents I/O runs off the main thread.
    private val foregroundRefreshMutex = Mutex()
    // Invalidates results whose UsageEvents read overlapped a screen-off or target change.
    private val foregroundRefreshGeneration = AtomicLong(0L)
    @Volatile private var cameraWindowId = 0L
    // Invalidates results captured before a display-orientation boundary.
    // Guarded by cameraWindowStateLock; closes admission at the window deadline
    // while allowing callbacks admitted before that point to finish normally.
    private var cameraWindowAcceptingFrames = false
    private var eyeEvidenceEpochInWindow = 0L
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    SleepMateLog.add(this@ProtectionService, "屏幕关闭广播；暂停前台应用监测")
                    foregroundRefreshGeneration.incrementAndGet()
                    screenInteractive = false
                    // Foreground state is no longer trustworthy while the screen is
                    // off: UsageEvents are not polled during this period. Invalidate
                    // the cached boolean so a failed screen-on query cannot restart
                    // detection using a package that was foreground before screen-off.
                    targetAppForeground = false
                    foregroundStateKnown = false
                    // Events are not polled while the screen is off. Force a fresh
                    // bounded history reconstruction when monitoring resumes.
                    lastUsageEventQueryAt = 0L
                    lastInitialUsageRecoveryAttemptElapsedMs = 0L
                    awaitingForegroundLifecycleEventAfterRecovery = false
                    awaitingForegroundLifecycleEventAfterTimestamp = 0L
                    lastForegroundEventTimestamp = 0L
                    usageActivityState = UsageActivityState()
                    processedUsageEvents.clear()
                    stopForegroundMonitor()
                    // Screen-off is an explicit termination condition for a committed
                    // protection run; cancel it before clearing the candidate state.
                    protectionJob?.cancel()
                    protectionJob = null
                    triggered.set(false)
                    detectionJob?.cancel()
                    detectionJob = null
                    dismissSleepPrompt()
                    cameraJob?.cancel()
                    cameraJob = null
                    cancelExperimentCamera("屏幕关闭")
                    experimentCameraJob = null
                    experimentRecognition.value = null
                    experimentCameraStatus.value = "摄像头已暂停"
                    stillSince = 0L
                    synchronized(cameraWindowStateLock) {
                        cameraWindowAcceptingFrames = false
                        cameraWindowId++
                        resetOpenEyeConfirmationLocked()
                    }
                    unregisterMotionSensor("屏幕关闭", "暂停全部检测")
                    if (running.value) updateNotificationIfChanged("睡眠保护已启动，正在等待监测条件")
                }
                Intent.ACTION_USER_PRESENT -> {
                    if (!running.value && experimentLifecycleOwner != null) {
                        startExperimentCamera()
                    }
                }
                Intent.ACTION_SCREEN_ON -> {
                    screenInteractive = true
                    SleepMateLog.add(this@ProtectionService, "屏幕亮起广播；检查并恢复前台应用监测")
                    // Keep permission reconciliation alive even when Usage
                    // Access is currently revoked; refreshForegroundState will
                    // remain unknown until a successful query becomes possible.
                    // A newly started monitor performs its first refresh asynchronously;
                    // avoid issuing a second query or rescheduling the same detection.
                    if (running.value) {
                        // The monitor's first refresh is asynchronous. Do not publish
                        // the cached targetAppForeground value here: screen-off has
                        // deliberately reset it to false, so doing so can overwrite
                        // the recovery result with a stale "left selected app" notice.
                        updateNotificationIfChanged("睡眠保护已启动，正在等待监测条件")
                        startForegroundMonitor()
                    } else if (experimentLifecycleOwner != null) {
                        startExperimentCamera()
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        serviceCreatedAtElapsed = SystemClock.elapsedRealtime()
        SleepMateLog.addCritical(
            this,
            "保护服务 onCreate；instance=${System.identityHashCode(this)}；pid=${Process.myPid()}；elapsedRealtime=$serviceCreatedAtElapsed；thread=${Thread.currentThread().name}；说明=单独记录创建时刻，用于区分绑定创建与启动命令交付延迟"
        )
        // Build 1781 behavior: a bind-created replacement can otherwise wait
        // indefinitely for Activity recreation before receiving ACTION_RECOVER.
        // Normal startService/startForegroundService delivery arrives before this
        // bounded fallback and makes the guard below a no-op.
        android.os.Handler(mainLooper).postDelayed({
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
                    "服务恢复诊断：实例创建250毫秒后仍未收到onStartCommand；instance=${System.identityHashCode(this)}；pid=${Process.myPid()}；running=${running.value}；期望保持开启=true；动作=沿用1781逻辑主动补发一次RECOVER启动请求"
                )
                try {
                    lifecycleRequests.withLock {
                        requestServiceStartLocked(this, ACTION_RECOVER)
                    }
                    SleepMateLog.addCritical(
                        this,
                        "服务恢复请求已提交；instance=${System.identityHashCode(this)}；pid=${Process.myPid()}；action=$ACTION_RECOVER"
                    )
                } catch (error: Exception) {
                    SleepMateLog.addCritical(
                        this,
                        "实例创建后的RECOVER补发失败：${error.javaClass.simpleName}: ${error.message}"
                    )
                    Log.e(TAG, "延迟服务恢复请求失败", error)
                }
            }
        }, 250L)
    }

    /**
     * Formal-monitoring dependencies are initialized only after Android accepts
     * the foreground notification. A bind-only experiment may register the shared
     * screen receiver earlier, but does not initialize sensors or UsageStats.
     */
    private fun initializeRuntimeAfterForegroundPromotion() {
        if (runtimeInitialized) return
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        usageStatsManager = getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        registerScreenReceiverIfNeeded()
        runtimeInitialized = true
    }

    // A bind-created experiment service needs screen transitions even though it
    // has not entered formal foreground monitoring.
    private fun registerScreenReceiverIfNeeded() {
        if (screenReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(screenReceiver, filter, RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(screenReceiver, filter)
            }
            screenReceiverRegistered = true
        } catch (error: Exception) {
            SleepMateLog.add(
                this,
                "屏幕状态接收器注册失败；实验页仍由 Activity 生命周期控制；${error.javaClass.simpleName}: ${error.message}"
            )
            Log.w(TAG, "Unable to register screen-state receiver", error)
        }
        screenInteractive = (getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
    }

    private fun recordServiceCreationDiagnostics() {
        val instanceId = System.identityHashCode(this)
        try {
            val lifecyclePrefs = getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            val previousInstanceId = lifecyclePrefs.getInt("last_service_instance", 0)
            val previousPid = lifecyclePrefs.getInt("last_service_pid", -1)
            val previousCreatedAt = lifecyclePrefs.getLong("last_service_created_at", 0L)
            if (previousInstanceId != 0) {
                SleepMateLog.add(this, "检测到上一次服务实例记录；previousInstance=$previousInstanceId；previousPid=$previousPid；previousCreatedElapsed=$previousCreatedAt；currentInstance=$instanceId；currentPid=${Process.myPid()}；pidChanged=${previousPid != Process.myPid()}；说明=记录可确认实例变化，但不能单凭此记录确定系统回收原因")
            }
            lifecyclePrefs.edit()
                .putInt("last_service_instance", instanceId)
                .putInt("last_service_pid", Process.myPid())
                .putLong("last_service_created_at", serviceCreatedAtElapsed)
                .apply()
        } catch (error: Exception) {
            Log.e(TAG, "Unable to read or persist service-instance diagnostics; continuing service initialization", error)
        }
        SleepMateLog.add(this, "服务实例创建；instance=$instanceId；pid=${Process.myPid()}；elapsedRealtime=$serviceCreatedAtElapsed；期望保持开启=${isProtectionDesired(this)}；说明=等待系统调用onStartCommand后再决定是否启动前台服务")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val startCommandEnteredAtElapsedMs = SystemClock.elapsedRealtime()
        var foregroundPromotionElapsedMs = -1L
        lastStartAction = intent?.action ?: "系统重建（intent=null）"
        lastStartId = startId
        SleepMateLog.addCritical(
            this,
            "保护服务 onStartCommand 入口；instance=${System.identityHashCode(this)}；pid=${Process.myPid()}；startId=$startId；action=$lastStartAction；flags=$flags；实例创建至命令入口耗时=${SystemClock.elapsedRealtime() - serviceCreatedAtElapsed}毫秒；thread=${Thread.currentThread().name}"
        )
        val isServiceRecreation = intent == null || intent.action == ACTION_RECOVER
        val requiresFreshForegroundRecovery = isServiceRecreation || intent?.action == ACTION_START
        if (requiresFreshForegroundRecovery) {
            // A recovered or explicitly restarted formal monitor must not reuse
            // an Activity reducer/cursor left by an earlier protection session.
            // This also covers a bound experiment page keeping this service instance
            // alive after formal protection was stopped.
            foregroundStateKnown = false
            targetAppForeground = false
            lastUsageEventQueryAt = 0L
            lastInitialUsageRecoveryAttemptElapsedMs = 0L
            lastForegroundEventTimestamp = 0L
            usageActivityState = UsageActivityState()
            processedUsageEvents.clear()
            lastForegroundPackage = null
            lastLoggedForegroundPackage = null
            awaitingForegroundLifecycleEventAfterRecovery = false
            awaitingForegroundLifecycleEventAfterTimestamp = 0L
            SleepMateLog.add(
                this,
                if (isServiceRecreation) {
                    "服务恢复：清除旧前台状态及Activity回放游标，重新确认当前所选应用"
                } else {
                    "正式保护重新启动：清除上一轮Activity状态及回放游标，重新确认当前所选应用"
                }
            )
        }
        awaitingForegroundLifecycleEventAfterRecovery = isServiceRecreation
        awaitingForegroundLifecycleEventAfterTimestamp = if (isServiceRecreation) {
            (System.currentTimeMillis() - 1_000L).coerceAtLeast(1L)
        } else {
            0L
        }
        val deliveredStartRequestId = intent
            ?.getLongExtra(EXTRA_START_REQUEST_ID, -1L)
            ?.takeIf { it >= 0L }
        // Keep the request pending until the foreground transition succeeds
        // or the saved protection intent rejects it.
        // Serialize that decision with explicit start/stop calls so a stop
        // cannot slip between the desired-state check and foreground startup.
        val foregroundStarted = try {
            // Channel creation is required before posting, but does not need to
            // hold the lifecycle request lock that serializes explicit stop/start.
            createNotificationChannel()
            lifecycleRequests.acceptStartDelivery(
                deliveredStartRequestId,
                { isProtectionDesired(this) }
            ) {
                // Re-delivered reconcile/selection-change requests must not replace
                // an active detection or sleep-confirmation status with the startup text.
                val defaultNotificationMessage = "睡眠保护已启动，正在等待监测条件"
                val initialNotificationMessage =
                    if (!isServiceRecreation && running.value) {
                        lastNotificationMessage ?: defaultNotificationMessage
                    } else {
                        defaultNotificationMessage
                    }
                lastNotificationMessage = initialNotificationMessage
                startForeground(NOTIFICATION_ID, notification(initialNotificationMessage))
                foregroundPromotionElapsedMs =
                    SystemClock.elapsedRealtime() - startCommandEnteredAtElapsedMs
                // Publish running only after Android has accepted the foreground-service
                // transition. If startForeground throws, callers must not see a live service.
                running.value = true
            }
        } catch (error: Exception) {
            recordServiceCreationDiagnostics()
            SleepMateLog.addCritical(
                this,
                "保护服务未能进入前台；保留用户开启意图并发布恢复提示；异常=${error.javaClass.simpleName}: ${error.message}"
            )
            lifecycleRequests.withLock {
                // A failed foreground transition must stop all formal monitoring
                // work before publishing recovery. A bound experiment observer is
                // retained by stopFormalProtection() and is not treated as a stop.
                stopFormalProtection()
                notifyRecoveryRequired(this@ProtectionService, "等待系统允许恢复")
                stopSelf(startId)
            }
            return START_NOT_STICKY
        }
        if (!foregroundStarted) {
            recordServiceCreationDiagnostics()
            SleepMateLog.add(this, "收到启动/恢复请求，但用户期望状态为关闭；拒绝启动服务；action=${intent?.action ?: "系统重建（intent=null）"}")
            stopSelf(startId)
            return START_NOT_STICKY
        }
        // Serialize the formal takeover with explicit stop. A stop can arrive
        // after startForeground() succeeds but before this setup runs; without
        // this second gate, the stale start would cancel the bound experiment
        // camera and restart formal monitoring after the user had stopped it.
        val formalSetupAccepted = lifecycleRequests.withLock {
            if (lifecycleRequests.isStopPending() || !running.value) {
                false
            } else {
                initializeRuntimeAfterForegroundPromotion()
                // Formal protection takes the single service-owned camera. The
                // experiment observer remains attached and resumes after formal stop.
                cancelExperimentCamera("正式保护接管摄像头")
                experimentCameraJob = null
                experimentRecognition.value = null

                // Let refreshForegroundState() load the selected targets first.
                // A changed target list invalidates any older foreground decision.
                val requiresImmediateForegroundRefresh = intent == null ||
                    intent.action == ACTION_START ||
                    intent.action == ACTION_RECOVER ||
                    intent.action == ACTION_SELECTION_CHANGED ||
                    intent.action == ACTION_RECONCILE
                if (requiresImmediateForegroundRefresh) {
                    foregroundRefreshGeneration.incrementAndGet()
                    if (
                        intent == null ||
                        intent.action == ACTION_START ||
                        intent.action == ACTION_RECOVER ||
                        intent.action == ACTION_SELECTION_CHANGED
                    ) {
                        lastInitialUsageRecoveryAttemptElapsedMs = 0L
                    }
                }
                if (requiresImmediateForegroundRefresh && foregroundMonitorJob?.isActive == true) {
                    val refreshGeneration = foregroundRefreshGeneration.get()
                    scope.launch {
                        try {
                            refreshForegroundState(refreshGeneration)
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            if (!screenInteractive || refreshGeneration != foregroundRefreshGeneration.get()) {
                                return@launch
                            }
                            SleepMateLog.add(
                                this@ProtectionService,
                                "服务恢复/监测应用列表变更后立即刷新前台状态失败；转为未知并暂停检测：" +
                                    "${error.javaClass.simpleName}: ${error.message}"
                            )
                            markForegroundStateUnknown(
                                reason = "服务恢复/监测应用列表变更后的前台刷新异常：${error.javaClass.simpleName}",
                            )
                        }
                    }
                }
                startForegroundMonitor()
                true
            }
        }
        if (!formalSetupAccepted) {
            SleepMateLog.add(
                this,
                "正式服务已收到停止请求；跳过过期启动命令的监测初始化；startId=$startId"
            )
            return START_NOT_STICKY
        }
        scope.launch(Dispatchers.IO) {
            recordServiceCreationDiagnostics()
            SleepMateLog.add(
                this@ProtectionService,
                "onStartCommand已完成前台提升；instance=${System.identityHashCode(this@ProtectionService)}；pid=${Process.myPid()}；startId=$startId；action=$lastStartAction；服务重建=$isServiceRecreation；onStartCommand到startForeground耗时=${foregroundPromotionElapsedMs}毫秒；服务实例创建后耗时=${SystemClock.elapsedRealtime() - serviceCreatedAtElapsed}毫秒；监测循环活动=${foregroundMonitorJob?.isActive == true}"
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
        if (!screenInteractive) {
            SleepMateLog.add(this, "未启动前台监测循环：屏幕处于关闭状态")
            return
        }
        if (foregroundMonitorJob?.isActive == true) return
        lastMonitorHeartbeatAt = SystemClock.elapsedRealtime()
        foregroundMonitorJob = scope.launch {
            while (isActive) {
                val refreshGeneration = foregroundRefreshGeneration.get()
                try {
                    refreshForegroundState(refreshGeneration)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // A newer refresh may have superseded this poll while it was
                    // waiting for the foreground mutex. Its failure is no longer
                    // authoritative and must not publish an unknown state.
                    if (!screenInteractive || refreshGeneration != foregroundRefreshGeneration.get()) {
                        continue
                    }
                    SleepMateLog.add(this@ProtectionService, "前台监测循环异常；前台状态转为未知并暂停检测，稍后重试：${e.javaClass.simpleName}: ${e.message}")
                    Log.e(TAG, "前台应用监测循环执行失败", e)
                    // An unexpected query/reducer failure means the cached foreground
                    // package is no longer authoritative. Never keep camera/sensor work
                    // running on the basis of that stale snapshot.
                    markForegroundStateUnknown(
                        reason = "前台监测循环异常：${e.javaClass.simpleName}",
                    )
                }
                val now = SystemClock.elapsedRealtime()
                if (now - lastMonitorHeartbeatAt >= MONITOR_HEARTBEAT_LOG_INTERVAL_MS) {
                    lastMonitorHeartbeatAt = now
                    SleepMateLog.add(this@ProtectionService, "前台监测心跳正常；instance=${System.identityHashCode(this@ProtectionService)}；pid=${Process.myPid()}；循环活动=${foregroundMonitorJob?.isActive == true}；屏幕亮起=$screenInteractive；前台状态已确认=$foregroundStateKnown；目标应用前台=$targetAppForeground；最近识别=$lastForegroundPackage")
                }
                delay(if (targetAppForeground) ACTIVE_FOREGROUND_POLL_MS else IDLE_FOREGROUND_POLL_MS)
            }
        }
        // Start the first foreground query before doing synchronous diagnostics.
        scope.launch(Dispatchers.IO) {
            SleepMateLog.add(
                this@ProtectionService,
                "前台应用监测循环已启动；心跳日志间隔=${MONITOR_HEARTBEAT_LOG_INTERVAL_MS / 60_000L}分钟；屏幕亮起=$screenInteractive"
            )
        }
    }

    private fun stopForegroundMonitor() {
        if (foregroundMonitorJob != null) SleepMateLog.add(this, "前台应用监测循环已请求停止/暂停")
        foregroundMonitorJob?.cancel()
        foregroundMonitorJob = null
    }

    private suspend fun refreshForegroundState(
        requestGeneration: Long = foregroundRefreshGeneration.get()
    ): Boolean = foregroundRefreshMutex.withLock {
        // A refresh queued behind an older UsageEvents read must not become
        // current merely because it acquires the mutex after a newer recovery.
        if (!screenInteractive || requestGeneration != foregroundRefreshGeneration.get()) {
            return@withLock false
        }
        refreshForegroundStateLocked(requestGeneration)
    }

    private suspend fun refreshForegroundStateLocked(refreshGeneration: Long): Boolean {
        val selected = try {
            MediaAppPreferences.getSelectedPackages(this)
        } catch (error: Exception) {
            if (!screenInteractive || refreshGeneration != foregroundRefreshGeneration.get()) {
                return false
            }
            SleepMateLog.add(
                this,
                "所选应用配置读取失败：${error.javaClass.simpleName}: ${error.message}；前台状态转为未知，暂停检测并稍后重试"
            )
            Log.e(TAG, "读取所选监测应用配置失败", error)
            markForegroundStateUnknown("所选应用配置读取异常")
            return false
        }
        // Preference reads can overlap a selection commit. Only the generation
        // that began this refresh may act on the returned snapshot, including the
        // empty-selection fast path below.
        if (!screenInteractive || refreshGeneration != foregroundRefreshGeneration.get()) {
            return false
        }
        // With no selected targets there is nothing to monitor. Avoid checking
        // Usage Access/keyguard state or replaying UsageEvents until a target exists.
        if (selected.isEmpty()) {
            lastUsageEventQueryAt = 0L
            lastInitialUsageRecoveryAttemptElapsedMs = 0L
            lastForegroundEventTimestamp = 0L
            usageActivityState = UsageActivityState()
            processedUsageEvents.clear()
            awaitingForegroundLifecycleEventAfterRecovery = false
            awaitingForegroundLifecycleEventAfterTimestamp = 0L
            lastForegroundPackage = null
            lastLoggedForegroundPackage = null
            setTargetAppForeground(false)
            return true
        }
        if (isKeyguardLockedSafely()) {
            markForegroundStateUnknown(
                reason = "设备仍处于锁屏状态",
                resetRecoveryThrottle = true,
            )
            return false
        }
        if (!hasUsageAccess()) {
            markForegroundStateUnknown("使用情况访问权限不可用", resetRecoveryThrottle = true)
            return false
        }
        // Resolve the launcher once per poll. Initial recovery may replay many
        // UsageEvents; querying PackageManager inside that loop repeats the same work.
        val defaultLauncherPackage = getDefaultLauncherPackage()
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
            val outcome = withContext(Dispatchers.IO) {
                usageEventsQueryExecutor.execute(USAGE_EVENTS_QUERY_TIMEOUT_MS) {
                    val events = usageStatsManager.queryEvents(startTime, now) ?: return@execute null
                    val result = ArrayList<UsageEventSnapshot>()
                    val event = UsageEvents.Event()
                    while (events.hasNextEvent()) {
                        events.getNextEvent(event)
                        val relevantLifecycleEvent =
                            isUsageActivityResumedEvent(event.eventType, Build.VERSION.SDK_INT) ||
                                isUsageActivityPausedEvent(event.eventType, Build.VERSION.SDK_INT) ||
                                isUsageActivityStoppedEvent(event.eventType, Build.VERSION.SDK_INT) ||
                                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                                    (event.eventType == UsageEvents.Event.DEVICE_SHUTDOWN ||
                                        event.eventType == UsageEvents.Event.DEVICE_STARTUP))
                        if (relevantLifecycleEvent) {
                            result += UsageEventSnapshot(
                                event.timeStamp,
                                event.eventType,
                                event.packageName,
                                event.className
                            )
                        }
                    }
                    result
                }
            }

            when (outcome) {
                is UsageEventsQueryExecutor.Outcome.Success -> {
                    val snapshots = outcome.value
                    if (snapshots == null) {
                        if (!screenInteractive || refreshGeneration != foregroundRefreshGeneration.get()) return null
                        SleepMateLog.add(this@ProtectionService, "UsageStats前台事件查询返回null；本轮状态转为未知并稍后重试")
                        markForegroundStateUnknown("UsageEvents查询返回null")
                    }
                    return snapshots
                }
                UsageEventsQueryExecutor.Outcome.TimedOut -> {
                    if (screenInteractive && refreshGeneration == foregroundRefreshGeneration.get()) {
                        SleepMateLog.add(this@ProtectionService, "UsageEvents查询超过${USAGE_EVENTS_QUERY_TIMEOUT_MS}毫秒；本轮保持未知，等待底层查询结束")
                        markForegroundStateUnknown("UsageEvents查询超时")
                    }
                    return null
                }
                UsageEventsQueryExecutor.Outcome.Busy -> {
                    if (screenInteractive && refreshGeneration == foregroundRefreshGeneration.get()) {
                        val recovered = usageEventsQueryExecutor.recoverIfStuck(USAGE_EVENTS_STUCK_RECOVERY_MS)
                        SleepMateLog.add(
                            this@ProtectionService,
                            if (recovered) {
                                "UsageEvents查询持续占用超过${USAGE_EVENTS_STUCK_RECOVERY_MS}毫秒；已隔离旧查询并启用替代线程"
                            } else {
                                "上一条UsageEvents查询仍未结束；本轮不启动并行查询"
                            }
                        )
                        markForegroundStateUnknown("UsageEvents查询仍在执行")
                    }
                    return null
                }
                is UsageEventsQueryExecutor.Outcome.Failed -> {
                    if (!screenInteractive || refreshGeneration != foregroundRefreshGeneration.get()) return null
                    val error = outcome.error
                    if (error is CancellationException) throw error
                    SleepMateLog.add(
                        this@ProtectionService,
                        "UsageStats前台事件查询/读取失败：${error.javaClass.simpleName}: ${error.message}；状态转为未知，稍后重试"
                    )
                    Log.e(TAG, "前台应用事件查询/读取失败", error)
                    markForegroundStateUnknown("UsageEvents查询或读取异常")
                    return null
                }
                UsageEventsQueryExecutor.Outcome.Closed -> {
                    if (screenInteractive && refreshGeneration == foregroundRefreshGeneration.get()) {
                        markForegroundStateUnknown("UsageEvents查询执行器已关闭")
                    }
                    return null
                }
            }
        }

        val isInitialRecovery = lastUsageEventQueryAt == 0L
        val snapshots: List<UsageEventSnapshot>
        if (isInitialRecovery) {
            // Widen the startup replay only while the current foreground Activity
            // remains unresolved. The 24-hour value is a hard upper bound, not a
            // mandatory scan duration.
            if (lastInitialUsageRecoveryAttemptElapsedMs > 0L &&
                nowElapsedMs - lastInitialUsageRecoveryAttemptElapsedMs < INITIAL_USAGE_RECOVERY_RETRY_MS
            ) {
                markForegroundStateUnknown(
                    reason = "前台历史恢复仍处于重试间隔内",
                )
                return false
            }
            lastInitialUsageRecoveryAttemptElapsedMs = nowElapsedMs.coerceAtLeast(1L)

            // Escalate only when the shorter history cannot reconstruct an active
            // Activity. The 24-hour window remains a hard recovery bound.
            val recoveryWindows = longArrayOf(
                INITIAL_USAGE_EVENT_PRIMARY_WINDOW_MS,  // 1-hour normal fast path
                INITIAL_USAGE_EVENT_FALLBACK_WINDOW_MS // 24-hour fallback maximum
            )
            var resolvedRecentSnapshots: List<UsageEventSnapshot>? = null
            var resolvedState: UsageActivityState? = null
            var resolvedLastForegroundEventTimestamp = 0L
            // Retain the widest successfully reconstructed state even when no
            // Activity is currently resumed. A later retry can then read only
            // events newer than this anchor instead of replaying 24 hours again.
            var continuationState: UsageActivityState? = null
            var continuationRecentSnapshots: List<UsageEventSnapshot> = emptyList()
            var continuationLastForegroundEventTimestamp = 0L
            for (windowMs in recoveryWindows) {
                val candidate = readEvents((now - windowMs).coerceAtLeast(0L)) ?: return false
                // Do not widen an obsolete query after a screen or selection change.
                if (!screenInteractive || refreshGeneration != foregroundRefreshGeneration.get()) {
                    return false
                }
                val recovered = withContext(Dispatchers.Default) {
                    val state = UsageActivityState()
                    val recentEvents = ArrayList<UsageEventSnapshot>()
                    var latestResumedTimestamp = 0L
                    val overlapStart = (now - USAGE_EVENT_OVERLAP_MS).coerceAtLeast(0L)
                    for ((index, item) in candidate.withIndex()) {
                        // A large replay is CPU work too. Stop it promptly when the
                        // target selection or screen state invalidates this snapshot.
                        if ((index and 0x3F) == 0 &&
                            (!screenInteractive || refreshGeneration != foregroundRefreshGeneration.get())
                        ) {
                            return@withContext null
                        }
                        reduceUsageActivityState(
                            state, item.eventType, item.packageName,
                            item.className, Build.VERSION.SDK_INT, item.timestamp
                        )
                        if (item.timestamp >= overlapStart) recentEvents += item
                        if (isUsageActivityResumedEvent(item.eventType, Build.VERSION.SDK_INT) &&
                            item.timestamp > latestResumedTimestamp
                        ) {
                            latestResumedTimestamp = item.timestamp
                        }
                    }
                    Triple(state, recentEvents, latestResumedTimestamp)
                } ?: return false
                if (!screenInteractive || refreshGeneration != foregroundRefreshGeneration.get()) {
                    return false
                }
                val candidateState = recovered.first
                val candidateLatest = candidateState.latestActivityKey
                val latestResumeCount = candidateLatest?.let { candidateState.resumedCounts[it] ?: 0 } ?: 0
                val activePageSummary = candidateState.resumedCounts.entries.joinToString(",") { entry ->
                    "${entry.key.substringBefore('\u0000')}/${entry.key.substringAfter('\u0000')}×${entry.value}"
                }
                val replayEventTail = candidate.takeLast(10).joinToString(" || ") { item ->
                    val typeName = when {
                        isUsageActivityResumedEvent(item.eventType, Build.VERSION.SDK_INT) -> "RESUMED"
                        isUsageActivityPausedEvent(item.eventType, Build.VERSION.SDK_INT) -> "PAUSED"
                        isUsageActivityStoppedEvent(item.eventType, Build.VERSION.SDK_INT) -> "STOPPED"
                        item.eventType == UsageEvents.Event.DEVICE_SHUTDOWN -> "DEVICE_SHUTDOWN"
                        item.eventType == UsageEvents.Event.DEVICE_STARTUP -> "DEVICE_STARTUP"
                        else -> item.eventType.toString()
                    }
                    "${item.timestamp}:$typeName:${item.packageName}/${item.className ?: "<null>"}"
                }
                val replayOutOfOrderPairs = candidate.zipWithNext().count { (before, after) ->
                    after.timestamp < before.timestamp
                }
                continuationState = candidateState
                continuationRecentSnapshots = recovered.second
                continuationLastForegroundEventTimestamp = recovered.third

                if (candidateState.visibleActivityKeys.isNotEmpty()) {
                    resolvedRecentSnapshots = recovered.second
                    resolvedState = candidateState
                    resolvedLastForegroundEventTimestamp = recovered.third
                    val recoveredActivePages = candidateState.resumedCounts.entries
                        .filter { it.key.substringBefore('\u0000') in selected }
                        .joinToString(",") { entry ->
                            "${entry.key.substringBefore('\u0000')}/${entry.key.substringAfter('\u0000')}×${entry.value}"
                        }
                    SleepMateLog.add(
                        this,
                        "前台历史恢复已明确；回放窗口=${windowMs / 60_000L}分钟；事件数=${candidate.size}；最新页面=${candidateLatest?.substringBefore('\u0000') ?: "无"}；最新页面恢复计数=$latestResumeCount；全部恢复页面=[$activePageSummary]；所选应用恢复页面=[${recoveredActivePages.ifEmpty { "无" }}]；事件时间倒序相邻对=$replayOutOfOrderPairs；最近10条事件=[$replayEventTail]；无需继续向更早历史追溯"
                    )
                    break
                }
            }

            snapshots = resolvedRecentSnapshots ?: run {
                SleepMateLog.add(
                    this,
                    "前台历史恢复仍无法明确；已达到24小时最大回放范围；保持待确认并稍后重试，不将未知状态判定为离开目标应用"
                )
                markForegroundStateUnknown(
                    reason = "前台历史回放后仍没有可确认的活动页面",
                )
                // The history query itself succeeded, so its reducer state is a
                // valid continuation point even though it did not identify an
                // active page. Preserve only the overlap identities needed to
                // make the next incremental query idempotent.
                continuationState?.let { state ->
                    usageActivityState = state
                    lastForegroundEventTimestamp = continuationLastForegroundEventTimestamp
                    lastUsageEventQueryAt = now
                    processedUsageEvents.clear()
                    val overlapKeys = continuationRecentSnapshots
                        .filter { it.timestamp >= (now - USAGE_EVENT_OVERLAP_MS).coerceAtLeast(0L) }
                        .map { item ->
                            "${item.timestamp}:${item.eventType}:${item.packageName}:${item.className.orEmpty()}"
                        }
                    processedUsageEvents.addAll(buildUsageEventDeduplicationKeys(overlapKeys))
                    awaitingForegroundLifecycleEventAfterRecovery = true
                    awaitingForegroundLifecycleEventAfterTimestamp = now
                    SleepMateLog.add(
                        this,
                        "前台历史回放已建立增量续接点；后续仅查询新事件及5秒重叠区，不重复回放完整历史"
                    )
                }
                return false
            }

            // Keep the reconstructed state; replaying the same history again below
            // would repeat the expensive reducer pass without changing its result.
            usageActivityState = checkNotNull(resolvedState)
            lastForegroundEventTimestamp = resolvedLastForegroundEventTimestamp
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
        var observedFreshLifecycleEvent = isInitialRecovery &&
            isForegroundLifecycleEventFresh(lastForegroundEventTimestamp, awaitingForegroundLifecycleEventAfterTimestamp)
        for (item in snapshots) {
            val className = item.className
            if (item.timestamp >= deduplicationWindowStart) {
                val baseKey = usageEventDeduplicationBaseKey(
                    item.timestamp, item.eventType, item.packageName, item.className
                )
                val occurrence = recentEventOccurrences[baseKey] ?: 0
                recentEventOccurrences[baseKey] = occurrence + 1
                if (!processedUsageEvents.add("$baseKey:$occurrence")) continue
            }

            if (!isInitialRecovery && awaitingForegroundLifecycleEventAfterRecovery &&
                (isUsageActivityResumedEvent(item.eventType, Build.VERSION.SDK_INT) ||
                    isUsageActivityPausedEvent(item.eventType, Build.VERSION.SDK_INT) ||
                    isUsageActivityStoppedEvent(item.eventType, Build.VERSION.SDK_INT)) &&
                isForegroundLifecycleEventFresh(item.timestamp, awaitingForegroundLifecycleEventAfterTimestamp)
            ) {
                observedFreshLifecycleEvent = true
            }
            val eventTypeName = if (isInitialRecovery) null else when {
                isUsageActivityResumedEvent(item.eventType, Build.VERSION.SDK_INT) -> "RESUMED"
                isUsageActivityPausedEvent(item.eventType, Build.VERSION.SDK_INT) -> "PAUSED"
                        isUsageActivityStoppedEvent(item.eventType, Build.VERSION.SDK_INT) -> "STOPPED"
                else -> null
            }
            if (!isInitialRecovery) {
                reduceUsageActivityState(
                    usageActivityState, item.eventType, item.packageName,
                    className, Build.VERSION.SDK_INT, item.timestamp
                )
            }
            if (!isInitialRecovery &&
                isUsageActivityResumedEvent(item.eventType, Build.VERSION.SDK_INT) &&
                item.timestamp > lastForegroundEventTimestamp
            ) {
                lastForegroundEventTimestamp = item.timestamp
            }
            if (!isInitialRecovery && eventTypeName != null) {
                val eventPackage = item.packageName
                val relevant = eventPackage in selected ||
                    eventPackage == lastForegroundPackage ||
                    eventPackage == packageName ||
                    eventPackage == defaultLauncherPackage
                if (relevant) {
                    val activePages = usageActivityState.visibleActivityKeys
                        .filter { it.substringBefore('\u0000') in selected }
                        .joinToString(",") { key ->
                            "${key.substringBefore('\u0000')}/${key.substringAfter('\u0000')}"
                        }
                    val latestResumed = latestResumedActivityKey?.let { key ->
                        "${key.substringBefore('\u0000')}/${key.substringAfter('\u0000')}"
                    } ?: "无"
                    SleepMateLog.add(
                        this,
                        "前台Activity事件诊断：type=$eventTypeName；package=$eventPackage；activityClass=${className ?: "<null>"}；timestamp=${item.timestamp}；className为空=${className == null}；最新恢复页面=$latestResumed；处理后所选应用可见页面=[${activePages.ifEmpty { "无" }}]"
                    )
                }
            }
        }

        lastUsageEventQueryAt = advanceUsageEventQueryAnchor(lastUsageEventQueryAt, now)
        val visibleActivityKeys = usageActivityState.visibleActivityKeys
        val selectedAppVisible = visibleActivityKeys.any { it.substringBefore('\u0000') in selected }
        if (awaitingForegroundLifecycleEventAfterRecovery &&
            !shouldResolveForegroundRecoveryWait(
                selectedAppVisible = if (visibleActivityKeys.isEmpty()) null else selectedAppVisible,
                observedFreshLifecycleEvent = observedFreshLifecycleEvent,
                hasVisibleActivity = visibleActivityKeys.isNotEmpty()
            )
        ) {
            // Incremental reads are succeeding, but an empty reconstructed state
            // is not proof that the selected app is in the background. Stay unknown
            // until the event stream supplies a new foreground Activity.
            updateNotificationIfChanged("睡眠保护已启动，正在等待监测条件")
            return false
        }
        if (awaitingForegroundLifecycleEventAfterRecovery) {
            awaitingForegroundLifecycleEventAfterRecovery = false
            awaitingForegroundLifecycleEventAfterTimestamp = 0L
        }
        if (usageActivityState.visibleActivityKeys.isEmpty()) {
            markForegroundStateUnknown("当前没有可确认的可见Activity", preserveUsageEventState = true)
            return false
        }
        val foreground = latestResumedActivityKey?.substringBefore('\u0000')
        lastForegroundPackage = foreground
        val selectedVisibleActivities = usageActivityState.visibleActivityKeys
            .filter { it.substringBefore('\u0000') in selected }
        val selectedAppActive = isSelectedAppActiveForSdk(
            sdkInt = Build.VERSION.SDK_INT,
            latestResumedPackage = foreground,
            selectedPackages = selected,
            visibleActivityKeys = usageActivityState.visibleActivityKeys
        )
        if (lastLoggedForegroundPackage != foreground) {
            SleepMateLog.add(
                this,
                "最新恢复Activity所属应用变化：${lastLoggedForegroundPackage ?: "无/未知"} → ${foreground ?: "无/未知"}；所选应用仍有可见页面=${selectedVisibleActivities.joinToString(",").ifEmpty { "无" }}"
            )
            lastLoggedForegroundPackage = foreground
        }
        logSelectedForegroundSnapshot(selected, "incremental")
        setTargetAppForeground(selectedAppActive)
        return true
    }

    private fun logSelectedForegroundSnapshot(selected: Set<String>, phase: String) {
        val selectedVisibleKeys = usageActivityState.visibleActivityKeys
            .filter { it.substringBefore('\u0000') in selected }
        val selectedResumedCounts = usageActivityState.resumedCounts
            .filterKeys { it.substringBefore('\u0000') in selected }
        val selectedPausedVisibleCounts = usageActivityState.pausedVisibleCounts
            .filterKeys { it.substringBefore('\u0000') in selected }
        val latestResumed = latestResumedActivityKey
            ?.replace('\u0000', '/')
            ?: "none"
        val selectedAppVisible = selectedVisibleKeys.isNotEmpty()
        SleepMateLog.add(
            this,
            "fgSnapshot phase=$phase; selectedVisibleKeys=$selectedVisibleKeys; " +
                "selectedResumedCounts=$selectedResumedCounts; " +
                "selectedPausedVisibleCounts=$selectedPausedVisibleCounts; " +
                "latestResumed=$latestResumed; selectedAppVisible=$selectedAppVisible; " +
                "targetAppForeground=$targetAppForeground"
        )
    }

    private fun getDefaultLauncherPackage(): String? {
        return try {
            val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
                ?.activityInfo?.packageName
        } catch (_: Exception) {
            null
        }
    }

    private fun markForegroundStateUnknown(
        reason: String,
        resetRecoveryThrottle: Boolean = false,
        preserveUsageEventState: Boolean = false
    ) {
        val wasKnown = foregroundStateKnown
        val wasAwaitingFreshForegroundLifecycleEvent = awaitingForegroundLifecycleEventAfterRecovery
        foregroundStateKnown = false
        targetAppForeground = false
        // If recovery was already waiting for a post-recovery lifecycle event,
        // a broken UsageEvents timeline must not silently drop that requirement.
        // Restart the freshness boundary because the next reconstruction follows
        // this unknown interval and must be followed by a genuinely new event.
        awaitingForegroundLifecycleEventAfterRecovery = wasAwaitingFreshForegroundLifecycleEvent
        awaitingForegroundLifecycleEventAfterTimestamp =
            if (wasAwaitingFreshForegroundLifecycleEvent) System.currentTimeMillis() else 0L
        // The event stream can no longer be trusted as a continuous timeline.
        // Force a fresh bounded reconstruction on the next successful query.
        if (!preserveUsageEventState) {
            lastUsageEventQueryAt = 0L
            lastForegroundEventTimestamp = 0L
            usageActivityState = UsageActivityState()
            processedUsageEvents.clear()
        }
        // Permission restoration should recover immediately. Query failures,
        // however, must retain the 15-second retry throttle instead of polling
        // the same failing UsageEvents range on every foreground-monitor tick.
        if (resetRecoveryThrottle) lastInitialUsageRecoveryAttemptElapsedMs = 0L
        val hasActiveDetectionResources =
            wasKnown ||
                detectionJob?.isActive == true ||
                cameraJob?.isActive == true ||
                sensorRegistered ||
                synchronized(cameraWindowStateLock) { cameraWindowAcceptingFrames }
        updateNotificationIfChanged("睡眠保护已启动，正在等待监测条件")
        if (!hasActiveDetectionResources) {
            // No active window can publish another frame, but discard any stale experiment preview.
            if (experimentLifecycleOwner != null) {
                synchronized(cameraWindowStateLock) { experimentRecognition.value = null }
            }
            // The first foreground query can fail before any known state exists.
            // Avoid repeating teardown/logging when there is nothing to stop, but
            // do not skip cleanup if an earlier platform unregister failed.
            return
        }
        SleepMateLog.add(this, "所选应用前台状态变为未知：$reason；暂停检测但不判定为用户离开应用")
        detectionJob?.cancel()
        detectionJob = null
        // Unknown is not proof that the user left the selected app, but it is
        // insufficient authority to finish a camera decision. Cancel the window
        // coroutine and invalidate its token; submitted ML Kit Tasks still settle
        // through their own leases, while late callbacks cannot contribute evidence.
        cameraJob?.cancel()
        cameraJob = null
        synchronized(cameraWindowStateLock) {
            cameraWindowAcceptingFrames = false
            cameraWindowId++
            resetOpenEyeConfirmationLocked()
            // Share the publication lock: an in-flight old callback either
            // publishes before this clear or is rejected by the new window ID.
            if (experimentLifecycleOwner != null) experimentRecognition.value = null
        }
        if (sensorRegistered) {
            unregisterMotionSensor("前台状态未知", "暂停新检测")
        }
    }

    private fun setTargetAppForeground(active: Boolean) {
        if (foregroundStateKnown && targetAppForeground == active) return
        foregroundStateKnown = true
        targetAppForeground = active
        SleepMateLog.add(this, if (active) "所选监测应用已进入当前前台；恢复睡眠检测" else "所选监测应用已离开当前前台；暂停睡眠检测")
        if (active) {
            // A foreground transition after formal sleep-candidate commitment must
            // not erase that commitment or restart detection during HOME/lock.
            if (protectionJob?.isActive == true) {
                SleepMateLog.add(this, "所选应用重新进入前台；正式保护流程仍在执行，不清除睡眠候选状态")
                return
            }
            lastActivityAt = SystemClock.elapsedRealtime()
            stillSince = 0L
            triggered.set(false)
            if (screenInteractive) {
                val minutes = DetectionIntervalPreferences.getMinutes(this)
                updateNotification("已进入所选应用；${minutes}分钟后启动静止检测")
                scheduleDetection(DetectionIntervalPreferences.getIntervalMs(this))
            }
        } else {
            detectionJob?.cancel()
            dismissSleepPrompt()
            cameraJob?.cancel()
            unregisterMotionSensor("离开所选应用", "暂停检测")
            // Once formal protection has been queued, leaving the selected app must not
            // clear its triggered state or cancel the HOME/lock sequence.
            if (protectionJob?.isActive != true) {
                triggered.set(false)
            }
            synchronized(cameraWindowStateLock) {
                cameraWindowAcceptingFrames = false
                cameraWindowId++
                resetOpenEyeConfirmationLocked()
                // Atomically invalidate the formal window and any stale experiment preview.
                if (experimentLifecycleOwner != null) experimentRecognition.value = null
            }
            updateNotification("已离开所选应用，睡眠检测已暂停")
        }
    }

    private fun registerMotionSensor() {
        // A failed unregister leaves the platform listener's ownership uncertain.
        // Its callback admission has already been closed by clearing the registration
        // timestamp, so retry detachment before attempting to register a fresh listener.
        if (sensorRegistered) {
            unregisterMotionSensor("重新注册前清理旧监听", "注册新监听")
            if (sensorRegistered) {
                SleepMateLog.record(
                    this,
                    "运动传感器重新注册跳过：旧监听注销仍失败；避免重复注册或保留失效监听"
                )
                return
            }
        }
        motionSensorAccuracyReliable = true
        motionReference = null
        val sensor = try {
            sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        } catch (e: Exception) {
            SleepMateLog.record(this, "motion sensor lookup FAILED error=${e.javaClass.simpleName}:${e.message ?: "no message"}")
            return
        } ?: run {
            SleepMateLog.record(this, "motion sensor unavailable: accelerometer not found")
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
            SleepMateLog.record(this, "motion sensor registration FAILED error=${e.javaClass.simpleName}:${e.message ?: "no message"}")
            false
        }
        sensorRegisteredAtElapsedMs = if (sensorRegistered) SystemClock.elapsedRealtime() else 0L
        lastSensorEventAtElapsedMs = 0L
        lastInvalidMotionSampleLogAtElapsedMs = 0L
        stillSince = 0L
        motionDiagnosticSampleCountInRound = 0
        SleepMateLog.record(this, "motion sensor register result=$sensorRegistered")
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
                SleepMateLog.add(this, "运动传感器注销跳过；原因=$reason；注销前已注册=false；下一阶段=$nextStage")
            } catch (_: Exception) {
                // A missing listener requires no teardown; logging is best-effort.
            }
            return
        }

        var unregisterSucceeded = false
        try {
            try {
                flushMotionDiagnosticSummary("传感器监听结束：$reason")
            } catch (error: Exception) {
                try {
                    Log.w(TAG, "Motion diagnostic flush failed during unregister: ${error.javaClass.simpleName}: ${error.message}", error)
                } catch (_: Exception) {
                    // Diagnostics must not prevent listener teardown.
                }
            }
        } finally {
            // Even a fatal diagnostic failure must not skip platform listener
            // detachment. Fatal Errors are not converted into ordinary failures.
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
        }
        try {
            SleepMateLog.add(
                this,
                "运动传感器已请求注销；原因=$reason；注销前已注册=true；注销调用成功=$unregisterSucceeded；本轮注册时长=${registeredDurationMs}ms；下一阶段=$nextStage"
            )
        } catch (_: Exception) {
            // Teardown state must not depend on diagnostic persistence.
        }
    }

    private fun recordMotionDiagnosticSample(now: Long, isMotion: Boolean) {
        if (motionDiagnosticWindowStartedAtElapsedMs == 0L) {
            motionDiagnosticWindowStartedAtElapsedMs = now
        }
        motionDiagnosticSampleCount++
        if (isMotion) motionDiagnosticMotionSampleCount++ else motionDiagnosticStillSampleCount++
        val previous = lastMotionDiagnosticClassification
        if (previous != null && previous != isMotion) {
            motionDiagnosticStateTransitionCount++
        }
        lastMotionDiagnosticClassification = isMotion
        if (now - motionDiagnosticWindowStartedAtElapsedMs >= 60_000L) {
            flushMotionDiagnosticSummary("60秒统计窗口")
        }
    }

    private fun flushMotionDiagnosticSummary(reason: String) {
        val sampleCount = motionDiagnosticSampleCount
        val transitionCount = motionDiagnosticStateTransitionCount
        if (sampleCount > 0 && transitionCount >= 4) {
            val elapsedMs = (SystemClock.elapsedRealtime() - motionDiagnosticWindowStartedAtElapsedMs).coerceAtLeast(0L)
            SleepMateLog.add(
                this,
                "运动/静止状态频繁切换汇总：时长=${elapsedMs}ms；采样=${sampleCount}；运动样本=${motionDiagnosticMotionSampleCount}；静止样本=${motionDiagnosticStillSampleCount}；状态切换=${transitionCount}；原因=${reason}"
            )
        }
        motionDiagnosticWindowStartedAtElapsedMs = 0L
        motionDiagnosticSampleCount = 0
        motionDiagnosticMotionSampleCount = 0
        motionDiagnosticStillSampleCount = 0
        motionDiagnosticStateTransitionCount = 0
        lastMotionDiagnosticClassification = null
    }

    override fun onSensorChanged(event: SensorEvent?) {
        // Ignore late callbacks after the accelerometer has been unregistered.
        if (!sensorRegistered || !screenInteractive || !targetAppForeground || triggered.get() ||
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
                SleepMateLog.record(
                    this,
                    "motion sensor sample invalid: expected 3 finite accelerometer axes; stillness continuity reset"
                )
            }
            return
        }
        lastInvalidMotionSampleLogAtElapsedMs = 0L
        if (previousSensorEventAt == 0L) {
            SleepMateLog.record(
                this,
                "motion sensor first valid sample received; registrationToSampleMs=" +
                    (sampleAtElapsedMs - sensorRegisteredAtElapsedMs).coerceAtLeast(0L)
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
            SleepMateLog.record(
                this,
                "运动样本诊断：本轮序号=$sampleIndex；XYZ=(${values[0]},${values[1]},${values[2]})；合量=$magnitude；重力偏差=$gravityDelta；参考方向=${reference?.let { "(${it.x},${it.y},${it.z})" } ?: "尚未建立"}；方向变化量=${vectorDelta ?: "未比较"}；合量阈值=$MOVEMENT_THRESHOLD；方向阈值=$ORIENTATION_MOVEMENT_THRESHOLD；判定=$isMotion；原因=$motionReason"
            )
        }
        if (reference == null) {
            // Keep the first valid gravity vector for this sensor round.
            // Updating it every sample would hide slow device rotation.
            motionReference = AccelerometerReference(values[0], values[1], values[2])
        }
        val wasStill = stillSince > 0L
        lastSensorEventAtElapsedMs = sampleAtElapsedMs
        recordMotionDiagnosticSample(now, isMotion)
        if (isMotion) {
            if (wasStill || cameraJob?.isActive == true) {
                SleepMateLog.addVerbose(this, "motion detected; camera cancelled and selected detection interval restarted")
            }
            lastActivityAt = now
            stillSince = 0L
            cameraJob?.cancel()
            // End this sensor round immediately. The next round starts only after
            // the full user-configured waiting interval has elapsed.
            val minutes = DetectionIntervalPreferences.getMinutes(this)
            unregisterMotionSensor("检测到手机活动", "重新等待${minutes}分钟")
            updateNotification("检测到手机活动；传感器已停止，${minutes}分钟后重新检测")
            scheduleDetection(DetectionIntervalPreferences.getIntervalMs(this))
        } else if (stillSince == 0L) {
            stillSince = sampleAtElapsedMs
            SleepMateLog.addVerbose(this, "phone became still; 8-second stillness timer started")
            // A newly valid still sample is the event that starts the 8-second
            // window. Wake the pending first-sample timeout so camera admission
            // is checked at the stillness deadline instead of waiting for the
            // original 10-second sensor-startup timeout to expire.
            scheduleDetection(PHONE_STILL_REQUIRED_MS)
        }
    }

    private fun scheduleDetection(delayMs: Long) {
        SleepMateLog.addVerbose(
            this,
            "detection scheduled delayMs=$delayMs foreground=$targetAppForeground screenOn=$screenInteractive"
        )
        detectionJob?.cancel()
        if (!screenInteractive || !targetAppForeground || triggered.get()) return
        detectionJob = scope.launch {
            delay(delayMs)
            if (!screenInteractive || !targetAppForeground || triggered.get()) return@launch
            val now = SystemClock.elapsedRealtime()
            val idleFor = now - lastActivityAt
            val requiredIntervalMs = DetectionIntervalPreferences.getIntervalMs(this@ProtectionService)
            if (idleFor < requiredIntervalMs) {
                val remainingMs = requiredIntervalMs - idleFor
                // A stale/overlapping schedule must never leave the accelerometer
                // active while the configured full waiting interval is incomplete.
                unregisterMotionSensor("完整检测间隔尚未满足", "继续等待剩余时间")
                val remainingMinutes = ((remainingMs + 59_999L) / 60_000L).coerceAtLeast(1L)
                updateNotification("已进入所选应用；${remainingMinutes}分钟后启动静止检测")
                SleepMateLog.addVerbose(
                    this@ProtectionService,
                    "full idle interval not reached; idleForMs=$idleFor remainingMs=$remainingMs; sensor registration deferred"
                )
                scheduleDetection(remainingMs)
                return@launch
            }

            // The complete configured wait must elapse before the accelerometer
            // is registered. It remains unregistered throughout any remaining wait.
            val sensorRegistrationUsable =
                isMotionSensorRegistrationUsable(sensorRegistered, sensorRegisteredAtElapsedMs)
            if (!(sensorRegistrationUsable && lastSensorEventAtElapsedMs == 0L)) {
                updateNotificationIfChanged("睡眠保护已启动，正在等待监测条件")
            }
            if (!sensorRegistrationUsable) {
                SleepMateLog.record(this@ProtectionService, "完整检测间隔已满足；开始注册运动传感器")
                registerMotionSensor()
                if (!isMotionSensorRegistrationUsable(sensorRegistered, sensorRegisteredAtElapsedMs)) {
                    val retryIntervalMs = DetectionIntervalPreferences.getIntervalMs(this@ProtectionService)
                    SleepMateLog.record(
                        this@ProtectionService,
                        "motion sensor registration unavailable; retrying after configured interval=${retryIntervalMs}ms"
                    )
                    updateNotificationIfChanged("睡眠保护已启动，正在等待监测条件")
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
            val sensorRegistrationAgeMs = sensorCheckNow - sensorRegisteredAtElapsedMs
            if (!sensorSampleIsFresh) {
                if (lastSensorEventAtElapsedMs == 0L && sensorRegistrationAgeMs <= SENSOR_INITIAL_SAMPLE_TIMEOUT_MS) {
                    val remainingSampleWaitMs = SENSOR_INITIAL_SAMPLE_TIMEOUT_MS - sensorRegistrationAgeMs
                    SleepMateLog.record(
                        this@ProtectionService,
                        "waiting for first accelerometer sample; registrationAgeMs=$sensorRegistrationAgeMs remainingMs=$remainingSampleWaitMs"
                    )
                    updateNotificationIfChanged("睡眠保护已启动，正在等待监测条件")
                    scheduleDetection(remainingSampleWaitMs.coerceAtLeast(250L))
                    return@launch
                }
                SleepMateLog.record(
                    this@ProtectionService,
                    "motion sensor sampling invalid; fresh=$sensorSampleIsFresh registrationAgeMs=$sensorRegistrationAgeMs " +
                        "registeredAt=$sensorRegisteredAtElapsedMs lastEventAt=$lastSensorEventAtElapsedMs now=$sensorCheckNow"
                )
                val retryIntervalMs = DetectionIntervalPreferences.getIntervalMs(this@ProtectionService)
                unregisterMotionSensor("传感器数据无效", "按设定间隔重试")
                SleepMateLog.record(
                    this@ProtectionService,
                    "motion sensor sampling invalid; retrying after configured interval=${retryIntervalMs}ms"
                )
                updateNotificationIfChanged("睡眠保护已启动，正在等待监测条件")
                scheduleDetection(retryIntervalMs)
                return@launch
            }

            val stillFor = if (stillSince == 0L) 0L else sensorCheckNow - stillSince
            if (stillFor < PHONE_STILL_REQUIRED_MS) {
                updateNotification("手机已静止，等待连续静止约8秒")
                scheduleDetection((PHONE_STILL_REQUIRED_MS - stillFor).coerceAtLeast(250L))
                return@launch
            }

            val power = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (!power.isInteractive || !screenInteractive) {
                SleepMateLog.record(this@ProtectionService, "camera start skipped: screen is off")
                return@launch
            }
            SleepMateLog.record(this@ProtectionService, "phone still for ${stillFor}ms; starting camera window")
            startCameraCheck()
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
            SleepMateLog.add(this, "实验摄像头任务取消；reason=$reason")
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
                        SleepMateLog.add(this@ProtectionService,
                            "实验摄像头窗口失败，5秒后重试：${error.javaClass.simpleName}: ${error.message ?: "no message"}")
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
                SleepMateLog.add(this@ProtectionService,
                    "实验摄像头识别停止：${error.javaClass.simpleName}: ${error.message ?: "no message"}")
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
            markForegroundStateUnknown(
                reason = "设备在相机窗口启动前进入锁屏状态",
                resetRecoveryThrottle = true,
            )
            return
        }
        cameraJob = scope.launch {
            updateNotificationIfChanged("睡眠保护已启动，正在等待监测条件")
            SleepMateLog.record(this@ProtectionService, "camera round started; maximumAnalysisMs=$CAMERA_WINDOW_MS")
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
                    "camera round technical failure: $failureReason"
                )
            } finally {
                if (!triggered.get()) unregisterMotionSensor("摄像头检测结束", "根据检测结果安排下一轮")
            }

            if (!isActive || !screenInteractive || !foregroundStateKnown ||
                !targetAppForeground || isKeyguardLockedSafely() || triggered.get()
            ) {
                return@launch
            }
            val targetPackage = lastForegroundPackage ?: return@launch

            val retryIntervalMs = DetectionIntervalPreferences.getIntervalMs(this@ProtectionService)
            val result = roundResult
            when {
                result != null && result.analysisWindowValid && result.sleepCandidate -> {
                    SleepMateLog.record(this@ProtectionService, "camera decision: reliable bilateral closed-eye evidence")
                    enterSleepCandidate("reliable_bilateral_closed_eye_evidence", targetPackage)
                }

                result != null && result.analysisWindowValid && result.awakeConfirmed -> {
                    val minutes = DetectionIntervalPreferences.getMinutes(this@ProtectionService)
                    SleepMateLog.record(
                        this@ProtectionService,
                        "camera decision: both eyes simultaneously open; next recheck in " + minutes + " minutes"
                    )
                    updateNotification("已确认仍然清醒；" + minutes + "分钟后重新检测")
                    scheduleDetection(retryIntervalMs)
                }

                else -> {
                    val reason = when {
                        result == null -> "no_result:" + (failureReason ?: "unknown")
                        !result.analysisWindowValid -> "invalid_analysis_window"
                        else -> "eye_state_not_reliably_classified"
                    }
                    SleepMateLog.record(this@ProtectionService, "camera decision unresolved; showing no-camera confirmation; reason=$reason")
                    showSleepPrompt(targetPackage)
                }
            }
        }
    }

    @androidx.annotation.OptIn(markerClass = [ExperimentalCamera2Interop::class])
    private suspend fun runCameraWindow(
        experimentOnly: Boolean = false,
        cameraLifecycleOwner: LifecycleOwner = this
    ): CameraWindowResult = cameraMutex.withLock {
        val cameraRecord: (Context, String) -> Unit = { context, message ->
            if (experimentOnly) SleepMateLog.addExperiment(context, message)
            else SleepMateLog.record(context, message)
        }
        val cameraVerboseRecord: (Context, String) -> Unit = { context, message ->
            if (experimentOnly) SleepMateLog.addExperimentCameraVerbose(context, message)
            else SleepMateLog.addCameraVerbose(context, message)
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
                runCameraCleanupStep("retry previous analyzer clear before new window") {
                    leftoverAnalysis?.clearAnalyzer()
                }
                // A successful unbind detaches the use case from CameraX even if
                // clearAnalyzer itself failed; do not keep a stale active binding.
                runCameraCleanupStep("retry previous analysis unbind before new window") {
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
        val windowId = synchronized(cameraWindowStateLock) {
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
        cameraRecord(
            this,
            "camera window #$windowId opening; mode=${if (experimentOnly) "experiment_${CAMERA_WINDOW_MS}ms" else "formal_${CAMERA_WINDOW_MS}ms"}; selector=DEFAULT_FRONT_CAMERA; verboseCameraDiagnostics=${shouldCollectVerboseCameraDiagnostics()}"
        )
        try {
            cameraRecord(this, "camera permission granted")
            if (shouldCollectVerboseCameraDiagnostics()) {
                cameraVerboseRecord(
                    this,
                    "ML Kit face detector config: shared MlKitFaceDetector; performance=FAST landmark=ALL classification=ALL contour=NONE " +
                        "input=CameraX MediaImage or bounded low-light NV21; rotation metadata; evidence-gated quarter-turn recovery"
                )
            }
            val providerWaitRemainingMs = (
                CAMERA_PROVIDER_TIMEOUT_MS -
                    (SystemClock.elapsedRealtime() - providerRequestAtElapsedMs)
                ).coerceAtLeast(0L)
            cameraRecord(
                this,
                "waiting for ProcessCameraProvider; totalTimeout=${CAMERA_PROVIDER_TIMEOUT_MS}ms " +
                    "remainingMs=$providerWaitRemainingMs"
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
            cameraRecord(this, "camera provider ready; frontCameraAvailable=$frontCameraAvailable")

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
                                cameraVerboseRecord(
                                    this@ProtectionService,
                                    "exposure capture feedback failed; continuing camera detection: ${exposureError.javaClass.simpleName}: ${exposureError.message}"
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
                        cameraRecord(
                            this@ProtectionService,
                            "camera window #$windowId invalidated because orientation reset did not complete"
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
                            cameraRecord(
                                this@ProtectionService,
                                "ML Kit orientation reset after $source rotation could not be submitted: " +
                                    "${resetError.javaClass.simpleName}: ${resetError.message ?: "no message"}"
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
                            cameraRecord(
                                this@ProtectionService,
                                "ML Kit orientation reset after $source rotation was not submitted: detector unavailable"
                            )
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
                                    cameraRecord(
                                        this@ProtectionService,
                                        "ML Kit orientation reset timed out after $CAMERA_TASK_DRAIN_TIMEOUT_MS ms; detector session retired"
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
                                                cameraRecord(
                                                    this@ProtectionService,
                                                    "camera $source rotation reset reached REOPENED; frame admission resumed for window #$windowId; " +
                                                        "resetElapsedMs=${SystemClock.elapsedRealtime() - orientationResetRequestedAtElapsedMs}"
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
                                            cameraRecord(
                                                this@ProtectionService,
                                                "ML Kit orientation reset after $source rotation failed after " +
                                                    "${SystemClock.elapsedRealtime() - orientationResetRequestedAtElapsedMs}ms: " +
                                                    "${error.javaClass.simpleName}: ${error.message ?: "no message"}"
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
                    cameraRecord(
                        this@ProtectionService,
                        "camera $source rotation updated during window #$windowId: $updatedRotation; " +
                            "frame admission paused until ML Kit orientation/target-evidence reset completes"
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
                                cameraRecord(
                                    this@ProtectionService,
                                    "display rotation update skipped because camera executor is shutting down for window #$windowId"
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
                cameraRecord(
                    this,
                    "display rotation listener registration failed; keep bind-time targetRotation: ${rotationError.javaClass.simpleName}: ${rotationError.message}"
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
                                cameraRecord(
                                    this@ProtectionService,
                                    "physical orientation update skipped because camera executor is shutting down for window #$windowId"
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
                    cameraRecord(this, "physical device orientation listener enabled for camera window #$windowId")
                } else {
                    cameraRecord(this, "physical device orientation listener unavailable; display rotation listener remains active")
                }
            } catch (orientationError: Exception) {
                cameraRecord(
                    this,
                    "physical device orientation listener registration failed: ${orientationError.javaClass.simpleName}: ${orientationError.message}"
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
                    (experimentOnly || targetAppForeground) &&
                    (!experimentOnly || isExperimentCameraOwnerActive(cameraLifecycleOwner)) &&
                    !isKeyguardLockedSafely() &&
                    !triggered.get()
            }
            if (!windowStillEligible) {
                throw CancellationException("Camera window was invalidated before CameraX bind")
            }
            cameraRecord(this, "binding front camera to selected lifecycle owner")
            val bindStartedAtElapsedMs = SystemClock.elapsedRealtime()
            val boundCamera = withContext(Dispatchers.Main) {
                resolvedProvider.bindToLifecycle(
                    cameraLifecycleOwner,
                    CameraSelector.DEFAULT_FRONT_CAMERA,
                    imageAnalysis
                )
            }
            val bindCompletedAtElapsedMs = SystemClock.elapsedRealtime()
            cameraRecord(
                this,
                "camera startup timing: detectorResetMs=${detectorResetCompletedAtElapsedMs - detectorResetStartedAtElapsedMs} " +
                    "providerRequestToReadyMs=${providerReadyAtElapsedMs - providerRequestAtElapsedMs} " +
                    "providerReadyToBindStartMs=${bindStartedAtElapsedMs - providerReadyAtElapsedMs} " +
                    "bindMs=${bindCompletedAtElapsedMs - bindStartedAtElapsedMs} " +
                    "requestToBindMs=${bindCompletedAtElapsedMs - providerRequestAtElapsedMs} " +
                    "stillnessToProviderRequestMs=${if (stillSince > 0L) providerRequestAtElapsedMs - stillSince else -1L}"
            )
            val createdExposureController = try {
                CameraExposureController(boundCamera) { message ->
                    if (shouldCollectVerboseCameraDiagnostics()) {
                        cameraVerboseRecord(this@ProtectionService, message)
                    }
                }
            } catch (exposureError: Exception) {
                try {
                    cameraRecord(
                        this@ProtectionService,
                        "曝光辅助初始化失败；降级使用 CameraX 默认自动曝光；正式 ML Kit 检测继续：${exposureError.javaClass.simpleName}: ${exposureError.message}"
                    )
                } catch (_: Exception) {
                    // Exposure diagnostics must not block formal face detection.
                }
                null
            }
            exposureControllerRef.set(createdExposureController)
            activeExposureController = createdExposureController
            if (experimentOnly) experimentCameraStatus.value = "摄像头已启动，等待首帧识别"
            cameraRecord(this, if (experimentOnly) {
                "experiment camera bound; shared ML Kit recognition active; formal evidence and protection actions disabled"
            } else {
                "front camera bound; exposure capability detection started; analysis started; 5-second maximum timer begins"
            })

            val windowStartedAtElapsedMs = SystemClock.elapsedRealtime()
            while (
                SystemClock.elapsedRealtime() - windowStartedAtElapsedMs < CAMERA_WINDOW_MS &&
                !awakeConfirmedInWindow &&
                !sleepCandidateInWindow &&
                !triggered.get() &&
                !cameraWindowInvalidated.get() &&
                (!experimentOnly || isExperimentCameraOwnerActive(cameraLifecycleOwner))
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
            cameraRecord(
                this,
                "camera analysis ended; reason=${when {
                    experimentOnly -> "experiment_session_ended"
                    endedEarlyForAwake -> "awake_confirmed"
                    endedEarlyForSleepCandidate -> "reliable_bilateral_closed_eye_evidence"
                    else -> "window_timeout_or_protection"
                }} " +
                    "elapsedMs=${windowEndedAtElapsedMs - windowStartedAtElapsedMs}; detaching analysis"
            )
            // Stop new frames first, then wait boundedly for leases on the active
            // detector session. Retired sessions may still finish independently;
            // their Tasks cannot contribute results to this window.
            withContext(NonCancellable + Dispatchers.Main) {
                val closingExposureController = exposureControllerRef.get()
                runCameraCleanupStep("capture window exposure summary") {
                    exposureSummary = closingExposureController?.summary()
                }
                runCameraCleanupStep("close window exposure controller") {
                    closingExposureController?.close()
                }
                if (activeExposureController === closingExposureController) activeExposureController = null
                // Capture callbacks close over this local variable. Release the closed
                // controller even if CameraX later rejects use-case unbinding.
                exposureControllerRef.set(null)
                analysisDetached = analysis?.let { useCase ->
                    runCameraCleanupStep("clear window analyzer") {
                        useCase.clearAnalyzer()
                    }
                    val analysisUnbound = runCameraCleanupStep("unbind window use cases") {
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
                cameraRecord(
                    this,
                    "experiment camera session #$windowId ended; elapsedMs=${windowEndedAtElapsedMs - windowStartedAtElapsedMs}; " +
                        "shared target/eye evidence was evaluated; window decision discarded; no protection actions were executed"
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
                cameraVerboseRecord(this, "camera exposure window summary: ${exposureSummary ?: "unavailable"}")
            }
            CameraWindowResult(
                analysisWindowValid = windowValid,
                awakeConfirmed = awakeConfirmedInWindow,
                sleepCandidate = sleepCandidateInWindow
            )
        } catch (cancelled: CancellationException) {
            cameraRecord(this, "camera window #$windowId cancelled: ${cancelled.message ?: "no cancellation reason"}")
            throw cancelled
        } catch (e: Exception) {
            cameraRecord(this, "camera window #$windowId failed: ${e.javaClass.simpleName}: ${e.message ?: "no message"}")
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
                runCameraCleanupStep("disable physical device orientation listener") {
                    listener.disable()
                }
            }
            orientationEventListener = null

            // Unregister before camera teardown; no stale callback may retarget a later window.
            val rotationManager = displayManager
            val rotationListener = displayRotationListener
            if (rotationManager != null && rotationListener != null) {
                runCameraCleanupStep("unregister display rotation listener") {
                    rotationManager.unregisterDisplayListener(rotationListener)
                }
            }
            displayRotationListener = null
            displayManager = null

            withContext(NonCancellable + Dispatchers.Main) {
                val closingExposureController = exposureControllerRef.get()
                if (closingExposureController != null) {
                    if (exposureSummary == null) {
                        runCameraCleanupStep("capture window exposure summary in finally") {
                            exposureSummary = closingExposureController.summary()
                        }
                    }
                    runCameraCleanupStep("close window exposure controller in finally") {
                        closingExposureController.close()
                    }
                    if (activeExposureController === closingExposureController) activeExposureController = null
                    // A failed unbind may retain the use case and its capture callback.
                    // Do not let that callback retain the already-closed controller.
                    exposureControllerRef.set(null)
                }
                if (!analysisDetached) {
                    analysis?.let { useCase ->
                        runCameraCleanupStep("clear window analyzer in finally") { useCase.clearAnalyzer() }
                        val analysisUnbound = runCameraCleanupStep("unbind window analysis in finally") {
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
            if (experimentOnly) SleepMateLog.flushExperimentCameraBatch(this)
        }
    }

    // CameraX cleanup steps are independent: one failing operation must not
    // prevent unbinding, draining in-flight detector tasks, or closing the detector.
    private fun runCameraCleanupStep(label: String, action: () -> Unit): Boolean {
        return try {
            action()
            true
        } catch (error: Exception) {
            try {
                Log.w(TAG, "Camera cleanup step failed: $label: ${error.javaClass.simpleName}: ${error.message}", error)
            } catch (_: Exception) {
                // Diagnostics must never interrupt the remaining cleanup steps.
            }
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
                    runCameraCleanupStep("shutdown camera executor") {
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
        if (!experimentOnly || running.value || experimentLifecycleOwner == null) return null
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
        val cameraRecord: (Context, String) -> Unit = { context, message ->
            if (experimentOnly) SleepMateLog.addExperiment(context, message)
            else SleepMateLog.record(context, message)
        }
        val cameraVerboseRecord: (Context, String) -> Unit = { context, message ->
            if (experimentOnly) SleepMateLog.addExperimentCameraVerbose(context, message)
            else SleepMateLog.addCameraVerbose(context, message)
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
                        experimentOnly && (running.value || experimentLifecycleOwner == null) -> "experiment_owner_inactive"
                        (!experimentOnly && !shouldAdmitForegroundCameraFrame(
                            screenInteractive = screenInteractive,
                            deviceInteractive = deviceInteractive,
                            targetAppForeground = targetAppForeground,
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
                    runCameraCleanupStep("release detector lease after admission failure") {
                        finishDetectorTask(lease)
                    }
                }
            } finally {
                runCameraCleanupStep("close image proxy after admission failure") {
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
                cameraRecord(
                    this@ProtectionService,
                    "Camera frame admission failed: ${error.javaClass.simpleName}: ${error.message ?: "no message"}"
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
                            cameraVerboseRecord(
                                this@ProtectionService,
                                "exposure sampling on detector-busy frame failed: ${exposureError.javaClass.simpleName}: ${exposureError.message}"
                            )
                        } catch (_: Exception) {
                            // Exposure diagnostics must not interrupt proxy release.
                        }
                    }
                }
                if (dropReason == "stale_window") {
                    if (shouldCollectVerboseCameraDiagnostics()) {
                        cameraVerboseRecord(
                            this@ProtectionService,
                            "camera analyzer stale callback: callbackWindow=$windowId activeWindow=${admission.activeWindowId} total=${admission.staleCallbackCount}"
                        )
                    }
                } else if (shouldCollectVerboseCameraDiagnostics() && admission.frameEntryCount <= 3) {
                    cameraVerboseRecord(
                        this@ProtectionService,
                        "camera analyzer frame dropped: window=$windowId frame=${admission.frameEntryCount} reason=$dropReason"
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
                    cameraVerboseRecord(this@ProtectionService, "camera analyzer frame rejected: window=$windowId reason=detector_unavailable_or_closing")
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
                        Log.e(TAG, "Unable to start ML Kit terminal waiter after callback registration failure", waitError)
                    } catch (_: Exception) { }
                    false
                }
                if (!waitDispatched) {
                    try {
                        Log.e(TAG, "ML Kit terminal waiter unavailable; retaining frame lease", registrationError)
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
                    cameraVerboseRecord(this@ProtectionService, buildCameraInputDiagnostic(proxy))
                } catch (diagnosticError: Exception) {
                    cameraVerboseRecord(
                        this@ProtectionService,
                        "camera input diagnostic failed: ${diagnosticError.javaClass.simpleName}: ${diagnosticError.message}"
                    )
                }
            }
            // Hardware exposure feedback always samples the untouched camera Y plane.
            try {
                exposureControllerRef.get()?.onImageFrame(proxy)
            } catch (exposureError: Exception) {
                try {
                    cameraVerboseRecord(
                        this@ProtectionService,
                        "曝光帧采样/反馈失败；本帧继续正式 ML Kit 检测：${exposureError.javaClass.simpleName}: ${exposureError.message}"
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
                    cameraVerboseRecord(
                        this@ProtectionService,
                        "camera input diagnostic: ImageProxy.image=null size=${proxy.width}x${proxy.height} " +
                            "format=${proxy.format} rotation=${proxy.imageInfo.rotationDegrees} planes=${proxy.planes.size}"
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
                cameraVerboseRecord(
                    this@ProtectionService,
                    "FRAME_ENHANCEMENT window=$windowId frame=${mlKitSubmittedCountInWindow + 1} " +
                        "${preparedFrame.enhancementDiagnostic} mode=Y_PLANE_GAMMA_CLAHE " +
                        "prepareMs=${preparedFrame.preparationNanos / 1_000_000.0} " +
                        "sampleMs=${preparedFrame.samplingNanos / 1_000_000.0} " +
                        "gammaClaheMs=${preparedFrame.enhancementNanos / 1_000_000.0} " +
                        "nv21Ms=${preparedFrame.packingNanos / 1_000_000.0}"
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
                        val deferredCameraLogMessages = mutableListOf<String>()
                        var deferredAwakeConfirmationLog: String? = null
                        synchronized(cameraWindowStateLock) {
                            if (windowId != cameraWindowId ||
                                admission.orientationAdmissionGeneration?.let {
                                    orientationAdmission.isGenerationCurrent(it)
                                } != true
                            ) return@synchronized
                            // Publish the experiment view from this frame, then continue through
                            // the same target-evidence evaluation used by formal monitoring.
                            // The experiment caller discards the decision and performs no protection action.
                            if (experimentOnly && !running.value && experimentLifecycleOwner != null) {
                                experimentCameraStatus.value = "摄像头已启动，正在识别"
                            }
                            fun validEyePoint(point: MlKitFacePoint?): Pair<Float, Float>? =
                                point?.takeIf {
                                    it.x.isFinite() && it.y.isFinite() &&
                                        it.x in 0f..orientedWidth.toFloat() &&
                                        it.y in 0f..orientedHeight.toFloat()
                                }?.let { it.x to it.y }
                            if (experimentOnly && !running.value && experimentLifecycleOwner != null && experimentBitmap != null) {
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
                                        add("输入帧" to "${proxy.width}×${proxy.height}")
                                        add("识别坐标帧" to "${orientedWidth}×${orientedHeight}")
                                        add("人脸 / 合格" to "${quality.faceCount} / ${quality.acceptedFaceCount}")
                                        add("目标" to (quality.targetIndex?.let { "F${it + 1}" } ?: "无"))
                                        add("左眼概率" to left)
                                        add("右眼概率" to right)
                                        add("ML Kit 耗时" to String.format(java.util.Locale.US, "%.1f ms", detection.elapsedNanos / 1_000_000.0))
                                        add("识别状态" to quality.frameState.toString())
                                        add("未知原因" to (quality.unknownCause ?: "无"))
                                        add("CameraX 方向" to "${normalizeCameraRotationDegrees(proxy.imageInfo.rotationDegrees)}°")
                                        add("证据方向" to "${detection.evidenceOrientationDegrees}°")
                                        add("恢复尝试" to "${detection.recoveryAttempts} 次")
                                        validation.rejectionReasons.forEachIndexed { index, reason ->
                                            add("候选 F${index + 1}" to (reason ?: "通过"))
                                        }
                                        if (validation.rejectionReasons.isEmpty()) {
                                            add("候选校验" to "无检测人脸")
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
                                    (!screenInteractive || !foregroundStateKnown || !targetAppForeground)) ||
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
                                    "ML Kit face result: window=$windowId frame=$analyzedFrameCount faces=${faces.size} " +
                                        "input=${proxy.width}x${proxy.height} oriented=${orientedWidth}x${orientedHeight} " +
                                        "resolutionAtLeast480x360=${maxOf(proxy.width, proxy.height) >= 480 && minOf(proxy.width, proxy.height) >= 360} " +
                                        "format=${proxy.format} rotation=${proxy.imageInfo.rotationDegrees} " +
                                        "captureTimestampNs=${proxy.imageInfo.timestamp} " +
                                        "completionLatencyMs=${(SystemClock.elapsedRealtime() - frameArrivalElapsedMs).coerceAtLeast(0L)} " +
                                        "mlKitElapsedMs=${detection.elapsedNanos / 1_000_000.0} " +
                                        "configOrientation=${resources.configuration.orientation} displayRotation=${(getSystemService(Context.WINDOW_SERVICE) as? android.view.WindowManager)?.defaultDisplay?.rotation ?: -1}"
                                )
                            }

                            val rotation = proxy.imageInfo.rotationDegrees

                            if (collectVerboseDiagnostics && faces.isNotEmpty() &&
                                eyeDiagnosticSamplesInWindow < 3
                            ) {
                                eyeDiagnosticSamplesInWindow++
                                val snapshot = activeDetector.diagnosticSnapshot(faces, orientedWidth, orientedHeight)
                                deferredCameraLogMessages.add(
                                    "FACE_BOX window=$windowId sample=$eyeDiagnosticSamplesInWindow frame=$analyzedFrameCount image=${orientedWidth}x${orientedHeight} rotation=$rotation $snapshot"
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
                                            "UNKNOWN_CAUSE window=$windowId frame=$analyzedFrameCount cause=$unknownCause faces=${faces.size} accepted=${quality.acceptedFaceCount} targetIndex=${targetIndex ?: "none"} targetBox=$targetBox leftProb=$left rightProb=$right"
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
                                    "camera frame window=$windowId frame=$analyzedFrameCount image=${orientedWidth}x${orientedHeight} rotation=$rotation faces=${faces.size} accepted=${quality.acceptedFaceCount} class=$frameState windowOpen=$bothEyesOpenFramesInWindow windowValid=$reliableEyeFramesInWindow windowUnknown=$unknownEyeFramesInWindow windowAwakePct=${String.format(java.util.Locale.US, "%.1f", windowAwakeRatio * 100f)} windowUnknownPct=${String.format(java.util.Locale.US, "%.1f", windowUnknownRatio * 100f)} candidates=$faceDetails"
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
                                deferredAwakeConfirmationLog =
                                    "awake confirmed in window #$windowId: rule=$eyeDecisionReason windowOpen=$bothEyesOpenFramesInWindow windowValid=$reliableEyeFramesInWindow windowUnknown=$unknownEyeFramesInWindow windowAwakePct=${String.format(java.util.Locale.US, "%.1f", windowAwakeRatio * 100f)} windowUnknownPct=${String.format(java.util.Locale.US, "%.1f", windowUnknownRatio * 100f)} decisionEvidenceOpen=$awakeEvidenceOpenFramesInWindow decisionEvidenceValid=$awakeEvidenceReliableFramesInWindow decisionEvidenceUnknown=$awakeEvidenceUnknownFramesInWindow observationMs=$eyeStateDuration"
                            }
                            if (sleepCandidateReason != null && !sleepCandidateInWindow) {
                                sleepCandidateInWindow = true
                                // Repeated bilateral CLOSED observations are sufficient
                                // to end this window early. UNKNOWN and one-eye-closed
                                // NOT_BOTH_OPEN frames are never counted as sleep evidence.
                                cameraWindowAcceptingFrames = false
                                deferredAwakeConfirmationLog =
                                    "sleep candidate in window #$windowId: rule=$sleepCandidateReason windowClosed=$closedEyeFramesInWindow windowValid=$reliableEyeFramesInWindow windowUnknown=$unknownEyeFramesInWindow windowClosedPct=${String.format(java.util.Locale.US, "%.1f", closedEyeFramesInWindow.toFloat() / reliableEyeFramesInWindow.coerceAtLeast(1) * 100f)} windowUnknownPct=${String.format(java.util.Locale.US, "%.1f", windowUnknownRatio * 100f)} decisionEvidenceClosed=$awakeEvidenceClosedFramesInWindow decisionEvidenceValid=$awakeEvidenceReliableFramesInWindow decisionEvidenceUnknown=$awakeEvidenceUnknownFramesInWindow observationMs=$eyeStateDuration"
                            }
                        }
                        deferredCameraLogMessages.forEach { message ->
                            cameraVerboseRecord(this@ProtectionService, message)
                        }
                        deferredAwakeConfirmationLog?.let { message ->
                            cameraRecord(this@ProtectionService, message)
                        }
                    } catch (error: Throwable) {
                        try {
                            recordDetectorFailure()
                        } catch (_: Exception) {
                            // Failure accounting must not block task completion cleanup.
                        }
                        try {
                            cameraRecord(
                                this@ProtectionService,
                                "ML Kit success callback processing failed: ${error.javaClass.simpleName}: ${error.message ?: "no message"}"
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
                    cameraRecord(this@ProtectionService, "ML Kit frame failed: ${e.javaClass.simpleName}: ${e.message ?: "no message"}")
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
                    cameraRecord(
                        this@ProtectionService,
                        "ML Kit analyzer failed after task submission: ${error.javaClass.simpleName}: ${error.message ?: "no message"}"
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
                cameraRecord(
                    this@ProtectionService,
                    "ML Kit analyzer failed before task submission: ${error.javaClass.simpleName}: ${error.message ?: "no message"}"
                )
            } catch (_: Exception) { }
        }
    }

    private fun launchProtectionExecution(targetPackage: String) {
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                performProtection(targetPackage)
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
                    SleepMateLog.addCritical(
                        this@ProtectionService,
                        "保护执行发生未处理异常；已解除睡眠候选锁定；failure=$failure"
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
            scope.launch(Dispatchers.Main.immediate) {
                if (!triggered.get() && screenInteractive && targetAppForeground &&
                    isProtectionDesired(this@ProtectionService)
                ) {
                    val retryIntervalMs = DetectionIntervalPreferences.getIntervalMs(this@ProtectionService)
                    updateNotificationIfChanged("睡眠保护已启动，正在等待监测条件")
                    scheduleDetection(retryIntervalMs)
                }
            }
        }
        job.start()
    }


    /** Final user confirmation for a round without reliable eye-state evidence. */
    private fun showSleepPrompt(targetPackage: String) {
        if (!screenInteractive || !foregroundStateKnown || !targetAppForeground || triggered.get() ||
            isKeyguardLockedSafely() || sleepPromptJob?.isActive == true
        ) return
        if (!Settings.canDrawOverlays(this)) {
            SleepMateLog.record(this, "sleep confirmation overlay unavailable: draw-overlays permission not granted")
            updateNotification("需要允许显示在其他应用上层，才能显示睡眠确认提示")
            scheduleDetection(DetectionIntervalPreferences.getIntervalMs(this))
            return
        }

        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val root = android.widget.FrameLayout(this).apply {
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
            text = "你还醒着吗？"
            textSize = 25f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setTextColor(android.graphics.Color.WHITE)
            gravity = android.view.Gravity.CENTER
            setPadding(0, dp(18), 0, dp(8))
        }
        val detail = android.widget.TextView(this).apply {
            text = "轻触下方按钮，继续保持清醒"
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
                val baseline = height / 2f - (numberPaint.ascent() + numberPaint.descent()) / 2f - dp(5)
                canvas.drawText(seconds.toString(), centerX, baseline, numberPaint)
                canvas.drawText("秒", centerX, baseline + dp(25), unitPaint)
            }
        }
        val awake = android.widget.Button(this).apply {
            text = "我还醒着"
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
        content.addView(eyebrow, android.widget.LinearLayout.LayoutParams(-1, -2))
        content.addView(title, android.widget.LinearLayout.LayoutParams(-1, -2))
        content.addView(detail, android.widget.LinearLayout.LayoutParams(-1, -2))
        content.addView(countdown, android.widget.LinearLayout.LayoutParams(countdownSize, countdownSize).apply {
            gravity = android.view.Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(22)
        })
        content.addView(awake, android.widget.LinearLayout.LayoutParams(-1, dp(54)))
        root.addView(content, android.widget.FrameLayout.LayoutParams(dp(320), -2, android.view.Gravity.CENTER).apply {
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

        fun removePrompt(cancelTimer: Boolean) {
            if (cancelTimer) {
                sleepPromptJob?.cancel()
                sleepPromptJob = null
            }
            if (sleepPromptView === root) sleepPromptView = null
            try { wm.removeView(root) } catch (_: IllegalArgumentException) { }
        }

        awake.setOnClickListener {
            if (sleepPromptView !== root) return@setOnClickListener
            removePrompt(cancelTimer = true)
            if (!isProtectionDesired(this) || !screenInteractive || !foregroundStateKnown ||
                !targetAppForeground || isKeyguardLockedSafely()
            ) return@setOnClickListener
            lastActivityAt = SystemClock.elapsedRealtime()
            stillSince = 0L
            unregisterMotionSensor("用户点击我还醒着", "按设定间隔重新等待")
            val interval = DetectionIntervalPreferences.getIntervalMs(this)
            updateNotification("已确认仍然清醒；" + DetectionIntervalPreferences.getMinutes(this) + "分钟后重新检测")
            SleepMateLog.record(this, "sleep prompt answered awake; this sleep-protection decision cancelled")
            scheduleDetection(interval)
        }

        try {
            wm.addView(root, params)
            sleepPromptView = root
        } catch (error: Exception) {
            SleepMateLog.record(this, "sleep confirmation overlay display failed: " + error.javaClass.simpleName + ":" + error.message)
            updateNotification("需要允许显示在其他应用上层，才能显示睡眠确认提示")
            scheduleDetection(DetectionIntervalPreferences.getIntervalMs(this))
            return
        }
        updateNotificationIfChanged("睡眠保护已启动，正在等待监测条件")
        SleepMateLog.record(this, "no-camera sleep confirmation prompt shown; timeoutMs=10000")
        unregisterMotionSensor("睡眠确认叠层已显示", "等待用户响应")
        sleepPromptJob = scope.launch {
            val deadline = SystemClock.elapsedRealtime() + 10_000L
            while (isActive) {
                val remainingMs = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
                countdown.remainingFraction = remainingMs / 10_000f
                if (remainingMs == 0L) break
                delay(minOf(50L, remainingMs))
            }
            if (isActive && sleepPromptView === root) {
                countdown.remainingFraction = 0f
                removePrompt(cancelTimer = false)
                sleepPromptJob = null
                SleepMateLog.record(this@ProtectionService, "sleep prompt timed out without response; treating as closed eyes")
                enterSleepCandidate("sleep_prompt_timeout", targetPackage)
            }
        }
    }

    private fun dismissSleepPrompt() {
        sleepPromptJob?.cancel()
        sleepPromptJob = null
        val view = sleepPromptView
        sleepPromptView = null
        if (view != null) {
            try { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(view) } catch (_: IllegalArgumentException) { }
        }
    }

    private fun enterSleepCandidate(reason: String, targetPackage: String) {
        if (triggered.compareAndSet(false, true)) {
            SleepMateLog.record(this, "sleep candidate triggered reason=$reason")
            updateNotificationIfChanged("睡眠保护已启动，正在等待监测条件")
            launchProtectionExecution(targetPackage)
        } else {
            SleepMateLog.record(this, "sleep candidate already triggered; additional reason=$reason")
        }
    }

    private suspend fun performProtection(targetPackage: String) {
        val currentJob = currentCoroutineContext()[Job]
        cameraJob?.takeIf { it !== currentJob }?.cancel()
        synchronized(cameraWindowStateLock) {
            cameraWindowAcceptingFrames = false
            cameraWindowId++
            resetOpenEyeConfirmationLocked()
        }
        // The candidate already passed foreground eligibility. HOME and lock
        // remain serialized with explicit stop so a stale task cannot act later.
        detectionJob?.cancel()
        unregisterMotionSensor("进入睡眠候选保护", "执行媒体暂停、返回桌面与锁屏流程")

        try {
            pauseForegroundMediaBestEffort(targetPackage)
            delay(MEDIA_PAUSE_SETTLE_MS)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w(TAG, "尝试暂停媒体失败；继续执行保护流程", error)
            SleepMateLog.add(this, "主动暂停媒体尝试失败：${error.javaClass.simpleName}: ${error.message}；继续返回桌面和锁屏")
        }

        SleepMateLog.add(this, "确认睡眠；本轮检测目标=$targetPackage；执行时前台=$lastForegroundPackage")

        val homeIntent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_HOME)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)

        var returnedToLauncher = false
        try {
            val homeHandler = homeIntent.resolveActivity(packageManager)
            SleepMateLog.add(this, "解析到的默认桌面=$homeHandler")
            if (homeHandler == null) {
                throw android.content.ActivityNotFoundException("No HOME activity resolved")
            }
            // HOME is best-effort only. Failure to switch apps must never prevent
            // an authorized device-admin lock after sleep has been confirmed.
            homeIntent.component = homeHandler
            val homeRequestAt = System.currentTimeMillis()
            val homeRequestAllowed = lifecycleRequests.withLock {
                shouldExecuteProtectionAction(
                    protectionJobActive = currentJob?.isActive == true,
                    stopPending = lifecycleRequests.isStopPending()
                ).also { allowed ->
                    if (allowed) startActivity(homeIntent)
                }
            }
            if (!homeRequestAllowed) {
                triggered.set(false)
                SleepMateLog.add(this, "HOME请求前发现保护任务已取消或用户已停止；取消后续动作")
                return
            }
            SleepMateLog.add(this, "已向默认桌面发送明确组件跳转请求；等待确认前台切换")

            var previousCheckAt = 0L
            for (checkAtMs in listOf(500L, 1500L)) {
                delay(checkAtMs - previousCheckAt)
                previousCheckAt = checkAtMs
                val usageQuerySucceeded = refreshForegroundState()
                val freshLauncherEvent = lastForegroundEventTimestamp > homeRequestAt
                returnedToLauncher = usageQuerySucceeded && freshLauncherEvent &&
                    lastForegroundPackage == homeHandler.packageName
                val message = "发出HOME请求后${checkAtMs}毫秒：前台=$lastForegroundPackage；默认桌面=${homeHandler.packageName}；UsageStats查询成功=$usageQuerySucceeded；HOME请求后新前台事件=$freshLauncherEvent；已回桌面=$returnedToLauncher"
                SleepMateLog.add(this, message)
                if (returnedToLauncher) break
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SleepMateLog.add(this, "返回桌面尝试失败：${e.javaClass.simpleName}: ${e.message}；仍继续锁屏判断")
        }

        SleepMateLog.add(
            this,
            if (returnedToLauncher) "已确认返回桌面"
            else "未确认返回桌面；仍按设计继续执行自动锁屏"
        )
        // Request process cleanup only after HOME has moved the selected app out
        // of the foreground. This API does not report whether the process ended.
        requestKillBackgroundProcess(targetPackage)

        try {
            // Resolve device-admin only after HOME has been attempted. HOME does
            // not depend on the device-admin service or its permission.
            val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
            // Make the only device-admin check at the point of locking. HOME
            // confirmation is informational and never gates this decision.
            val lockRequested = lifecycleRequests.withLock {
                shouldExecuteDeviceAdminLock(
                    protectionJobActive = currentJob?.isActive == true,
                    adminActive = dpm.isAdminActive(
                        ComponentName(this, SleepGuardAdminReceiver::class.java)
                    ),
                    stopPending = lifecycleRequests.isStopPending()
                ).also { allowed ->
                    if (allowed) dpm.lockNow()
                }
            }
            if (!lockRequested) {
                if (currentJob?.isActive != true || lifecycleRequests.isStopPending()) return
                triggered.set(false)
                SleepMateLog.add(this, "设备管理员未启用或权限已撤销；本次仅返回桌面，解除候选锁定")
                return
            }
            SleepMateLog.add(this, "设备管理员锁屏请求已调用")
        } catch (e: Exception) {
            Log.e(TAG, "返回桌面诊断：设备管理员锁屏失败", e)
            SleepMateLog.add(this, "设备管理员锁屏调用失败：${e.javaClass.simpleName}: ${e.message}；解除睡眠候选锁定，等待前台状态恢复后重试")
            triggered.set(false)
        }
    }


    private fun requestKillBackgroundProcess(targetPackage: String) {
        try {
            val activityManager = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            activityManager.killBackgroundProcesses(targetPackage)
            SleepMateLog.add(
                this,
                "已调用killBackgroundProcesses请求结束目标后台进程；Android API=${Build.VERSION.SDK_INT}；该API不返回目标进程是否实际结束的结果"
            )
        } catch (error: Exception) {
            SleepMateLog.add(
                this,
                "killBackgroundProcesses调用失败：${error.javaClass.simpleName}: ${error.message ?: "no message"}；继续锁屏流程"
            )
        }
    }

    private fun pauseForegroundMediaBestEffort(targetPackage: String) {
        // Do not send media commands when foreground ownership is unknown
        // or the selected app is no longer the active target.
        if (!foregroundStateKnown || !targetAppForeground) {
            val reason = if (!foregroundStateKnown) "前台状态未知" else "当前没有所选应用处于前台"
            SleepMateLog.add(this, "$reason；跳过媒体暂停请求，继续保护流程")
            return
        }

        try {
            val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            audioManager.dispatchMediaKeyEvent(
                KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE)
            )
            audioManager.dispatchMediaKeyEvent(
                KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE)
            )
            SleepMateLog.add(
                this,
                "已通过AudioManager向Android系统分发MEDIA_PAUSE按键；是否暂停仍由当前媒体会话决定"
            )
        } catch (error: Exception) {
            SleepMateLog.add(
                this,
                "AudioManager媒体暂停请求失败：${error.javaClass.simpleName}: ${error.message ?: "no message"}"
            )
        }

        try {
            val downIntent = Intent(Intent.ACTION_MEDIA_BUTTON)
                .setPackage(targetPackage)
                .putExtra(
                    Intent.EXTRA_KEY_EVENT,
                    KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE)
                )
            sendBroadcast(downIntent)

            val upIntent = Intent(Intent.ACTION_MEDIA_BUTTON)
                .setPackage(targetPackage)
                .putExtra(
                    Intent.EXTRA_KEY_EVENT,
                    KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE)
                )
            sendBroadcast(upIntent)

            SleepMateLog.add(
                this,
                "已向目标应用发送定向ACTION_MEDIA_BUTTON的MEDIA_PAUSE DOWN/UP广播；系统不提供接收或暂停确认"
            )
        } catch (error: Exception) {
            SleepMateLog.add(
                this,
                "目标应用ACTION_MEDIA_BUTTON广播发送失败：${error.javaClass.simpleName}: ${error.message ?: "no message"}"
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
        SleepMateLog.record(
            this,
            "motion sensor accuracy changed reliable=$reliable status=$accuracy; stillness continuity reset"
        )
        updateNotificationIfChanged("睡眠保护已启动，正在等待监测条件")
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val protectionDesired = isProtectionDesired(this)
        val serviceRunning = running.value
        SleepMateLog.addCritical(
            this,
            "SleepMate最近任务被划掉；instance=${System.identityHashCode(this)}；pid=${Process.myPid()}；startAction=$lastStartAction；startId=$lastStartId；期望保持开启=$protectionDesired；服务运行中=$serviceRunning；监测循环活动=${foregroundMonitorJob?.isActive == true}；屏幕亮起=$screenInteractive；目标应用前台=$targetAppForeground；最近识别=$lastForegroundPackage；rootAction=${rootIntent?.action}"
        )
        if (protectionDesired && !serviceRunning) {
            try {
                // Task removal can be followed by immediate teardown of a bind-created
                // instance. Submit a real start request here instead of relying only
                // on that instance's delayed onCreate fallback.
                lifecycleRequests.withLock {
                    requestServiceStartLocked(this, ACTION_RECOVER)
                }
                SleepMateLog.addCritical(
                    this,
                    "最近任务移除后已提交保护服务恢复启动；instance=${System.identityHashCode(this)}；pid=${Process.myPid()}；action=$ACTION_RECOVER"
                )
            } catch (error: Exception) {
                SleepMateLog.addCritical(
                    this,
                    "最近任务移除后保护服务恢复启动失败；instance=${System.identityHashCode(this)}；异常=${error.javaClass.simpleName}:${error.message}"
                )
                // If Android rejects the background FGS start, keep a normal
                // recovery notice visible instead of silently losing all status.
                notifyRecoveryRequired(this, "等待系统允许恢复")
                Log.e(TAG, "Unable to restart protection after task removal", error)
            }
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        if (activeInstance === this) activeInstance = null
        try {
            SleepMateLog.addCritical(this, "保护服务 onDestroy；instance=${System.identityHashCode(this)}；pid=${Process.myPid()}；服务实例存活=${SystemClock.elapsedRealtime() - serviceCreatedAtElapsed}毫秒；lastStartAction=$lastStartAction；lastStartId=$lastStartId；期望保持开启=${isProtectionDesired(this)}；监测循环活动=${foregroundMonitorJob?.isActive == true}；说明=onDestroy本身无法区分系统回收、用户停止或其他销毁原因")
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
        synchronized(cameraWindowStateLock) {
            cameraWindowAcceptingFrames = false
            cameraWindowId++
            resetOpenEyeConfirmationLocked()
        }
        // Close exposure feedback synchronously before service teardown. An analyzer
        // callback may already have passed frame admission and still be sampling luma;
        // close() prevents it from submitting a control request to the dying camera.
        runCameraCleanupStep("close exposure controller during service destroy") {
            activeExposureController?.close()
        }
        activeExposureController = null
        // Stop new frames before marking the detector as closing. Even if
        // CameraX rejects analyzer detachment, detector shutdown must continue.
        val analysisAtDestroy = activeImageAnalysis
        val providerAtDestroy = activeCameraProvider
        runCameraCleanupStep("clear analyzer during service destroy") {
            analysisAtDestroy?.clearAnalyzer()
        }
        val analysisUnboundAtDestroy = runCameraCleanupStep("unbind analysis during service destroy") {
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
                val analyzerClearedAfterDestroy = runCameraCleanupStep("retry analyzer clear after lifecycle destroy") {
                    lingeringAnalysis?.clearAnalyzer()
                }
                val detachedAfterDestroy = runCameraCleanupStep("retry analysis unbind after lifecycle destroy") {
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
                    runCameraCleanupStep("verify analysis detached by destroyed lifecycle") {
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

    private fun stopFormalProtection() {
        val wasRunning = running.value
        // Invalidate every foreground UsageEvents read, including the one-shot
        // refresh launched during service startup, before stopping the monitor.
        foregroundRefreshGeneration.incrementAndGet()
        stopForegroundMonitor()
        detectionJob?.cancel()
        detectionJob = null
        dismissSleepPrompt()
        cameraJob?.cancel()
        cameraJob = null
        protectionJob?.cancel()
        protectionJob = null
        triggered.set(false)
        // cameraWindowId and frame admission are shared with the experiment
        // Analysis window. A repeated formal stop must not invalidate that
        // window when formal protection is already off and the experiment owns it.
        if (wasRunning || experimentCameraJob?.isActive != true) {
            synchronized(cameraWindowStateLock) {
                cameraWindowAcceptingFrames = false
                cameraWindowId++
                resetOpenEyeConfirmationLocked()
            }
        }
        if (sensorRegistered) unregisterMotionSensor("正式保护已关闭", "保留实验页摄像头观察")
        running.value = false

        if (wasRunning) {
            // Remove only the formal foreground state. A bound experiment client
            // keeps the service alive independently and never owns this notification.
            try {
                stopForeground(true)
            } catch (error: Exception) {
                Log.w(TAG, "Unable to remove formal foreground notification after stop", error)
            }
        } else {
            // A failed formal start may have left a recovery notice even though
            // no foreground service is active. Preserve the existing clear behavior.
            try {
                getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
            } catch (error: Exception) {
                Log.w(TAG, "Unable to clear protection notice after explicit stop", error)
            }
        }

        // stopSelf() drops only the started-service state. An experiment page
        // still bound to this service keeps it alive and owns its own camera window.
        stopSelf()
        if (experimentLifecycleOwner != null) startExperimentCamera()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(PROTECTION_NOTIFICATION_CHANNEL_ID, "SleepMate 保护状态", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun notification(message: String): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this, 0, openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, PROTECTION_NOTIFICATION_CHANNEL_ID)
            .setContentIntent(contentPendingIntent)
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setContentTitle("SleepMate")
            .setContentText(message)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun updateNotificationIfChanged(message: String) {
        if (lastNotificationMessage == message) return
        updateNotification(message)
    }

    private fun updateNotification(message: String) {
        val instance = System.identityHashCode(this)
        SleepMateLog.add(this, "通知刷新请求；instance=$instance；pid=${Process.myPid()}；内容=$message")
        try {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(message))
            lastNotificationMessage = message
            // notify() returning without an exception confirms only that the
            // update request was submitted; Android/OEM policy may still hide it.
            SleepMateLog.add(this, "通知更新请求已提交；instance=$instance；内容=$message")
        } catch (e: SecurityException) {
            SleepMateLog.add(
                this,
                "通知更新被系统拒绝；instance=$instance；异常=${e.javaClass.simpleName}: ${e.message}"
            )
            Log.e(TAG, "通知更新被系统拒绝", e)
        } catch (e: Exception) {
            SleepMateLog.add(this, "通知更新失败；instance=$instance；异常=${e.javaClass.simpleName}: ${e.message}")
            Log.e(TAG, "通知更新失败", e)
        }
    }

    private val experimentBinder = ExperimentBinder()

    inner class ExperimentBinder : android.os.Binder() {
        fun service(): ProtectionService = this@ProtectionService
        fun attachObserver(owner: LifecycleOwner) {
            if (experimentLifecycleOwner !== owner) {
                // A replacement Activity must not inherit a camera job whose
                // admission loop is still bound to the previous LifecycleOwner.
                // Invalidate its window before the replacement can publish a frame;
                // the old job's finally block still owns physical camera cleanup.
                cancelExperimentCamera("实验页观察者被新页面替换")
                experimentCameraJob = null
                if (!running.value) {
                    synchronized(cameraWindowStateLock) {
                        cameraWindowAcceptingFrames = false
                        cameraWindowId++
                    }
                }
            }
            experimentLifecycleOwner = owner
            lastExperimentBitmapCaptureAtElapsedMs = 0L
            experimentRecognition.value = null
            experimentCameraStatus.value = "正在启动摄像头…"
            if (!running.value) startExperimentCamera()
        }
        fun detachObserver(owner: LifecycleOwner) {
            // A delayed dispose/disconnect from an older screen must not detach
            // a newer observer that has already taken ownership of this binder.
            if (experimentLifecycleOwner !== owner) return
            // Close experiment-frame admission before clearing the owner or
            // cancelling its job. A queued analyzer callback then either entered
            // before detach or is rejected as stale; formal protection's window
            // is left untouched if it has already taken over the camera.
            synchronized(cameraWindowStateLock) {
                if (!running.value) {
                    cameraWindowAcceptingFrames = false
                    cameraWindowId++
                }
            }
            experimentLifecycleOwner = null
            cancelExperimentCamera("实验页停止或解绑")
            experimentCameraJob = null
            experimentRecognition.value = null
            experimentCameraStatus.value = "未连接"
        }
    }

    override fun onBind(intent: Intent): IBinder? {
        super.onBind(intent)
        registerScreenReceiverIfNeeded()
        SleepMateLog.addCritical(
            this,
            "保护服务 onBind；instance=${System.identityHashCode(this)}；pid=${Process.myPid()}；action=${intent.action}；实例创建后=${SystemClock.elapsedRealtime() - serviceCreatedAtElapsed}毫秒；已有启动命令=$lastStartId"
        )
        return experimentBinder
    }

    override fun onUnbind(intent: Intent): Boolean {
        // A bound-only experiment service must not retain the Activity or camera
        // session if Android drops the final client without a normal UI dispose.
        experimentLifecycleOwner?.let(experimentBinder::detachObserver)
        SleepMateLog.addCritical(
            this,
            "保护服务 onUnbind；instance=${System.identityHashCode(this)}；pid=${Process.myPid()}；action=${intent.action}；实例创建后=${SystemClock.elapsedRealtime() - serviceCreatedAtElapsed}毫秒；已有启动命令=$lastStartId"
        )
        return super.onUnbind(intent)
    }

    companion object {
        val running = MutableStateFlow(false)
        // Null means the persisted preference is authoritative until this process
        // receives an explicit start/stop request. Compose observes later changes
        // immediately instead of waiting for foreground-service promotion.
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

        internal fun canRunExperimentCamera(context: Context): Boolean =
            lifecycleRequests.canRunExperimentCamera(
                formalRunning = { running.value },
                desiredEnabled = { isProtectionDesired(context) }
            )

        private fun setProtectionDesired(context: Context, enabled: Boolean) {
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
            protectionDesired.value = enabled
        }

        const val ACTION_START = "com.sleepmate.app.START"
        const val ACTION_RECOVER = "com.sleepmate.app.RECOVER"
        const val ACTION_SELECTION_CHANGED = "com.sleepmate.app.SELECTION_CHANGED"
        private const val ACTION_RECONCILE = "com.sleepmate.app.RECONCILE"

        // Selection is persisted on the UI thread before the service command is
        // delivered. Invalidate any UsageEvents read immediately so it cannot
        // publish a foreground decision based on the previous selection.
        fun invalidateForegroundRefreshForSelectionChange() {
            activeInstance?.foregroundRefreshGeneration?.incrementAndGet()
        }
        private const val ACTIVE_FOREGROUND_POLL_MS = 2500L
        private const val IDLE_FOREGROUND_POLL_MS = 4500L
        private const val MOTION_SENSOR_SAMPLING_PERIOD_US = 300_000
        private const val MOTION_SENSOR_MAX_REPORT_LATENCY_US = 0
        private const val PHONE_STILL_REQUIRED_MS = 8000L
        // Technical window validity is evaluated independently from awake confirmation.
        // Initial values intentionally match the previous thresholds; tune separately only
        // after real-device frame timing has been measured.
        private const val MIN_VALID_ANALYZED_FRAMES = 5
        private const val MIN_VALID_ANALYSIS_COVERAGE_MS = 1000L
        private const val MAX_VALID_ANALYSIS_FRAME_GAP_MS = 1500L

        private const val MIN_VALID_EYE_FRAMES = 5
        private const val MIN_AWAKE_OBSERVATION_DURATION_MS = 1000L
        private const val MIN_SLEEP_CLOSED_EYE_RATIO = 0.80f
        private const val MIN_AWAKE_RATIO = 0.25f
        private const val MAX_AWAKE_UNKNOWN_FRAME_RATIO = 0.60f
        private const val MAX_SLEEP_UNKNOWN_FRAME_RATIO = 0.50f
        private const val INITIAL_USAGE_EVENT_PRIMARY_WINDOW_MS = 60 * 60 * 1000L
        private const val INITIAL_USAGE_EVENT_FALLBACK_WINDOW_MS = 24 * 60 * 60 * 1000L
        private const val INITIAL_USAGE_RECOVERY_RETRY_MS = 15_000L
        private const val USAGE_EVENT_OVERLAP_MS = 5_000L
        const val MONITOR_HEARTBEAT_LOG_INTERVAL_MS = 5 * 60_000L
        private const val MEDIA_PAUSE_SETTLE_MS = 350L
        private const val CAMERA_WINDOW_MS = 5_000L
        private const val CAMERA_PROVIDER_TIMEOUT_MS = 10_000L
        private const val SENSOR_INITIAL_SAMPLE_TIMEOUT_MS = 10_000L
        private const val SENSOR_EVENT_STALE_TIMEOUT_MS = 5_000L
        private const val INVALID_SENSOR_SAMPLE_LOG_INTERVAL_MS = 5_000L
        private const val CAMERA_TASK_DRAIN_TIMEOUT_MS = 5_000L
        private const val MOVEMENT_THRESHOLD = 1.0f
        // A 1.5 m/s² gravity-vector change is approximately a 9° device rotation.
        private const val ORIENTATION_MOVEMENT_THRESHOLD = 1.5f
        private const val TAG = "SleepMate"
        // Keep the legacy channel ID: Android persists channel identity and user-controlled settings by ID.
        const val PROTECTION_NOTIFICATION_CHANNEL_ID = "sleepguard_protection"
        private const val NOTIFICATION_ID = 1001

        // All callers hold lifecycleRequests' lock across admission and delivery.
        private fun requestServiceStartLocked(
            context: Context,
            action: String,
            explicitRestartAfterStop: Boolean = false
        ) {
            if (lifecycleRequests.shouldSkipStart(
                    action == ACTION_RECONCILE,
                    running.value,
                    explicitRestartAfterStop
                )
            ) return
            val requestId = lifecycleRequests.tryMarkPending() ?: return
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

        // User-initiated start: persist the user's intent before starting protection.
        fun start(context: Context) {
            lifecycleRequests.withLock {
                // stopService() is asynchronous. If the user immediately starts
                // again, the old instance may still report running=true even though
                // its destruction is already queued. Preserve that transition so
                // the explicit new start is not deduplicated against the dying one.
                val restartingAfterStop = lifecycleRequests.isStopPending()
                setProtectionDesired(context, true)
                lifecycleRequests.clearStopPending()
                requestServiceStartLocked(
                    context,
                    ACTION_START,
                    explicitRestartAfterStop = restartingAfterStop
                )
            }
        }

        /**
         * Publishes a user-visible recovery notice only while protection is still
         * desired but this process has no running service. It must never replace
         * the foreground notification of a service that is actually active.
         */
        fun notifyRecoveryRequired(context: Context, message: String) {
            // Serialize the final state check and notification replacement with
            // startForeground(). Otherwise a delayed recovery notice can overwrite
            // the foreground notification after a concurrent service startup.
            lifecycleRequests.withLock {
                // A failed preference write leaves the previous enabled value in
                // storage, but an explicit stop still wins in this process.
                if (!lifecycleRequests.shouldRestore(isProtectionDesired(context)) || running.value) {
                    return@withLock
                }
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        val channel = NotificationChannel(
                            PROTECTION_NOTIFICATION_CHANNEL_ID,
                            "SleepMate 保护状态",
                            NotificationManager.IMPORTANCE_LOW
                        )
                        context.getSystemService(NotificationManager::class.java)
                            .createNotificationChannel(channel)
                    }
                    val openAppIntent = Intent(context, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    }
                    val contentPendingIntent = PendingIntent.getActivity(
                        context,
                        0,
                        openAppIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                    val notificationManager = context.getSystemService(NotificationManager::class.java)
                    val notificationsEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
                    val runtimePermissionGranted = Build.VERSION.SDK_INT < 33 ||
                        context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
                        PackageManager.PERMISSION_GRANTED
                    val channelEnabled = Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
                        notificationManager.getNotificationChannel(PROTECTION_NOTIFICATION_CHANNEL_ID)
                            ?.importance?.let { it != NotificationManager.IMPORTANCE_NONE } == true
                    if (!notificationsEnabled || !runtimePermissionGranted || !channelEnabled) {
                        SleepMateLog.add(
                            context,
                            "保护恢复通知未能显示；通知开关=$notificationsEnabled；运行时权限=$runtimePermissionGranted；通知渠道=$channelEnabled；内容=$message"
                        )
                        return@withLock
                    }
                    val notice = NotificationCompat.Builder(context, PROTECTION_NOTIFICATION_CHANNEL_ID)
                        .setContentIntent(contentPendingIntent)
                        .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
                        .setContentTitle("SleepMate")
                        .setContentText(message)
                        .setOngoing(true)
                        .setOnlyAlertOnce(true)
                        .build()
                    notificationManager.notify(NOTIFICATION_ID, notice)
                    SleepMateLog.add(context, "保护恢复通知发布请求已提交；内容=$message")
                } catch (error: Exception) {
                    SleepMateLog.add(
                        context,
                        "保护恢复通知发布失败；内容=$message；异常=${error.javaClass.simpleName}: ${error.message}"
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
                requestServiceStartLocked(context, if (running.value) ACTION_RECONCILE else ACTION_RECOVER)
            }
        }

        fun stop(context: Context): Boolean {
            return lifecycleRequests.withLock {
                lifecycleRequests.markStopPending()
                // Stop wins immediately in this process, even if persistence fails.
                protectionDesired.value = false
                var desiredStatePersisted = true
                try {
                    setProtectionDesired(context, false)
                } catch (error: Exception) {
                    desiredStatePersisted = false
                    Log.e(TAG, "Unable to persist protection-disabled state; stopping the current service anyway", error)
                } finally {
                    lifecycleRequests.clear()
                    try {
                        val service = activeInstance
                        if (service != null) {
                            // stopFormalProtection() removes either the formal foreground
                            // notification or a stale recovery notice itself.
                            service.stopFormalProtection()
                        } else {
                            context.stopService(Intent(context, ProtectionService::class.java))
                            // Notification cleanup is best-effort; it must not turn
                            // an accepted explicit stop into a failed stop request.
                            try {
                                context.getSystemService(NotificationManager::class.java)
                                    .cancel(NOTIFICATION_ID)
                            } catch (error: Exception) {
                                Log.w(TAG, "Unable to clear stale protection notification after stop", error)
                            }
                        }
                    } catch (error: Exception) {
                        lifecycleRequests.clearStopPending()
                        Log.e(TAG, "Unable to stop protection service", error)
                        throw error
                    }
                }
                desiredStatePersisted
            }
        }
    }
}

/** A lifecycle event is fresh only when it occurred after recovery began. */
internal fun isForegroundLifecycleEventFresh(
    eventTimestamp: Long,
    waitingStartedAtWallTimeMs: Long
): Boolean = waitingStartedAtWallTimeMs > 0L && eventTimestamp >= waitingStartedAtWallTimeMs

/** A visible selected app is immediately usable; otherwise wait for a fresh lifecycle event. */
internal fun shouldResolveForegroundRecoveryWait(
    selectedAppVisible: Boolean?,
    observedFreshLifecycleEvent: Boolean,
    hasVisibleActivity: Boolean
): Boolean = selectedAppVisible == true ||
    (observedFreshLifecycleEvent && hasVisibleActivity)

// Small predicates used only by ProtectionService stay beside their call sites.
// They remain internal so JVM tests can verify the exact safety conditions.
internal fun shouldAdmitForegroundCameraFrame(
    screenInteractive: Boolean,
    deviceInteractive: Boolean,
    targetAppForeground: Boolean,
    keyguardLocked: Boolean
): Boolean =
    screenInteractive && deviceInteractive && targetAppForeground && !keyguardLocked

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

internal fun shouldShutdownCameraExecutor(
    inFlightDetectorTasks: Int,
    cameraAnalysisDetached: Boolean
): Boolean = inFlightDetectorTasks == 0 && cameraAnalysisDetached

internal fun isCameraAnalysisDetached(
    unbindSucceeded: Boolean,
    providerReportsDetached: Boolean,
    analyzerCleared: Boolean = false
): Boolean = unbindSucceeded || providerReportsDetached || analyzerCleared

internal fun shouldExecuteProtectionAction(
    protectionJobActive: Boolean,
    stopPending: Boolean = false
): Boolean = protectionJobActive && !stopPending

internal fun shouldExecuteDeviceAdminLock(
    protectionJobActive: Boolean,
    adminActive: Boolean,
    stopPending: Boolean = false
): Boolean = shouldExecuteProtectionAction(
    protectionJobActive = protectionJobActive,
    stopPending = stopPending
) && adminActive
