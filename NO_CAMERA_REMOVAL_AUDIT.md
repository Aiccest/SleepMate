# no-camera removal audit (baseline: camera @ 00014cd40e0d148bec82a03f9ca420c396bae1d2)

This is the review map before implementation. No production source has been changed on this fresh branch.

## Keep unchanged
- Foreground selection and UsageEvents pipeline: `UsageEventsQueryExecutor`, `UsageEventsSnapshotReader`, `ForegroundMonitor`, `UsageActivityState`, selected-app visible/foreground reducer, bounded query recovery, notification publication.
- Motion/stillness path: accelerometer registration, idle interval, stillness gate, keyguard stop policy, `scheduleDetection`.
- Sleep confirmation UI: `showSleepPrompt()`, `dismissSleepPrompt()`, existing overlay controller and its visual dimensions/layout.
- Sleep decision/execution: one-shot `triggered` gate, `launchProtectionExecution()`, `onSleepConfirmed()`, `performProtection()`, media pause, HOME, device-admin lock, post-sleep foreground re-entry gate.
- Non-camera settings, status-bar/title branding, notification and service lifecycle behavior.

## Remove: dependency / platform declarations
- `app/build.gradle.kts`: CameraX core/camera2/lifecycle and ML Kit face-detection dependencies; change camera-specific versionName suffix to normal no-camera version.
- `AndroidManifest.xml`: CAMERA and FOREGROUND_SERVICE_CAMERA permissions, camera hardware feature declarations, camera foreground-service type and camera-specific service description. Retain the required non-camera foreground service declaration (specialUse) and its existing property.
- `.github/workflows/build.yml`: make no-camera APK permission/runtime graph verification run on `no-camera`; keep camera verification for camera branches.

## Remove: camera-only source files and tests
- Main source: `AwakeEvidencePolicy.kt`, `CameraExposureController.kt`, `DetectorSessionPool.kt`, `FaceOrientationRecoveryPolicy.kt`, `FaceValidationEngine.kt`, `LowLightEnhancementLab.kt`, `MlKitFaceDetector.kt`, `Nv21LowLightFrame.kt`, `OrientationFrameAdmission.kt`, `RecognitionExperimentScreen.kt`, `SharedExposureFeedbackCore.kt`, `SharedMlKitDetectionCore.kt`.
- Camera-only tests: `AwakeEvidencePolicyTest.kt`, `DetectorSessionPoolTest.kt`, `FaceOrientationRecoveryPolicyTest.kt`, `FaceValidationEngineTest.kt`, `OrientationFrameAdmissionTest.kt`, `SharedExposureFeedbackCoreTest.kt` (verify each test has no non-camera consumers before deletion).

## MainActivity.kt removal map
- Remove `Screen.RECOGNITION_EXPERIMENT`, camera permission state/result launcher/request and refresh check.
- Remove camera permission gate from starting protection; camera must no longer be a prerequisite.
- Remove recognition experiment navigation callback/screen branch and SettingsEntry.
- Remove camera permission row from permission UI.
- Remove camera verbose diagnostics state and switch from LogsScreen.
- Review experiment-log tab/filter UI separately; remove only if it exists solely for the recognition experiment. Keep ordinary formal protection logs.

## SleepMateLog.kt removal map
- Remove camera-specific verbose preference key, getter/setter, gating helpers, `addCameraVerbose`, `addExperimentCameraVerbose`, pending experiment-camera batch and flush machinery, and camera-only batch size.
- Inspect all `addExperiment` / `readExperiment` / `clearExperiment` consumers before deciding whether the experiment log store can be removed entirely; do not remove shared diagnostic primitives without call-site proof.

## ProtectionService.kt removal map

### Camera-only state/imports (remove after method references are gone)
- Camera2/CameraX/ML Kit imports, camera executor, detector session pool/leases, exposure controller/provider/image-analysis references, camera mutex/window token/accepting-frames state, camera and experiment camera jobs, experiment lifecycle owner/binder/snapshots/status, frame/evidence counters, camera-only atomic counters and camera diagnostic helpers.
- `cameraWindowStateLock` and `eyeEvidenceEpochInWindow` are camera-window ownership state; remove with all camera-window uses, not by deleting unrelated synchronized blocks.
- `motionDiagnostic*`, `screenReceiverRegistered`, foreground lifecycle state, motion sensor state, `triggered`, `postSleepReentryGate`, and overlay fields are NOT camera-only; keep.

### Camera-only methods / regions
- Lines 1521-1598: experiment camera owner, cancellation, and experiment camera loop — remove.
- `startCameraCheck()` at ~1599: retain as the stillness-trigger entry but replace its camera round with a direct call to `showSleepPrompt()` after the existing keyguard/foreground checks; preserve notification/sensor scheduling semantics deliberately.
- Lines 1663-3579: `runCameraWindow()`, CameraX bind/unbind, orientation/frame admission, exposure feedback, ML Kit tasks, face/eye evidence and camera cleanup helpers — remove as one reviewed method-bounded region. Check the call graph first; do not include `scheduleDetection()` at ~3580.
- `resetOpenEyeConfirmationLocked()`, `resetEyeEvidenceAfterTechnicalFailureLocked()`, camera diagnostics and bitmap capture helpers — remove only after confirming all callers are in camera region.
- `onDestroy()` at ~4201: remove camera-window invalidation, exposure/analyzer/provider teardown, detector-pool/executor shutdown. Preserve service scope cancellation, overlay dismissal, sensor unregister, receiver unregister, and `super.onDestroy()`.
- `ExperimentBinder`, experiment-only `onBind` return path, `canRunExperimentCamera()`, camera-only top-level helper functions at file end — remove. Preserve lifecycle logging if binding remains needed by another feature; otherwise remove binding override only after checking service binding call sites.

### Camera-to-overlay behavior
Current stillness route is `scheduleDetection()` → `startCameraCheck()` → `runCameraWindow()` → reliable sleep/awake decision or `showSleepPrompt()`. No-camera route must become `scheduleDetection()` → `startCameraCheck()` → `showSleepPrompt()`. The existing 10-second overlay and its `onSleepConfirmed` callback remain unchanged. Do not modify overlay dimensions/styles.

## Review sequence
1. Confirm this baseline builds unchanged (camera validation path).
2. Remove UI permission/experiment entry and logging-only camera toggles with exact call-site checks.
3. Remove camera-only files/dependencies/manifest declarations as one coherent buildable step.
4. Refactor ProtectionService using method boundaries and compile after each logical slice; keep the overlay/execution chain intact.
5. Search whole repository for camera/ML Kit references; classify intentional workflow/audit text vs executable residue.
6. Run unit tests, lint, signed ARM64 APK, manifest permission check and runtime dependency graph check.

## Call-site checks completed during review
- `scheduleDetection()` calls `startCameraCheck()` only after the configured idle interval, valid/fresh accelerometer data, and the continuous stillness threshold. The no-camera replacement belongs at this boundary; do not alter the preceding gates.
- Current `startCameraCheck()` has three camera-specific branches: camera window execution, reliable closed-eye / open-eye result handling, and unresolved-result fallback to `showSleepPrompt()`. No-camera should remove the first two and route directly to the existing prompt; retain the prompt's own eligibility, overlay-permission, timeout and retry behavior.
- `showSleepPrompt()` is already camera-independent. It owns the existing 10-second countdown and invokes `onSleepConfirmed("overlay_prompt_timeout")`; its dimensions, styling, click behavior and timeout must remain unchanged.
- `onSleepConfirmed()` is shared by the overlay and was previously also reachable from camera evidence. Only its explanatory comment mentions camera evidence; the atomic one-shot gate and protection job creation are non-camera and must remain.
- `onDestroy()` currently has a clean non-camera prefix (scope cancellation, overlay dismissal, sensor and screen receiver teardown) followed by a camera-only teardown tail. Remove only that tail; retain `super.onDestroy()` exactly once.
- `ExperimentBinder` / `onBind()` / `onUnbind()` exist solely to support `RecognitionExperimentScreen` in the current tree. Verify no other bindService call site before removing them; preserve the service's start/stop lifecycle and critical lifecycle diagnostics.
- The LogsScreen has a separate "识别实验 / 正式保护" source selector and an experiment log store. This is recognition-experiment-only UI/data; after confirming no non-camera caller of `addExperiment`, `readExperiment`, or `clearExperiment`, remove that experiment store and selector as a coherent unit. Keep formal log filters and runtime diagnostics.
- The current HOME start path explicitly requests CAMERA before Usage Access / overlay permissions. This gate must be removed so camera permission is not a prerequisite; retain selected-app, Usage Access and overlay checks.
- The permission status card's CAMERA row and the LogsScreen camera verbose switch are UI-only camera controls and should be removed with their state/callbacks.
