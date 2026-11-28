package com.evmotor.app.physics

import com.evmotor.app.model.EngineProfile
import com.evmotor.app.model.EngineState
import com.evmotor.app.model.ExhaustMode
import com.evmotor.app.model.ShifterPosition
import com.evmotor.app.model.VehicleTelemetry
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Translates raw EV telemetry (speed, accelerator pedal, brake, shifter) into realistic
 * multi-gear ICE engine dynamics: virtual gears, starter crank & cold-start flare,
 * organic idle lope, shift cuts, rev-match blips, turbo boost, and exhaust mode tuning.
 */
class VirtualEnginePhysics(
    initialProfile: EngineProfile = EngineProfile.V8_MUSCLE
) {
    private var profile: EngineProfile = initialProfile
    private var exhaustMode: ExhaustMode = ExhaustMode.SPORT

    private var smoothedSpeedKmh: Float = 0f
    private var smoothedThrottle: Float = 0f
    private var smoothedBrake: Float = 0f
    private var currentRpm: Float = initialProfile.idleRpm
    private var currentGear: Int = 1
    private var manualMode: Boolean = false

    private var shiftCooldownSec: Float = 0f
    private var shiftCutTimerSec: Float = 0f
    private var revMatchTimerSec: Float = 0f
    private var startCrankTimerSec: Float = 0f
    private var coldStartFlareTimerSec: Float = 0f
    private var lopePhaseSec: Float = 0f
    private var turboBoost: Float = 0f
    private var popTrigger: Float = 0f
    private var prevThrottleForPop: Float = 0f
    private var limiterPhaseSec: Float = 0f

    fun setProfile(newProfile: EngineProfile) {
        if (profile.id == newProfile.id) return
        profile = newProfile
        currentGear = currentGear.coerceIn(1, newProfile.gearRatios.size)
        currentRpm = currentRpm.coerceIn(newProfile.idleRpm, newProfile.maxRpm)
    }

    fun getProfile(): EngineProfile = profile

    fun setExhaustMode(mode: ExhaustMode) {
        exhaustMode = mode
    }

    fun getExhaustMode(): ExhaustMode = exhaustMode

    fun triggerEngineStart() {
        startCrankTimerSec = START_CRANK_DURATION_SEC
        coldStartFlareTimerSec = COLD_START_FLARE_DURATION_SEC
        currentRpm = (profile.idleRpm * 0.42f).coerceAtLeast(320f)
    }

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
            if (candidateRpm <= profile.maxRpm * 1.02f) {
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
        startCrankTimerSec = 0f
        coldStartFlareTimerSec = 0f
        lopePhaseSec = 0f
        turboBoost = 0f
        popTrigger = 0f
        prevThrottleForPop = 0f
        limiterPhaseSec = 0f
    }

    fun step(telemetry: VehicleTelemetry, dtSec: Float): EngineState {
        val dt = dtSec.coerceIn(0.001f, 0.1f)

        val speedAlpha = 1f - expDecay(dt, 14f)
        val throttleRate = if (telemetry.throttlePercent >= smoothedThrottle) 26f else 15f
        val throttleAlpha = 1f - expDecay(dt, throttleRate)
        val brakeAlpha = 1f - expDecay(dt, 16f)

        smoothedSpeedKmh += (telemetry.speedKmh.coerceIn(0f, 240f) - smoothedSpeedKmh) * speedAlpha
        smoothedThrottle += (telemetry.throttlePercent.coerceIn(0f, 100f) - smoothedThrottle) * throttleAlpha
        smoothedBrake += (telemetry.brakePercent.coerceIn(0f, 100f) - smoothedBrake) * brakeAlpha

        val throttleNorm = smoothedThrottle / 100f
        shiftCooldownSec = max(0f, shiftCooldownSec - dt)
        shiftCutTimerSec = max(0f, shiftCutTimerSec - dt)
        revMatchTimerSec = max(0f, revMatchTimerSec - dt)
        lopePhaseSec += dt
        popTrigger = max(0f, popTrigger - dt * 5.5f)

        // Starter crank & cold-start flare state machine
        var crankProgress = 0f
        var flareRpmOffset = 0f
        var flareLoadOffset = 0f
        if (startCrankTimerSec > 0f) {
            startCrankTimerSec = max(0f, startCrankTimerSec - dt)
            crankProgress = (startCrankTimerSec / START_CRANK_DURATION_SEC).coerceIn(0f, 1f)
        } else if (coldStartFlareTimerSec > 0f) {
            coldStartFlareTimerSec = max(0f, coldStartFlareTimerSec - dt)
            val flareNorm = (coldStartFlareTimerSec / COLD_START_FLARE_DURATION_SEC).coerceIn(0f, 1f)
            flareRpmOffset = 1300f * flareNorm * flareNorm
            flareLoadOffset = 0.55f * flareNorm
        }

        // Mode-dependent overrun pops/bangs
        val popRpmThreshold = when (exhaustMode) {
            ExhaustMode.NORMAL -> Float.MAX_VALUE
            ExhaustMode.SPORT -> profile.idleRpm + (profile.maxRpm - profile.idleRpm) * 0.30f
            ExhaustMode.RACE -> profile.idleRpm + (profile.maxRpm - profile.idleRpm) * 0.18f
        }
        val popScale = when (exhaustMode) {
            ExhaustMode.NORMAL -> 0f
            ExhaustMode.SPORT -> 0.78f
            ExhaustMode.RACE -> 1.25f
        }
        val throttleDrop = prevThrottleForPop - smoothedThrottle
        if (throttleDrop > 15f &&
            currentRpm > popRpmThreshold &&
            profile.exhaustPopIntensity > 0.05f &&
            popScale > 0f
        ) {
            popTrigger = min(1f, popTrigger + profile.exhaustPopIntensity * popScale * 0.85f)
        }
        prevThrottleForPop = smoothedThrottle

        val targetRpm: Float = if (crankProgress > 0f) {
            profile.idleRpm * 0.45f + 70f * sin((lopePhaseSec * 40.0)).toFloat()
        } else {
            when (telemetry.shifter) {
                ShifterPosition.PARK, ShifterPosition.NEUTRAL -> {
                    currentGear = 1
                    profile.idleRpm + flareRpmOffset +
                        throttleNorm * (profile.maxRpm * 0.97f - profile.idleRpm)
                }

                ShifterPosition.REVERSE -> {
                    currentGear = 1
                    val reverseRpm = smoothedSpeedKmh * 3.4f * profile.finalDrive * WHEEL_RPM_FACTOR
                    val launchSlip = profile.idleRpm + flareRpmOffset + throttleNorm * 1100f
                    max(launchSlip, reverseRpm).coerceAtMost(profile.maxRpm * 0.65f)
                }

                ShifterPosition.DRIVE, ShifterPosition.ECO, ShifterPosition.UNKNOWN -> {
                    updateAutomaticShifting(throttleNorm)

                    val wheelRpm = wheelDrivenRpm(smoothedSpeedKmh, currentGear)
                    val stallRpm = profile.idleRpm + flareRpmOffset + throttleNorm * 1700f
                    val clutchLockFactor = ((smoothedSpeedKmh - 2f) / 14f).coerceIn(0f, 1f)
                    var baseRpm = stallRpm * (1f - clutchLockFactor) +
                        max(profile.idleRpm + flareRpmOffset, wheelRpm) * clutchLockFactor

                    if (revMatchTimerSec > 0f) {
                        val blipProgress = revMatchTimerSec / REV_MATCH_DURATION_SEC
                        baseRpm += blipProgress * (850f + throttleNorm * 450f)
                    }
                    baseRpm
                }
            }
        }

        // Organic idle micro-lope when stationary off-throttle
        val lopeAmp = when (exhaustMode) {
            ExhaustMode.NORMAL -> 14f
            ExhaustMode.SPORT -> 24f
            ExhaustMode.RACE -> 38f
        }
        val idleLope = if (crankProgress <= 0f && throttleNorm < 0.04f && smoothedSpeedKmh < 3f) {
            (sin(lopePhaseSec * 3.7) * 0.6 + sin(lopePhaseSec * 8.3) * 0.4).toFloat() * lopeAmp
        } else {
            0f
        }

        val isFreeRevving = telemetry.shifter == ShifterPosition.PARK || telemetry.shifter == ShifterPosition.NEUTRAL
        val rpmRate = when {
            crankProgress > 0f -> 15f
            coldStartFlareTimerSec > 0f -> 14f
            isFreeRevving && targetRpm > currentRpm -> 11.5f
            isFreeRevving -> 4.4f
            targetRpm > currentRpm -> 18f
            else -> 12f
        }
        val rpmAlpha = 1f - expDecay(dt, rpmRate)
        currentRpm += ((targetRpm + idleLope) - currentRpm) * rpmAlpha

        if (crankProgress <= 0f && currentRpm >= profile.maxRpm * 0.985f) {
            limiterPhaseSec += dt
            val bounce = if ((limiterPhaseSec * 24f).toInt() % 2 == 0) 0f else -260f
            currentRpm = min(profile.maxRpm, currentRpm + bounce)
        } else {
            limiterPhaseSec = 0f
        }

        val minRpmFloor = if (crankProgress > 0f) 280f else profile.idleRpm * 0.88f
        currentRpm = currentRpm.coerceIn(minRpmFloor, profile.maxRpm)

        val rpmRatio = ((currentRpm - profile.idleRpm) / (profile.maxRpm - profile.idleRpm)).coerceIn(0f, 1f)
        val targetBoost = if (profile.hasTurbo && shiftCutTimerSec <= 0f && crankProgress <= 0f) {
            (throttleNorm * 0.85f + rpmRatio * 0.35f - 0.15f).coerceIn(0f, 1f) * throttleNorm
        } else {
            0f
        }
        val boostRate = if (targetBoost > turboBoost) 5.5f else 11f
        turboBoost += (targetBoost - turboBoost) * (1f - expDecay(dt, boostRate))

        val overrunLoad = if (throttleNorm < 0.05f && smoothedSpeedKmh > 12f) {
            (0.18f + (smoothedBrake / 100f) * 0.15f) * rpmRatio
        } else {
            0f
        }
        val revMatchLoad = if (revMatchTimerSec > 0f) {
            0.52f * (revMatchTimerSec / REV_MATCH_DURATION_SEC)
        } else {
            0f
        }
        val computedLoad = max(
            throttleNorm * (0.35f + 0.65f * (0.4f + 0.6f * rpmRatio)),
            max(overrunLoad, max(flareLoadOffset, revMatchLoad))
        ).coerceIn(0f, 1f)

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
            manualMode = manualMode,
            startCrankProgress = crankProgress,
            exhaustMode = exhaustMode
        )
    }

    private fun updateAutomaticShifting(throttleNorm: Float) {
        if (manualMode || shiftCooldownSec > 0f) return

        val maxGear = profile.gearRatios.size
        val wheelRpm = wheelDrivenRpm(smoothedSpeedKmh, currentGear)
        val scale = ((profile.maxRpm - profile.idleRpm) / (7000f - 800f)).coerceIn(0.6f, 1.5f)
        val (lightShift, hardShift, downshiftFloor) = when (exhaustMode) {
            ExhaustMode.NORMAL -> Triple(
                (profile.shiftUpRpmLight - 50f).coerceAtLeast(profile.idleRpm + 500f),
                min(profile.maxRpm - 1400f, 5600f * scale),
                profile.shiftDownRpm
            )
            ExhaustMode.SPORT -> Triple(
                profile.shiftUpRpmLight + 300f,
                min(profile.maxRpm - 750f, 6250f * scale),
                profile.shiftDownRpm + 250f
            )
            ExhaustMode.RACE -> Triple(
                profile.shiftUpRpmLight + 900f,
                min(profile.maxRpm - 250f, 6750f * scale),
                profile.shiftDownRpm + 650f
            )
        }
        val throttleCurve = throttleNorm.coerceIn(0f, 1f).toDouble().pow(1.35).toFloat()
        val dynamicUpshiftRpm = (lightShift + (hardShift - lightShift) * throttleCurve)
            .coerceIn(profile.idleRpm + 500f, profile.maxRpm * 0.97f)

        if (currentGear < maxGear && wheelRpm >= dynamicUpshiftRpm && smoothedSpeedKmh > 10f) {
            currentGear++
            if (throttleNorm > 0.25f) {
                shiftCutTimerSec = SHIFT_CUT_DURATION_SEC
            }
            shiftCooldownSec = AUTO_SHIFT_COOLDOWN_SEC
            return
        }

        if (currentGear > 1) {
            val lowerGearRpm = wheelDrivenRpm(smoothedSpeedKmh, currentGear - 1)
            val kickdownRpmLimit = hardShift * 0.88f
            val shouldKickdown = throttleNorm > 0.78f && lowerGearRpm < kickdownRpmLimit && wheelRpm < downshiftFloor * 1.65f
            val shouldCoastDownshift = wheelRpm < downshiftFloor && smoothedSpeedKmh > 4f
            val shouldBrakeDownshift = smoothedBrake > 25f && wheelRpm < downshiftFloor * 1.25f && lowerGearRpm < profile.redlineRpm * 0.92f

            if ((shouldKickdown || shouldCoastDownshift || shouldBrakeDownshift) && lowerGearRpm < profile.maxRpm * 0.92f) {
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
        private const val WHEEL_RPM_FACTOR = 8.25f
        private const val SHIFT_CUT_DURATION_SEC = 0.095f
        private const val REV_MATCH_DURATION_SEC = 0.16f
        private const val AUTO_SHIFT_COOLDOWN_SEC = 0.45f
        private const val MANUAL_SHIFT_COOLDOWN_SEC = 0.18f
        private const val START_CRANK_DURATION_SEC = 0.48f
        private const val COLD_START_FLARE_DURATION_SEC = 0.95f
    }
}
