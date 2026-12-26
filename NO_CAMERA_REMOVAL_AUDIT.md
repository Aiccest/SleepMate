# no-camera implementation audit

Baseline: `camera` commit `00014cd40e0d148bec82a03f9ca420c396bae1d2`
Audited branch head before this documentation cleanup: `684c259e7ff55cae3eafc40c7866f7a850477c77`

## Scope and result

The no-camera branch was rebuilt from the stated camera baseline. The changes remove camera capture, face-detection, and recognition-experiment functionality while retaining the existing motion-triggered sleep-confirmation and protection-execution path.

This document records the implemented state. It replaces the earlier pre-implementation review map.

## Removed camera-only functionality

- Camera runtime permission request, permission status UI, and the camera permission gate when starting protection.
- Recognition-experiment screen/navigation/settings entry and experiment-specific log UI.
- Camera verbose/experiment logging controls and camera-frame diagnostic logging/storage.
- Camera state, camera lifecycle and frame-processing paths in `ProtectionService`, including CameraX window/session handling and ML Kit analysis.
- Camera-only source files and tests (including the unused `LumaPlaneSampler.kt` image Y-plane utility), CameraX/ML Kit dependencies, camera manifest permissions/hardware declarations, and camera foreground-service type.

The remaining ordinary protection logs and detailed diagnostics are not camera-specific and remain.

## Retained protection path

The current no-camera path is:

`scheduleDetection()` → sensor freshness and continuous-stillness gates → `startAwakeConfirmation()` → `showSleepPrompt()` → timeout decision → `onSleepConfirmed()` → `launchProtectionExecution()` → `performProtection()`.

- The configured detection interval, sensor freshness checks, and continuous-stillness gate remain in place.
- Once stillness qualifies, the service displays the existing sleep-confirmation overlay directly; it does not open a camera window or run eye/face recognition.
- The overlay's existing countdown, button interaction, layout, dimensions, and styling are retained.
- The downstream protection execution remains: stop detection/sensors, best-effort media pause, HOME navigation and bounded confirmation, then device-admin lock when available. Failure to confirm HOME does not suppress the lock attempt.
- The lifecycle request serialization and post-sleep foreground re-entry behavior remain.

## Direct baseline comparisons performed

At the audited head, the following complete method bodies were compared with the baseline `00014cd4`:

- `showSleepPrompt()`: byte-for-byte identical.
- `launchProtectionExecution()`: byte-for-byte identical.
- `performProtection()`: byte-for-byte identical.
- `onSleepConfirmed()`: executable logic identical; only its explanatory comment changed to remove the obsolete camera-evidence wording.

The service's camera-specific state, experiment binding/lifecycle code, camera window and frame-analysis regions were removed. The main activity and logging source were also searched for camera/experiment entry points and camera-specific diagnostic references; no such references remained in those files at the audited head.

## Build verification

GitHub Actions run #604 built commit `684c259e7ff55cae3eafc40c7866f7a850477c77` on branch `no-camera` and completed successfully.

The run passed unit tests, Android lint, signed ARM64 release APK assembly, the no-camera permission/runtime-dependency verification, and artifact upload. The camera-specific APK verification step was skipped as intended for this branch. The pre-release publication job was also skipped; this was not a build failure.

Run: https://github.com/Aiccest/SleepMate/actions/runs/51969753945

## Camera-independent test coverage retained

The deleted camera exposure test file also contained three camera-independent checks. Their coverage was retained in the existing focused test suites rather than discarded with the camera-only test class: same-second diagnostic ordering and legacy/capacity behavior in `SleepMateLogMergeTest`, and the interval value 16 normalization boundary in `DetectionIntervalPreferencesTest`.

## Verification boundary / remaining work

- CI success verifies the build and automated checks; it does not replace installation and behavioral testing on a physical device.
- Physical-device verification is still required for service start/stop, the full detection interval, the continuous-stillness trigger, overlay countdown/button, media pause, HOME navigation, device-admin lock, and portrait/landscape overlay presentation.
- This audit records the focused method-level comparisons above; it does not claim that every line across all 34 commits was manually reviewed.
