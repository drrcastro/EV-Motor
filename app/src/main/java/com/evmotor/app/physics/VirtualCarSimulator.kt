package com.evmotor.app.physics

import com.evmotor.app.model.ShifterPosition
import com.evmotor.app.model.VehicleTelemetry
import kotlin.math.max

/**
 * Lightweight Nissan Leaf ZE1 longitudinal dynamics model for testing the app at home
 * without connecting to the OBD2 adapter.
 */
class VirtualCarSimulator {
    var throttleInput: Float = 0f
    var brakeInput: Float = 0f
    var shifter: ShifterPosition = ShifterPosition.DRIVE

    private var speedKmh: Float = 0f

    fun reset() {
        throttleInput = 0f
        brakeInput = 0f
        speedKmh = 0f
    }

    fun step(dtSec: Float, nowMs: Long): VehicleTelemetry {
        val dt = dtSec.coerceIn(0.001f, 0.1f)
        val throttle = throttleInput.coerceIn(0f, 100f)
        val brake = brakeInput.coerceIn(0f, 100f)

        when (shifter) {
            ShifterPosition.PARK -> {
                speedKmh = 0f
            }

            ShifterPosition.NEUTRAL -> {
                val drag = 0.6f + 0.0008f * speedKmh * speedKmh
                val braking = (brake / 100f) * 38f
                speedKmh = max(0f, speedKmh - (drag + braking) * dt)
            }

            ShifterPosition.REVERSE -> {
                val accel = (throttle / 100f) * 12f
                val drag = 1.2f + 0.004f * speedKmh * speedKmh
                val braking = (brake / 100f) * 35f
                speedKmh = (speedKmh + (accel - drag - braking) * dt).coerceIn(0f, 35f)
            }

            ShifterPosition.DRIVE, ShifterPosition.ECO, ShifterPosition.UNKNOWN -> {
                // Leaf ZE1-like brisk low-end torque tapering at higher highway speed
                val powerScale = if (shifter == ShifterPosition.ECO) 0.72f else 1.0f
                val speedTaper = (1f - (speedKmh / 195f)).coerceIn(0.25f, 1f)
                val accel = (throttle / 100f) * 20.5f * powerScale * speedTaper
                // Regen + aero + rolling resistance
                val regen = if (throttle < 2f && speedKmh > 1f) {
                    if (shifter == ShifterPosition.ECO) 4.8f else 2.2f
                } else {
                    0f
                }
                val aeroAndRolling = 0.75f + 0.00095f * speedKmh * speedKmh
                val braking = (brake / 100f) * 42f
                speedKmh = (speedKmh + (accel - regen - aeroAndRolling - braking) * dt).coerceIn(0f, 165f)
            }
        }

        return VehicleTelemetry(
            speedKmh = speedKmh,
            throttlePercent = throttle,
            brakePercent = brake,
            shifter = shifter,
            timestampMs = nowMs
        )
    }
}
