package com.sleepmate.app

/**
 * Stable identifiers for persisted diagnostic events.
 *
 * These values are storage/API identifiers, not user-facing text. Keep them
 * locale-independent; translate only when rendering a record for display.
 */
internal object DiagnosticEventIds {
    const val FOREGROUND_MONITOR_FAILED = "foreground_monitor_failed"
    const val FOREGROUND_MONITOR_HEARTBEAT = "foreground_monitor_heartbeat"
    const val FOREGROUND_MONITOR_STARTED = "foreground_monitor_started"
    const val FOREGROUND_MONITOR_NOT_STARTED_SCREEN_OFF = "foreground_monitor_not_started_screen_off"
    const val SCREEN_TURNED_OFF = "screen_turned_off"
    const val SCREEN_OFF_DETECTION_PAUSED = "screen_off_detection_paused"
    const val SCREEN_TURNED_ON = "screen_turned_on"
    const val SERVICE_INSTANCE_CREATED = "service_instance_created"
    const val SERVICE_START_COMMAND_RECEIVED = "service_start_command_received"
    const val SERVICE_START_RECOVERY_REQUEST_REISSUED = "service_start_recovery_request_reissued"
    const val SERVICE_START_RECOVERY_REQUEST_FAILED = "service_start_recovery_request_failed"
    const val SERVICE_START_COMMAND_COMPLETED = "service_start_command_completed"
    const val FOREGROUND_MONITOR_RECONCILIATION = "foreground_monitor_reconciliation"
    const val SELECTED_APP_CONFIGURATION_READ_FAILED = "selected_app_configuration_read_failed"
    const val USAGE_EVENTS_CLOCK_ROLLBACK = "usage_events_clock_rollback"
    const val USAGE_EVENTS_QUERY_SUMMARY = "usage_events_query_summary"
    const val USAGE_EVENTS_DUPLICATE_SKIPPED = "usage_events_duplicate_skipped"
    const val USAGE_EVENTS_QUERY_RETURNED_NULL = "usage_events_query_returned_null"
    const val USAGE_EVENTS_QUERY_TIMED_OUT = "usage_events_query_timed_out"
    const val USAGE_EVENTS_QUERY_WORKER_RECOVERED = "usage_events_query_worker_recovered"
    const val USAGE_EVENTS_QUERY_STILL_RUNNING = "usage_events_query_still_running"
    const val USAGE_EVENTS_QUERY_FAILED = "usage_events_query_failed"
    const val FOREGROUND_HISTORY_REPLAY_UNKNOWN = "foreground_history_replay_unknown"
    const val FOREGROUND_HISTORY_CHECKPOINT_ESTABLISHED = "foreground_history_checkpoint_established"
    const val FOREGROUND_HISTORY_RECOVERED = "foreground_history_recovered"
    const val SELECTED_APP_VISIBILITY_EVENT = "selected_app_visibility_event"
    const val SELECTED_APP_FOREGROUND_STATE_CHANGED = "selected_app_foreground_state_changed"
    const val SELECTED_FOREGROUND_SNAPSHOT = "selected_foreground_snapshot"
    const val SELECTED_APP_FOREGROUND_STATE_UNKNOWN = "selected_app_foreground_state_unknown"
    const val SELECTED_APP_ENTERED_VISIBLE_RANGE = "selected_app_entered_visible_range"
    const val ALL_SELECTED_APPS_LEFT_VISIBLE_RANGE = "all_selected_apps_left_visible_range"
    const val MOTION_SENSOR_REREGISTRATION_SKIPPED = "motion_sensor_reregistration_skipped"
    const val MOTION_SENSOR_LOOKUP_FAILED = "motion_sensor_lookup_failed"
    const val MOTION_SENSOR_UNAVAILABLE = "motion_sensor_unavailable"
    const val MOTION_SENSOR_REGISTRATION_FAILED = "motion_sensor_registration_failed"
    const val MOTION_SENSOR_REGISTRATION_RESULT = "motion_sensor_registration_result"
    const val MOTION_SENSOR_UNREGISTRATION_SKIPPED = "motion_sensor_unregistration_skipped"
    const val MOTION_SENSOR_UNREGISTRATION_RESULT = "motion_sensor_unregistration_result"
    const val KEYGUARD_STILL_SHOWING = "keyguard_still_showing"
    const val MOTION_SENSOR_SAMPLE_INVALID = "motion_sensor_sample_invalid"
    const val MOTION_SENSOR_FIRST_VALID_SAMPLE = "motion_sensor_first_valid_sample"
    const val MOTION_SENSOR_SAMPLE_DIAGNOSTIC = "motion_sensor_sample_diagnostic"
    const val MOTION_DETECTED = "motion_detected"
    const val PHONE_BECAME_STILL = "phone_became_still"
    const val DETECTION_SCHEDULED = "detection_scheduled"
    const val DETECTION_INTERVAL_ELAPSED_SENSOR_CHECK = "detection_interval_elapsed_sensor_check"
    const val MOTION_SENSOR_UNAVAILABLE_RETRY_SCHEDULED = "motion_sensor_unavailable_retry_scheduled"
    const val WAITING_FOR_FIRST_MOTION_SAMPLE = "waiting_for_first_motion_sample"
    const val MOTION_SENSOR_SAMPLE_INVALID_RETRY_SCHEDULED = "motion_sensor_sample_invalid_retry_scheduled"
    const val SLEEP_CONFIRMATION_OVERLAY_PERMISSION_MISSING = "sleep_confirmation_overlay_permission_missing"
    const val SLEEP_CONFIRMATION_OVERLAY_FAILED = "sleep_confirmation_overlay_failed"
    const val SLEEP_CONFIRMATION_OVERLAY_RETRY_SCHEDULED = "sleep_confirmation_overlay_retry_scheduled"
    const val SLEEP_CONFIRMATION_OVERLAY_WAITING = "sleep_confirmation_overlay_waiting"
    const val SLEEP_CONFIRMATION_OVERLAY_SHOWN = "sleep_confirmation_overlay_shown"
    const val SLEEP_CONFIRMATION_DUPLICATE_IGNORED = "sleep_confirmation_duplicate_ignored"
    const val SLEEP_CONFIRMED = "sleep_confirmed"
    const val SLEEP_CONFIRMATION_IGNORED_EXECUTION_FINISHING = "sleep_confirmation_ignored_execution_finishing"
    const val MEDIA_PAUSE_ATTEMPT_FAILED = "media_pause_attempt_failed"
    const val PROTECTION_EXECUTION_CANCELLED_BEFORE_MEDIA_PAUSE = "protection_execution_cancelled_before_media_pause"
    const val PROTECTION_EXECUTION_STARTED = "protection_execution_started"
    const val HOME_HANDLER_RESOLVED = "home_handler_resolved"
    const val HOME_LAUNCH_CANCELLED_BEFORE_REQUEST = "home_launch_cancelled_before_request"
    const val HOME_LAUNCH_REQUESTED = "home_launch_requested"
    const val HOME_CONFIRMATION_CHECK = "home_confirmation_check"
    const val HOME_LAUNCH_FAILED = "home_launch_failed"
    const val HOME_NOT_CONFIRMED_LOCK_CHECK_CONTINUES = "home_not_confirmed_lock_check_continues"
    const val HOME_CONFIRMED = "home_confirmed"
    const val DEVICE_LOCK_CANCELLED_BEFORE_REQUEST = "device_lock_cancelled_before_request"
    const val DEVICE_LOCK_NOT_REQUESTED = "device_lock_not_requested"
    const val DEVICE_LOCK_REQUESTED = "device_lock_requested"
    const val DEVICE_LOCK_FAILED = "device_lock_failed"
    const val MEDIA_PAUSE_KEY_DISPATCHED = "media_pause_key_dispatched"
    const val MEDIA_PAUSE_DISPATCH_FAILED = "media_pause_dispatch_failed"
    const val MOTION_SENSOR_ACCURACY_CHANGED = "motion_sensor_accuracy_changed"
    const val SERVICE_INSTANCE_DESTROYED = "service_instance_destroyed"
    const val BOOT_BROADCAST_RECEIVED = "boot_broadcast_received"
    const val BOOT_RESTORE_REQUESTED = "boot_restore_requested"
    const val BOOT_RESTORE_FAILED = "boot_restore_failed"
    const val NOTIFICATION_UPDATE_FAILED = "notification_update_failed"
    const val NOTIFICATION_CHANNEL_CREATED = "notification_channel_created"
    const val NOTIFICATION_OBJECT_BUILT = "notification_object_built"
    const val NOTIFICATION_MANAGER_RETURNED = "notification_manager_returned"
    const val MAIN_ACTIVITY_OPERATION_FAILED = "main_activity_operation_failed"
    const val MAIN_ACTIVITY_STATE_SNAPSHOT = "main_activity_state_snapshot"
    const val SERVICE_OPERATION_FAILED = "service_operation_failed"
    const val SERVICE_INSTANCE_PREVIOUS_RECORD_FOUND = "service_instance_previous_record_found"
    const val SERVICE_START_REJECTED_PROTECTION_DISABLED = "service_start_rejected_protection_disabled"
    const val FOREGROUND_MONITOR_STOP_REQUESTED = "foreground_monitor_stop_requested"
    const val POST_SLEEP_DETECTION_PAUSED_AWAITING_REENTRY = "post_sleep_detection_paused_awaiting_reentry"
    const val SERVICE_FOREGROUND_PROMOTION_FAILED = "service_foreground_promotion_failed"
    const val RECOVERY_NOTICE_REQUESTED = "recovery_notice_requested"
    const val RECOVERY_NOTICE_SUBMITTED = "recovery_notice_submitted"
    const val RECOVERY_NOTICE_FAILED = "recovery_notice_failed"
    const val SERVICE_TASK_REMOVED = "service_task_removed"
    const val SERVICE_TASK_REMOVAL_RECOVERY_REQUESTED = "service_task_removal_recovery_requested"
    const val SERVICE_TASK_REMOVAL_RECOVERY_FAILED = "service_task_removal_recovery_failed"
    const val SERVICE_BOUND = "service_bound"
    const val SERVICE_UNBOUND = "service_unbound"
    const val PROTECTION_EXECUTION_UNHANDLED_FAILURE = "protection_execution_unhandled_failure"
    const val NOTIFICATION_UPDATE_SUBMITTED = "notification_update_submitted"
    const val NOTIFICATION_REFRESH_REQUESTED = "notification_refresh_requested"
    const val AWAKE_CONFIRMED_BY_USER = "awake_confirmed_by_user"
    const val WAITING_FOR_FULL_DETECTION_INTERVAL = "waiting_for_full_detection_interval"
    const val SELECTED_APP_REENTERED_DURING_PROTECTION_EXECUTION = "selected_app_reentered_during_protection_execution"
    const val POST_SLEEP_FOREGROUND_WAIT_RELEASED = "post_sleep_foreground_wait_released"
    const val EXPERIMENT_CAMERA_TASK_CANCELLED = "experiment_camera_task_cancelled"
    const val EXPERIMENT_CAMERA_WINDOW_FAILED_RETRY = "experiment_camera_window_failed_retry"
    const val EXPERIMENT_CAMERA_RECOGNITION_STOPPED = "experiment_camera_recognition_stopped"
    const val EXPERIMENT_CAMERA_OPERATION_FAILED = "experiment_camera_operation_failed"
    const val CAMERA_WINDOW_OPENING = "camera_window_opening"
    const val CAMERA_PERMISSION_CONFIRMED = "camera_permission_confirmed"
    const val CAMERA_PROVIDER_WAITING = "camera_provider_waiting"
    const val CAMERA_PROVIDER_READY = "camera_provider_ready"
    const val CAMERA_BINDING_FRONT_CAMERA = "camera_binding_front_camera"
    const val CAMERA_STARTUP_TIMING = "camera_startup_timing"
    const val CAMERA_ANALYSIS_ENDED = "camera_analysis_ended"
    const val EXPERIMENT_CAMERA_SESSION_ENDED = "experiment_camera_session_ended"
    const val CAMERA_WINDOW_CANCELLED = "camera_window_cancelled"
    const val CAMERA_ORIENTATION_RESET_REOPENED = "camera_orientation_reset_reopened"
    const val CAMERA_ROTATION_UPDATED = "camera_rotation_updated"
    const val CAMERA_DISPLAY_ROTATION_UPDATE_SKIPPED = "camera_display_rotation_update_skipped"
    const val CAMERA_PHYSICAL_ORIENTATION_LISTENER_ENABLED = "camera_physical_orientation_listener_enabled"
    const val CAMERA_PHYSICAL_ORIENTATION_LISTENER_UNAVAILABLE = "camera_physical_orientation_listener_unavailable"
    const val CAMERA_WINDOW_INVALIDATED_ORIENTATION_RESET = "camera_window_invalidated_orientation_reset"
    const val CAMERA_PHYSICAL_ORIENTATION_UPDATE_SKIPPED = "camera_physical_orientation_update_skipped"
    const val CAMERA_EXPERIMENT_BOUND = "camera_experiment_bound"
    const val CAMERA_MLKIT_DETECTOR_CONFIG = "camera_mlkit_detector_config"
    const val CAMERA_EXPOSURE_WINDOW_SUMMARY = "camera_exposure_window_summary"
    const val CAMERA_EXPOSURE_DIAGNOSTIC = "camera_exposure_diagnostic"
    const val CAMERA_ANALYZER_STALE_CALLBACK = "camera_analyzer_stale_callback"
    const val CAMERA_ANALYZER_FRAME_DROPPED = "camera_analyzer_frame_dropped"
    const val CAMERA_ANALYZER_FRAME_REJECTED = "camera_analyzer_frame_rejected"
    const val CAMERA_INPUT_DIAGNOSTIC = "camera_input_diagnostic"
    const val CAMERA_INPUT_IMAGE_NULL = "camera_input_image_null"
    const val CAMERA_FRAME_ENHANCEMENT = "camera_frame_enhancement"
    const val MLKIT_FACE_RESULT = "mlkit_face_result"
    const val CAMERA_FACE_BOX = "camera_face_box"
    const val CAMERA_UNKNOWN_EYE_CAUSE = "camera_unknown_eye_cause"
    const val CAMERA_EYE_FRAME_DIAGNOSTIC = "camera_eye_frame_diagnostic"
    const val CAMERA_EYE_DECISION_EVIDENCE = "camera_eye_decision_evidence"
}

internal object DiagnosticEventCategories {
    const val FOREGROUND_MONITOR = "foreground_monitor"
    const val SCREEN_STATE = "screen_state"
    const val LIFECYCLE = "lifecycle"
    const val FOREGROUND_QUERY = "foreground_query"
    const val FOREGROUND_STATE = "foreground_state"
    const val MOTION_SENSOR = "motion_sensor"
    const val DETECTION_SCHEDULE = "detection_schedule"
    const val SLEEP_CONFIRMATION = "sleep_confirmation"
    const val PROTECTION_EXECUTION = "protection_execution"
    const val NOTIFICATION = "notification"
    const val CAMERA_EXPERIMENT = "camera_experiment"
    const val EYES = "eyes"
}

internal data class DiagnosticEventDefinition(
    val id: String,
    val category: String
)

/**
 * Canonical inventory of structured events currently emitted by production code.
 * The test suite checks uniqueness and category coverage to prevent silent drift.
 */
internal object DiagnosticEventCatalog {
    val definitions: List<DiagnosticEventDefinition> = listOf(
        DiagnosticEventDefinition(DiagnosticEventIds.FOREGROUND_MONITOR_FAILED, DiagnosticEventCategories.FOREGROUND_MONITOR),
        DiagnosticEventDefinition(DiagnosticEventIds.FOREGROUND_MONITOR_HEARTBEAT, DiagnosticEventCategories.FOREGROUND_MONITOR),
        DiagnosticEventDefinition(DiagnosticEventIds.FOREGROUND_MONITOR_STARTED, DiagnosticEventCategories.FOREGROUND_MONITOR),
        DiagnosticEventDefinition(DiagnosticEventIds.FOREGROUND_MONITOR_NOT_STARTED_SCREEN_OFF, DiagnosticEventCategories.FOREGROUND_MONITOR),
        DiagnosticEventDefinition(DiagnosticEventIds.SCREEN_TURNED_OFF, DiagnosticEventCategories.SCREEN_STATE),
        DiagnosticEventDefinition(DiagnosticEventIds.SCREEN_OFF_DETECTION_PAUSED, DiagnosticEventCategories.SCREEN_STATE),
        DiagnosticEventDefinition(DiagnosticEventIds.SCREEN_TURNED_ON, DiagnosticEventCategories.SCREEN_STATE),
        DiagnosticEventDefinition(DiagnosticEventIds.SERVICE_INSTANCE_CREATED, DiagnosticEventCategories.LIFECYCLE),
        DiagnosticEventDefinition(DiagnosticEventIds.SERVICE_START_COMMAND_RECEIVED, DiagnosticEventCategories.LIFECYCLE),
        DiagnosticEventDefinition(DiagnosticEventIds.USAGE_EVENTS_QUERY_SUMMARY, DiagnosticEventCategories.FOREGROUND_QUERY),
        DiagnosticEventDefinition(DiagnosticEventIds.USAGE_EVENTS_QUERY_RETURNED_NULL, DiagnosticEventCategories.FOREGROUND_QUERY),
        DiagnosticEventDefinition(DiagnosticEventIds.USAGE_EVENTS_QUERY_TIMED_OUT, DiagnosticEventCategories.FOREGROUND_QUERY),
        DiagnosticEventDefinition(DiagnosticEventIds.USAGE_EVENTS_QUERY_WORKER_RECOVERED, DiagnosticEventCategories.FOREGROUND_QUERY),
        DiagnosticEventDefinition(DiagnosticEventIds.USAGE_EVENTS_QUERY_STILL_RUNNING, DiagnosticEventCategories.FOREGROUND_QUERY),
        DiagnosticEventDefinition(DiagnosticEventIds.USAGE_EVENTS_QUERY_FAILED, DiagnosticEventCategories.FOREGROUND_QUERY),
        DiagnosticEventDefinition(DiagnosticEventIds.FOREGROUND_HISTORY_REPLAY_UNKNOWN, DiagnosticEventCategories.FOREGROUND_STATE),
        DiagnosticEventDefinition(DiagnosticEventIds.FOREGROUND_HISTORY_CHECKPOINT_ESTABLISHED, DiagnosticEventCategories.FOREGROUND_STATE),
        DiagnosticEventDefinition(DiagnosticEventIds.FOREGROUND_HISTORY_RECOVERED, DiagnosticEventCategories.FOREGROUND_STATE),
        DiagnosticEventDefinition(DiagnosticEventIds.SELECTED_APP_VISIBILITY_EVENT, DiagnosticEventCategories.FOREGROUND_STATE),
        DiagnosticEventDefinition(DiagnosticEventIds.SELECTED_APP_FOREGROUND_STATE_CHANGED, DiagnosticEventCategories.FOREGROUND_STATE),
        DiagnosticEventDefinition(DiagnosticEventIds.SELECTED_FOREGROUND_SNAPSHOT, DiagnosticEventCategories.FOREGROUND_STATE),
        DiagnosticEventDefinition(DiagnosticEventIds.SELECTED_APP_FOREGROUND_STATE_UNKNOWN, DiagnosticEventCategories.FOREGROUND_STATE),
        DiagnosticEventDefinition(DiagnosticEventIds.SELECTED_APP_ENTERED_VISIBLE_RANGE, DiagnosticEventCategories.FOREGROUND_STATE),
        DiagnosticEventDefinition(DiagnosticEventIds.ALL_SELECTED_APPS_LEFT_VISIBLE_RANGE, DiagnosticEventCategories.FOREGROUND_STATE),
        DiagnosticEventDefinition(DiagnosticEventIds.MOTION_SENSOR_REREGISTRATION_SKIPPED, DiagnosticEventCategories.MOTION_SENSOR),
        DiagnosticEventDefinition(DiagnosticEventIds.MOTION_SENSOR_LOOKUP_FAILED, DiagnosticEventCategories.MOTION_SENSOR),
        DiagnosticEventDefinition(DiagnosticEventIds.MOTION_SENSOR_UNAVAILABLE, DiagnosticEventCategories.MOTION_SENSOR),
        DiagnosticEventDefinition(DiagnosticEventIds.MOTION_SENSOR_REGISTRATION_FAILED, DiagnosticEventCategories.MOTION_SENSOR),
        DiagnosticEventDefinition(DiagnosticEventIds.MOTION_SENSOR_REGISTRATION_RESULT, DiagnosticEventCategories.MOTION_SENSOR),
        DiagnosticEventDefinition(DiagnosticEventIds.MOTION_SENSOR_UNREGISTRATION_SKIPPED, DiagnosticEventCategories.MOTION_SENSOR),
        DiagnosticEventDefinition(DiagnosticEventIds.MOTION_SENSOR_UNREGISTRATION_RESULT, DiagnosticEventCategories.MOTION_SENSOR),
        DiagnosticEventDefinition(DiagnosticEventIds.KEYGUARD_STILL_SHOWING, DiagnosticEventCategories.SCREEN_STATE),
        DiagnosticEventDefinition(DiagnosticEventIds.MOTION_SENSOR_SAMPLE_INVALID, DiagnosticEventCategories.MOTION_SENSOR),
        DiagnosticEventDefinition(DiagnosticEventIds.MOTION_SENSOR_FIRST_VALID_SAMPLE, DiagnosticEventCategories.MOTION_SENSOR),
        DiagnosticEventDefinition(DiagnosticEventIds.MOTION_SENSOR_SAMPLE_DIAGNOSTIC, DiagnosticEventCategories.MOTION_SENSOR),
        DiagnosticEventDefinition(DiagnosticEventIds.MOTION_DETECTED, DiagnosticEventCategories.MOTION_SENSOR),
        DiagnosticEventDefinition(DiagnosticEventIds.PHONE_BECAME_STILL, DiagnosticEventCategories.MOTION_SENSOR),
        DiagnosticEventDefinition(DiagnosticEventIds.DETECTION_SCHEDULED, DiagnosticEventCategories.DETECTION_SCHEDULE),
        DiagnosticEventDefinition(DiagnosticEventIds.DETECTION_INTERVAL_ELAPSED_SENSOR_CHECK, DiagnosticEventCategories.MOTION_SENSOR),
        DiagnosticEventDefinition(DiagnosticEventIds.MOTION_SENSOR_UNAVAILABLE_RETRY_SCHEDULED, DiagnosticEventCategories.MOTION_SENSOR),
        DiagnosticEventDefinition(DiagnosticEventIds.WAITING_FOR_FIRST_MOTION_SAMPLE, DiagnosticEventCategories.MOTION_SENSOR),
        DiagnosticEventDefinition(DiagnosticEventIds.MOTION_SENSOR_SAMPLE_INVALID_RETRY_SCHEDULED, DiagnosticEventCategories.MOTION_SENSOR),
        DiagnosticEventDefinition(DiagnosticEventIds.SLEEP_CONFIRMATION_OVERLAY_PERMISSION_MISSING, DiagnosticEventCategories.SLEEP_CONFIRMATION),
        DiagnosticEventDefinition(DiagnosticEventIds.SLEEP_CONFIRMATION_OVERLAY_FAILED, DiagnosticEventCategories.SLEEP_CONFIRMATION),
        DiagnosticEventDefinition(DiagnosticEventIds.SLEEP_CONFIRMATION_OVERLAY_RETRY_SCHEDULED, DiagnosticEventCategories.SLEEP_CONFIRMATION),
        DiagnosticEventDefinition(DiagnosticEventIds.SLEEP_CONFIRMATION_OVERLAY_WAITING, DiagnosticEventCategories.SLEEP_CONFIRMATION),
        DiagnosticEventDefinition(DiagnosticEventIds.SLEEP_CONFIRMATION_OVERLAY_SHOWN, DiagnosticEventCategories.SLEEP_CONFIRMATION),
        DiagnosticEventDefinition(DiagnosticEventIds.SLEEP_CONFIRMATION_DUPLICATE_IGNORED, DiagnosticEventCategories.PROTECTION_EXECUTION),
        DiagnosticEventDefinition(DiagnosticEventIds.SLEEP_CONFIRMED, DiagnosticEventCategories.PROTECTION_EXECUTION),
        DiagnosticEventDefinition(DiagnosticEventIds.SLEEP_CONFIRMATION_IGNORED_EXECUTION_FINISHING, DiagnosticEventCategories.PROTECTION_EXECUTION),
        DiagnosticEventDefinition(DiagnosticEventIds.MEDIA_PAUSE_ATTEMPT_FAILED, DiagnosticEventCategories.PROTECTION_EXECUTION),
        DiagnosticEventDefinition(DiagnosticEventIds.PROTECTION_EXECUTION_CANCELLED_BEFORE_MEDIA_PAUSE, DiagnosticEventCategories.PROTECTION_EXECUTION),
        DiagnosticEventDefinition(DiagnosticEventIds.PROTECTION_EXECUTION_STARTED, DiagnosticEventCategories.PROTECTION_EXECUTION),
        DiagnosticEventDefinition(DiagnosticEventIds.HOME_HANDLER_RESOLVED, DiagnosticEventCategories.PROTECTION_EXECUTION),
        DiagnosticEventDefinition(DiagnosticEventIds.HOME_LAUNCH_CANCELLED_BEFORE_REQUEST, DiagnosticEventCategories.PROTECTION_EXECUTION),
        DiagnosticEventDefinition(DiagnosticEventIds.HOME_LAUNCH_REQUESTED, DiagnosticEventCategories.PROTECTION_EXECUTION),
        DiagnosticEventDefinition(DiagnosticEventIds.HOME_CONFIRMATION_CHECK, DiagnosticEventCategories.PROTECTION_EXECUTION),
        DiagnosticEventDefinition(DiagnosticEventIds.HOME_LAUNCH_FAILED, DiagnosticEventCategories.PROTECTION_EXECUTION),
        DiagnosticEventDefinition(DiagnosticEventIds.HOME_NOT_CONFIRMED_LOCK_CHECK_CONTINUES, DiagnosticEventCategories.PROTECTION_EXECUTION),
        DiagnosticEventDefinition(DiagnosticEventIds.HOME_CONFIRMED, DiagnosticEventCategories.PROTECTION_EXECUTION),
        DiagnosticEventDefinition(DiagnosticEventIds.DEVICE_LOCK_CANCELLED_BEFORE_REQUEST, DiagnosticEventCategories.PROTECTION_EXECUTION),
        DiagnosticEventDefinition(DiagnosticEventIds.DEVICE_LOCK_NOT_REQUESTED, DiagnosticEventCategories.PROTECTION_EXECUTION),
        DiagnosticEventDefinition(DiagnosticEventIds.DEVICE_LOCK_REQUESTED, DiagnosticEventCategories.PROTECTION_EXECUTION),
        DiagnosticEventDefinition(DiagnosticEventIds.DEVICE_LOCK_FAILED, DiagnosticEventCategories.PROTECTION_EXECUTION),
        DiagnosticEventDefinition(DiagnosticEventIds.MEDIA_PAUSE_KEY_DISPATCHED, DiagnosticEventCategories.PROTECTION_EXECUTION),
        DiagnosticEventDefinition(DiagnosticEventIds.MEDIA_PAUSE_DISPATCH_FAILED, DiagnosticEventCategories.PROTECTION_EXECUTION),
        DiagnosticEventDefinition(DiagnosticEventIds.MOTION_SENSOR_ACCURACY_CHANGED, DiagnosticEventCategories.MOTION_SENSOR),
        DiagnosticEventDefinition(DiagnosticEventIds.SERVICE_INSTANCE_DESTROYED, DiagnosticEventCategories.LIFECYCLE),
        DiagnosticEventDefinition(DiagnosticEventIds.BOOT_BROADCAST_RECEIVED, DiagnosticEventCategories.LIFECYCLE),
        DiagnosticEventDefinition(DiagnosticEventIds.BOOT_RESTORE_REQUESTED, DiagnosticEventCategories.LIFECYCLE),
        DiagnosticEventDefinition(DiagnosticEventIds.BOOT_RESTORE_FAILED, DiagnosticEventCategories.LIFECYCLE),
        DiagnosticEventDefinition(DiagnosticEventIds.POST_SLEEP_FOREGROUND_WAIT_RELEASED, DiagnosticEventCategories.DETECTION_SCHEDULE),
        DiagnosticEventDefinition(DiagnosticEventIds.EXPERIMENT_CAMERA_TASK_CANCELLED, DiagnosticEventCategories.CAMERA_EXPERIMENT),
        DiagnosticEventDefinition(DiagnosticEventIds.EXPERIMENT_CAMERA_WINDOW_FAILED_RETRY, DiagnosticEventCategories.CAMERA_EXPERIMENT),
        DiagnosticEventDefinition(DiagnosticEventIds.EXPERIMENT_CAMERA_RECOGNITION_STOPPED, DiagnosticEventCategories.CAMERA_EXPERIMENT),
        DiagnosticEventDefinition(DiagnosticEventIds.EXPERIMENT_CAMERA_OPERATION_FAILED, DiagnosticEventCategories.CAMERA_EXPERIMENT),
        DiagnosticEventDefinition(DiagnosticEventIds.CAMERA_WINDOW_OPENING, DiagnosticEventCategories.CAMERA_EXPERIMENT),
        DiagnosticEventDefinition(DiagnosticEventIds.CAMERA_PERMISSION_CONFIRMED, DiagnosticEventCategories.CAMERA_EXPERIMENT),
        DiagnosticEventDefinition(DiagnosticEventIds.CAMERA_PROVIDER_WAITING, DiagnosticEventCategories.CAMERA_EXPERIMENT),
        DiagnosticEventDefinition(DiagnosticEventIds.CAMERA_PROVIDER_READY, DiagnosticEventCategories.CAMERA_EXPERIMENT),
        DiagnosticEventDefinition(DiagnosticEventIds.CAMERA_BINDING_FRONT_CAMERA, DiagnosticEventCategories.CAMERA_EXPERIMENT),
        DiagnosticEventDefinition(DiagnosticEventIds.CAMERA_STARTUP_TIMING, DiagnosticEventCategories.CAMERA_EXPERIMENT),
        DiagnosticEventDefinition(DiagnosticEventIds.CAMERA_ANALYSIS_ENDED, DiagnosticEventCategories.CAMERA_EXPERIMENT),
        DiagnosticEventDefinition(DiagnosticEventIds.EXPERIMENT_CAMERA_SESSION_ENDED, DiagnosticEventCategories.CAMERA_EXPERIMENT),
        DiagnosticEventDefinition(DiagnosticEventIds.CAMERA_WINDOW_CANCELLED, DiagnosticEventCategories.CAMERA_EXPERIMENT),
        DiagnosticEventDefinition(DiagnosticEventIds.CAMERA_ORIENTATION_RESET_REOPENED, DiagnosticEventCategories.CAMERA_EXPERIMENT),
        DiagnosticEventDefinition(DiagnosticEventIds.CAMERA_ROTATION_UPDATED, DiagnosticEventCategories.CAMERA_EXPERIMENT),
        DiagnosticEventDefinition(DiagnosticEventIds.CAMERA_DISPLAY_ROTATION_UPDATE_SKIPPED, DiagnosticEventCategories.CAMERA_EXPERIMENT),
        DiagnosticEventDefinition(DiagnosticEventIds.CAMERA_PHYSICAL_ORIENTATION_LISTENER_ENABLED, DiagnosticEventCategories.CAMERA_EXPERIMENT),
        DiagnosticEventDefinition(DiagnosticEventIds.CAMERA_PHYSICAL_ORIENTATION_LISTENER_UNAVAILABLE, DiagnosticEventCategories.CAMERA_EXPERIMENT),
        DiagnosticEventDefinition(DiagnosticEventIds.CAMERA_WINDOW_INVALIDATED_ORIENTATION_RESET, DiagnosticEventCategories.CAMERA_EXPERIMENT),
        DiagnosticEventDefinition(DiagnosticEventIds.CAMERA_PHYSICAL_ORIENTATION_UPDATE_SKIPPED, DiagnosticEventCategories.CAMERA_EXPERIMENT),
        DiagnosticEventDefinition(DiagnosticEventIds.CAMERA_EXPERIMENT_BOUND, DiagnosticEventCategories.CAMERA_EXPERIMENT),
        DiagnosticEventDefinition(DiagnosticEventIds.CAMERA_MLKIT_DETECTOR_CONFIG, DiagnosticEventCategories.CAMERA_EXPERIMENT),
        DiagnosticEventDefinition(DiagnosticEventIds.CAMERA_EXPOSURE_WINDOW_SUMMARY, DiagnosticEventCategories.CAMERA_EXPERIMENT),
        DiagnosticEventDefinition(DiagnosticEventIds.CAMERA_EXPOSURE_DIAGNOSTIC, DiagnosticEventCategories.CAMERA_EXPERIMENT),
        DiagnosticEventDefinition(DiagnosticEventIds.CAMERA_ANALYZER_STALE_CALLBACK, DiagnosticEventCategories.CAMERA_EXPERIMENT),
        DiagnosticEventDefinition(DiagnosticEventIds.CAMERA_ANALYZER_FRAME_DROPPED, DiagnosticEventCategories.CAMERA_EXPERIMENT),
        DiagnosticEventDefinition(DiagnosticEventIds.CAMERA_ANALYZER_FRAME_REJECTED, DiagnosticEventCategories.CAMERA_EXPERIMENT),
        DiagnosticEventDefinition(DiagnosticEventIds.CAMERA_INPUT_DIAGNOSTIC, DiagnosticEventCategories.CAMERA_EXPERIMENT),
        DiagnosticEventDefinition(DiagnosticEventIds.CAMERA_INPUT_IMAGE_NULL, DiagnosticEventCategories.CAMERA_EXPERIMENT),
        DiagnosticEventDefinition(DiagnosticEventIds.CAMERA_FRAME_ENHANCEMENT, DiagnosticEventCategories.CAMERA_EXPERIMENT),
        DiagnosticEventDefinition(DiagnosticEventIds.MLKIT_FACE_RESULT, DiagnosticEventCategories.CAMERA_EXPERIMENT),
        DiagnosticEventDefinition(DiagnosticEventIds.CAMERA_FACE_BOX, DiagnosticEventCategories.EYES),
        DiagnosticEventDefinition(DiagnosticEventIds.CAMERA_UNKNOWN_EYE_CAUSE, DiagnosticEventCategories.EYES),
        DiagnosticEventDefinition(DiagnosticEventIds.CAMERA_EYE_FRAME_DIAGNOSTIC, DiagnosticEventCategories.EYES),
        DiagnosticEventDefinition(DiagnosticEventIds.CAMERA_EYE_DECISION_EVIDENCE, DiagnosticEventCategories.EYES),
        DiagnosticEventDefinition(DiagnosticEventIds.SELECTED_APP_REENTERED_DURING_PROTECTION_EXECUTION, DiagnosticEventCategories.PROTECTION_EXECUTION),
        DiagnosticEventDefinition(DiagnosticEventIds.WAITING_FOR_FULL_DETECTION_INTERVAL, DiagnosticEventCategories.DETECTION_SCHEDULE),
        DiagnosticEventDefinition(DiagnosticEventIds.AWAKE_CONFIRMED_BY_USER, DiagnosticEventCategories.PROTECTION_EXECUTION),
        DiagnosticEventDefinition(DiagnosticEventIds.NOTIFICATION_REFRESH_REQUESTED, DiagnosticEventCategories.NOTIFICATION),
        DiagnosticEventDefinition(DiagnosticEventIds.NOTIFICATION_UPDATE_SUBMITTED, DiagnosticEventCategories.NOTIFICATION),
        DiagnosticEventDefinition(DiagnosticEventIds.NOTIFICATION_UPDATE_FAILED, DiagnosticEventCategories.NOTIFICATION),
        DiagnosticEventDefinition(DiagnosticEventIds.NOTIFICATION_CHANNEL_CREATED, DiagnosticEventCategories.NOTIFICATION),
        DiagnosticEventDefinition(DiagnosticEventIds.NOTIFICATION_OBJECT_BUILT, DiagnosticEventCategories.NOTIFICATION),
        DiagnosticEventDefinition(DiagnosticEventIds.NOTIFICATION_MANAGER_RETURNED, DiagnosticEventCategories.NOTIFICATION),
        DiagnosticEventDefinition(DiagnosticEventIds.MAIN_ACTIVITY_OPERATION_FAILED, DiagnosticEventCategories.LIFECYCLE),
        DiagnosticEventDefinition(DiagnosticEventIds.MAIN_ACTIVITY_STATE_SNAPSHOT, DiagnosticEventCategories.LIFECYCLE),
        DiagnosticEventDefinition(DiagnosticEventIds.SERVICE_OPERATION_FAILED, DiagnosticEventCategories.LIFECYCLE),
        DiagnosticEventDefinition(DiagnosticEventIds.SERVICE_INSTANCE_PREVIOUS_RECORD_FOUND, DiagnosticEventCategories.LIFECYCLE),
        DiagnosticEventDefinition(DiagnosticEventIds.SERVICE_START_REJECTED_PROTECTION_DISABLED, DiagnosticEventCategories.LIFECYCLE),
        DiagnosticEventDefinition(DiagnosticEventIds.FOREGROUND_MONITOR_STOP_REQUESTED, DiagnosticEventCategories.FOREGROUND_MONITOR),
        DiagnosticEventDefinition(DiagnosticEventIds.POST_SLEEP_DETECTION_PAUSED_AWAITING_REENTRY, DiagnosticEventCategories.DETECTION_SCHEDULE),
        DiagnosticEventDefinition(DiagnosticEventIds.SERVICE_FOREGROUND_PROMOTION_FAILED, DiagnosticEventCategories.LIFECYCLE),
        DiagnosticEventDefinition(DiagnosticEventIds.RECOVERY_NOTICE_REQUESTED, DiagnosticEventCategories.NOTIFICATION),
        DiagnosticEventDefinition(DiagnosticEventIds.RECOVERY_NOTICE_SUBMITTED, DiagnosticEventCategories.NOTIFICATION),
        DiagnosticEventDefinition(DiagnosticEventIds.RECOVERY_NOTICE_FAILED, DiagnosticEventCategories.NOTIFICATION),
        DiagnosticEventDefinition(DiagnosticEventIds.SERVICE_TASK_REMOVED, DiagnosticEventCategories.LIFECYCLE),
        DiagnosticEventDefinition(DiagnosticEventIds.SERVICE_TASK_REMOVAL_RECOVERY_REQUESTED, DiagnosticEventCategories.LIFECYCLE),
        DiagnosticEventDefinition(DiagnosticEventIds.SERVICE_TASK_REMOVAL_RECOVERY_FAILED, DiagnosticEventCategories.LIFECYCLE),
        DiagnosticEventDefinition(DiagnosticEventIds.SERVICE_BOUND, DiagnosticEventCategories.LIFECYCLE),
        DiagnosticEventDefinition(DiagnosticEventIds.SERVICE_UNBOUND, DiagnosticEventCategories.LIFECYCLE),
        DiagnosticEventDefinition(DiagnosticEventIds.SERVICE_START_RECOVERY_REQUEST_REISSUED, DiagnosticEventCategories.LIFECYCLE),
        DiagnosticEventDefinition(DiagnosticEventIds.SERVICE_START_RECOVERY_REQUEST_FAILED, DiagnosticEventCategories.LIFECYCLE),
        DiagnosticEventDefinition(DiagnosticEventIds.SERVICE_START_COMMAND_COMPLETED, DiagnosticEventCategories.LIFECYCLE),
        DiagnosticEventDefinition(DiagnosticEventIds.FOREGROUND_MONITOR_RECONCILIATION, DiagnosticEventCategories.FOREGROUND_MONITOR),
        DiagnosticEventDefinition(DiagnosticEventIds.SELECTED_APP_CONFIGURATION_READ_FAILED, DiagnosticEventCategories.FOREGROUND_STATE),
        DiagnosticEventDefinition(DiagnosticEventIds.USAGE_EVENTS_CLOCK_ROLLBACK, DiagnosticEventCategories.FOREGROUND_QUERY),
        DiagnosticEventDefinition(DiagnosticEventIds.USAGE_EVENTS_DUPLICATE_SKIPPED, DiagnosticEventCategories.FOREGROUND_QUERY),
        DiagnosticEventDefinition(DiagnosticEventIds.PROTECTION_EXECUTION_UNHANDLED_FAILURE, DiagnosticEventCategories.PROTECTION_EXECUTION)
    )

    val byId: Map<String, DiagnosticEventDefinition> = definitions.associateBy { it.id }
}
