package com.evmotor.app.physics

import com.evmotor.app.model.EngineProfile
import com.evmotor.app.model.EngineState
import com.evmotor.app.model.ShifterPosition
import com.evmotor.app.model.VehicleTelemetry
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Translates raw EV telemetry (speed, accelerator pedal, brake, shifter) into realistic
 * multi-gear ICE engine dynamics: virtual gears, clutch slip, shift cuts, rev-match blips,
 * turbo boost spool, and overrun exhaust pops.
 */
class VirtualEnginePhysics(
    initialProfile: EngineProfile = EngineProfile.V8_MUSCLE
) {
    private var profile: EngineProfile = initialProfile

    private var smoothedSpeedKmh: Float = 0f
    private var smoothedThrottle: Float = 0f
    private var smoothedBrake: Float = 0f
    private var currentRpm: Float = initialProfile.idleRpm
    private var currentGear: Int = 1
    private var manualMode: Boolean = false

    private var shiftCooldownSec: Float = 0f
    private var shiftCutTimerSec: Float = 0f
    private var revMatchTimerSec: Float = 0f
    private var turboBoost: Float = 0f
    private var popTrigger: Float = 0f
    private var prevThrottleForPop: Float = 0f
    private var limiterPhaseSec: Float = 0f

    fun setProfile(newProfile: EngineProfile) {
        if (profile.id == newProfile.id) return
        profile = newProfile
        currentGear = currentGear.coerceIn(1, newProfile.gearRatios.size)
        currentRpm = currentRpm.coerceIn(newProfile.idleRpm, newProfile.redlineRpm)
    }

    fun getProfile(): EngineProfile = profile

    fun setManualMode(enabled: Boolean) {
        manualMode = enabled
    }

    fun isManualMode(): Boolean = manualMode

    fun shiftUp() {
        val maxGear = profile.gearRatios.size
        if (currentGear < maxGear) {
            currentGear++
            if (smoothedThrottle > 25f) {
                shiftCutTimerSec = SHIFT_CUT_DURATION_SEC
            }
            shiftCooldownSec = MANUAL_SHIFT_COOLDOWN_SEC
        }
    }

    fun shiftDown() {
        if (currentGear > 1) {
            val candidateGear = currentGear - 1
            val candidateRpm = wheelDrivenRpm(smoothedSpeedKmh, candidateGear)
            // Protect against money-shifting well above redline
            if (candidateRpm <= profile.redlineRpm * 1.04f) {
                currentGear = candidateGear
                revMatchTimerSec = REV_MATCH_DURATION_SEC
                shiftCooldownSec = MANUAL_SHIFT_COOLDOWN_SEC
            }
        }
    }

    fun reset() {
        smoothedSpeedKmh = 0f
        smoothedThrottle = 0f
        smoothedBrake = 0f
        currentRpm = profile.idleRpm
        currentGear = 1
        shiftCooldownSec = 0f
        shiftCutTimerSec = 0f
        revMatchTimerSec = 0f
        turboBoost = 0f
        popTrigger = 0f
        prevThrottleForPop = 0f
        limiterPhaseSec = 0f
    }

    fun step(telemetry: VehicleTelemetry, dtSec: Float): EngineState {
        val dt = dtSec.coerceIn(0.001f, 0.1f)

        // Smooth inputs: fast throttle attack for instant pedal response, gentle release
        val speedAlpha = 1f - expDecay(dt, 14f)
        val throttleRate = if (telemetry.throttlePercent >= smoothedThrottle) 24f else 14f
        val throttleAlpha = 1f - expDecay(dt, throttleRate)
        val brakeAlpha = 1f - expDecay(dt, 16f)

        smoothedSpeedKmh += (telemetry.speedKmh.coerceIn(0f, 240f) - smoothedSpeedKmh) * speedAlpha
        smoothedThrottle += (telemetry.throttlePercent.coerceIn(0f, 100f) - smoothedThrottle) * throttleAlpha
        smoothedBrake += (telemetry.brakePercent.coerceIn(0f, 100f) - smoothedBrake) * brakeAlpha

        val throttleNorm = smoothedThrottle / 100f
        shiftCooldownSec = max(0f, shiftCooldownSec - dt)
        shiftCutTimerSec = max(0f, shiftCutTimerSec - dt)
        revMatchTimerSec = max(0f, revMatchTimerSec - dt)
        popTrigger = max(0f, popTrigger - dt * 5.5f)

        // Detect sudden lift-off at higher RPM for exhaust pops / overrun burbles
        val throttleDrop = prevThrottleForPop - smoothedThrottle
        if (throttleDrop > 18f &&
            currentRpm > profile.idleRpm + (profile.redlineRpm - profile.idleRpm) * 0.35f &&
            profile.exhaustPopIntensity > 0.05f
        ) {
            popTrigger = min(1f, popTrigger + profile.exhaustPopIntensity * 0.85f)
        }
        prevThrottleForPop = smoothedThrottle

        val targetRpm: Float = when (telemetry.shifter) {
            ShifterPosition.PARK, ShifterPosition.NEUTRAL -> {
                currentGear = 1
                val revTarget = profile.idleRpm + throttleNorm * (profile.redlineRpm * 0.96f - profile.idleRpm)
                revTarget
            }

            ShifterPosition.REVERSE -> {
                currentGear = 1
                val reverseRpm = smoothedSpeedKmh * 3.4f * profile.finalDrive * WHEEL_RPM_FACTOR
                val launchSlip = profile.idleRpm + throttleNorm * 1100f
                max(launchSlip, reverseRpm).coerceAtMost(profile.redlineRpm * 0.65f)
            }

            ShifterPosition.DRIVE, ShifterPosition.ECO, ShifterPosition.UNKNOWN -> {
                updateAutomaticShifting(throttleNorm)

                val wheelRpm = wheelDrivenRpm(smoothedSpeedKmh, currentGear)
                // Low-speed virtual torque converter / clutch slip so takeoff isn't silent
                val stallRpm = profile.idleRpm + throttleNorm * 1650f
                val clutchLockFactor = ((smoothedSpeedKmh - 2f) / 14f).coerceIn(0f, 1f)
                var baseRpm = stallRpm * (1f - clutchLockFactor) + max(profile.idleRpm, wheelRpm) * clutchLockFactor

                if (revMatchTimerSec > 0f) {
                    val blipProgress = revMatchTimerSec / REV_MATCH_DURATION_SEC
                    baseRpm += blipProgress * (650f + throttleNorm * 450f)
                }
                baseRpm
            }
        }

        // Apply flywheel inertia (faster rise under throttle, realistic coast-down decay)
        val isFreeRevving = telemetry.shifter == ShifterPosition.PARK || telemetry.shifter == ShifterPosition.NEUTRAL
        val rpmRate = when {
            isFreeRevving && targetRpm > currentRpm -> 11f
            isFreeRevving -> 4.2f
            targetRpm > currentRpm -> 18f
            else -> 12f
        }
        val rpmAlpha = 1f - expDecay(dt, rpmRate)
        currentRpm += (targetRpm - currentRpm) * rpmAlpha

        // Soft rev-limiter bounce at redline
        if (currentRpm >= profile.redlineRpm * 0.985f) {
            limiterPhaseSec += dt
            val bounce = if ((limiterPhaseSec * 24f).toInt() % 2 == 0) 0f else -240f
            currentRpm = min(profile.redlineRpm, currentRpm + bounce)
        } else {
            limiterPhaseSec = 0f
        }
        currentRpm = currentRpm.coerceIn(profile.idleRpm * 0.92f, profile.redlineRpm)

        // Turbo boost spool model
        val rpmRatio = ((currentRpm - profile.idleRpm) / (profile.redlineRpm - profile.idleRpm)).coerceIn(0f, 1f)
        val targetBoost = if (profile.hasTurbo && shiftCutTimerSec <= 0f) {
            (throttleNorm * 0.85f + rpmRatio * 0.35f - 0.15f).coerceIn(0f, 1f) * throttleNorm
        } else {
            0f
        }
        val boostRate = if (targetBoost > turboBoost) 5.5f else 11f
        turboBoost += (targetBoost - turboBoost) * (1f - expDecay(dt, boostRate))

        // Engine load combines pedal position + high-RPM breathing + overrun braking resistance
        val overrunLoad = if (throttleNorm < 0.05f && smoothedSpeedKmh > 12f) {
            (0.18f + (smoothedBrake / 100f) * 0.15f) * rpmRatio
        } else {
            0f
        }
        val computedLoad = max(throttleNorm * (0.35f + 0.65f * (0.4f + 0.6f * rpmRatio)), overrunLoad)
            .coerceIn(0f, 1f)

        return EngineState(
            rpm = currentRpm,
            gear = currentGear,
            load = computedLoad,
            speedKmh = smoothedSpeedKmh,
            throttlePercent = smoothedThrottle,
            brakePercent = smoothedBrake,
            shifter = telemetry.shifter,
            isShiftCut = shiftCutTimerSec > 0f,
            isRevMatching = revMatchTimerSec > 0f,
            turboBoost = turboBoost,
            popTrigger = popTrigger,
            manualMode = manualMode
        )
    }

    private fun updateAutomaticShifting(throttleNorm: Float) {
        if (manualMode || shiftCooldownSec > 0f) return

        val maxGear = profile.gearRatios.size
        val wheelRpm = wheelDrivenRpm(smoothedSpeedKmh, currentGear)

        // Dynamic shift point: shifts early at light pedal, near redline at WOT
        val dynamicUpshiftRpm = profile.shiftUpRpmLight +
            (profile.shiftUpRpmHard - profile.shiftUpRpmLight) * throttleNorm

        if (currentGear < maxGear && wheelRpm >= dynamicUpshiftRpm && smoothedSpeedKmh > 10f) {
            currentGear++
            if (throttleNorm > 0.25f) {
                shiftCutTimerSec = SHIFT_CUT_DURATION_SEC
            }
            shiftCooldownSec = AUTO_SHIFT_COOLDOWN_SEC
            return
        }

        // Kickdown under heavy throttle OR natural downshift when slowing down
        if (currentGear > 1) {
            val lowerGearRpm = wheelDrivenRpm(smoothedSpeedKmh, currentGear - 1)
            val kickdownRpmLimit = profile.shiftUpRpmHard * 0.82f
            val shouldKickdown = throttleNorm > 0.78f && lowerGearRpm < kickdownRpmLimit && wheelRpm < profile.shiftDownRpm * 1.55f
            val shouldCoastDownshift = wheelRpm < profile.shiftDownRpm && smoothedSpeedKmh > 4f
            val shouldBrakeDownshift = smoothedBrake > 25f && wheelRpm < profile.shiftDownRpm * 1.25f && lowerGearRpm < profile.redlineRpm * 0.85f

            if ((shouldKickdown || shouldCoastDownshift || shouldBrakeDownshift) && lowerGearRpm < profile.redlineRpm * 0.92f) {
                currentGear--
                revMatchTimerSec = REV_MATCH_DURATION_SEC
                shiftCooldownSec = AUTO_SHIFT_COOLDOWN_SEC
            }
        }
    }

    private fun wheelDrivenRpm(speedKmh: Float, gear: Int): Float {
        val ratio = profile.gearRatios[(gear - 1).coerceIn(0, profile.gearRatios.lastIndex)]
        return speedKmh * ratio * profile.finalDrive * WHEEL_RPM_FACTOR
    }

    private fun expDecay(dt: Float, rate: Float): Float {
        return kotlin.math.exp((-rate * dt).toDouble()).toFloat()
    }

    companion object {
        // Calibrated so ~1st gear (3.15 * 3.45) hits ~6500 RPM around 55 km/h
        private const val WHEEL_RPM_FACTOR = 10.8f
        private const val SHIFT_CUT_DURATION_SEC = 0.095f
        private const val REV_MATCH_DURATION_SEC = 0.14f
        private const val AUTO_SHIFT_COOLDOWN_SEC = 0.45f
        private const val MANUAL_SHIFT_COOLDOWN_SEC = 0.18f
    }
}
