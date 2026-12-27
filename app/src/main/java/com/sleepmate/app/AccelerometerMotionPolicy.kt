package com.sleepmate.app

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Gravity-vector baseline for one accelerometer registration round.
 *
 * Keeping the first valid vector as the reference detects device rotation:
 * gravity magnitude stays almost constant during a slow tilt, but its axes change.
 */
internal data class AccelerometerReference(
    val x: Float,
    val y: Float,
    val z: Float
)

internal fun isAccelerometerMotion(
    magnitude: Float,
    x: Float,
    y: Float,
    z: Float,
    reference: AccelerometerReference?,
    gravityMagnitude: Float,
    magnitudeThreshold: Float,
    orientationDeltaThreshold: Float
): Boolean {
    // The first valid sample only establishes this registration round's baseline.
    // It may arrive while the sensor is settling, so its absolute magnitude is
    // not evidence of user movement. Later samples use the existing thresholds.
    if (reference == null) return false
    if (abs(magnitude - gravityMagnitude) > magnitudeThreshold) return true

    val dx = x - reference.x
    val dy = y - reference.y
    val dz = z - reference.z
    val vectorDelta = sqrt(dx * dx + dy * dy + dz * dz)
    return vectorDelta > orientationDeltaThreshold
}
