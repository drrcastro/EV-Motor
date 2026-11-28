package com.evmotor.app.audio

import com.evmotor.app.model.EngineProfile
import com.evmotor.app.model.EngineState
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Zero-allocation real-time combustion & turbine audio synthesizer.
 * Renders 16-bit mono PCM samples at 44.1 kHz driven by [EngineState] and [EngineProfile].
 */
class EngineAudioSynthesizer(
    val sampleRate: Int = DEFAULT_SAMPLE_RATE
) {
    private var crankPhase: Double = 0.0
    private var firingPhase: Double = 0.0
    private var turboPhase: Double = 0.0

    private var smoothedRpm: Float = 750f
    private var smoothedLoad: Float = 0f
    private var smoothedVolume: Float = 0.8f
    private var smoothedBoost: Float = 0f
    private var shiftCutGain: Float = 1f

    private var lowPassState: Float = 0f
    private var noiseLowPassState: Float = 0f
    private var popEnvelope: Float = 0f
    private var lastPopTrigger: Float = 0f

    private var rngState: Int = 0x13579BDF

    fun reset() {
        crankPhase = 0.0
        firingPhase = 0.0
        turboPhase = 0.0
        lowPassState = 0f
        noiseLowPassState = 0f
        popEnvelope = 0f
        lastPopTrigger = 0f
        shiftCutGain = 1f
    }

    /**
     * Fills [buffer] from index 0 until [sampleCount].
     * Strictly allocation-free for glitch-free low-latency audio thread execution.
     */
    fun render(
        buffer: ShortArray,
        sampleCount: Int,
        state: EngineState,
        profile: EngineProfile,
        masterVolume: Float
    ) {
        val count = sampleCount.coerceAtMost(buffer.size)
        if (count <= 0) return

        val invSampleRate = 1.0f / sampleRate.toFloat()
        val twoPi = 2.0 * PI

        if (state.popTrigger > lastPopTrigger + 0.15f) {
            popEnvelope = (popEnvelope + state.popTrigger).coerceAtMost(1.2f)
        }
        lastPopTrigger = state.popTrigger

        val targetShiftGain = if (state.isShiftCut) 0.14f else 1.0f
        val targetVolume = masterVolume.coerceIn(0f, 1f)
        val harmonics = profile.harmonicWeights
        val harmonicCount = harmonics.size

        for (i in 0 until count) {
            // Smooth parameters per-sample to prevent zipper noise
            smoothedRpm += (state.rpm - smoothedRpm) * 0.0028f
            smoothedLoad += (state.load - smoothedLoad) * 0.0035f
            smoothedVolume += (targetVolume - smoothedVolume) * 0.004f
            smoothedBoost += (state.turboBoost - smoothedBoost) * 0.003f
            shiftCutGain += (targetShiftGain - shiftCutGain) * 0.015f

            val crankHz = (smoothedRpm / 60.0).coerceAtLeast(5.0)
            val firingHz = crankHz * profile.firingOrderRatio.toDouble()

            crankPhase += crankHz * invSampleRate
            if (crankPhase >= 1.0) crankPhase -= 1.0

            firingPhase += firingHz * invSampleRate
            if (firingPhase >= 1.0) firingPhase -= 1.0

            // Sub-harmonic crank thump (0.5x & 1x crank frequency)
            val sub05 = sin(crankPhase * PI).toFloat()
            val sub10 = sin(crankPhase * twoPi).toFloat()
            var tone = (sub05 * 0.65f + sub10 * 0.35f) * profile.subHarmonicWeight

            // Firing harmonic stack
            var harmonicWeightSum = profile.subHarmonicWeight
            for (h in 0 until harmonicCount) {
                val w = harmonics[h]
                if (w > 0.001f) {
                    val order = h + 1
                    // Higher harmonics bloom more under engine load
                    val loadBoost = if (h == 0) 1.0f else (0.45f + 0.75f * smoothedLoad)
                    val angle = firingPhase * order * twoPi
                    tone += sin(angle).toFloat() * w * loadBoost
                    harmonicWeightSum += w
                }
            }
            if (harmonicWeightSum > 0.001f) {
                tone /= harmonicWeightSum
            }

            // Asymmetric soft clipping for combustion growl
            val drive = 1.0f + smoothedLoad * profile.saturationDrive
            val saturated = tanh((tone * drive + 0.08f * smoothedLoad).toDouble()).toFloat()

            // Exhaust noise + overrun crackles/pops
            val whiteNoise = nextWhiteNoise()
            noiseLowPassState += (whiteNoise - noiseLowPassState) * 0.14f
            val exhaustAir = noiseLowPassState * profile.exhaustNoiseGain * (0.25f + 0.85f * smoothedLoad)

            var popSample = 0f
            if (popEnvelope > 0.005f) {
                // Burst impulses modulated by noise
                val burst = if (whiteNoise > 0.78f) whiteNoise * 2.2f else whiteNoise * 0.25f
                popSample = burst * popEnvelope * 0.65f
                popEnvelope *= 0.9986f
            }

            // Dynamic one-pole low-pass filter controlled by RPM & load
            val rpmNorm = ((smoothedRpm - profile.idleRpm) /
                (profile.redlineRpm - profile.idleRpm).coerceAtLeast(500f)).coerceIn(0f, 1f)
            val cutoffHz = (profile.baseFilterCutoffHz +
                profile.loadFilterRangeHz * (0.25f * rpmNorm + 0.75f * smoothedLoad))
                .coerceIn(120f, sampleRate * 0.42f)
            val rcAlpha = (2f * PI.toFloat() * cutoffHz * invSampleRate)
                .let { it / (1f + it) }
            val preFilter = saturated + exhaustAir + popSample
            lowPassState += (preFilter - lowPassState) * rcAlpha

            // Optional turbo spool whistle
            var turboSample = 0f
            if (profile.hasTurbo && smoothedBoost > 0.02f) {
                val turboHz = 1750.0 + smoothedBoost * 3900.0 + rpmNorm * 650.0
                turboPhase += turboHz * invSampleRate
                if (turboPhase >= 1.0) turboPhase -= 1.0
                turboSample = sin(turboPhase * twoPi).toFloat() * smoothedBoost * 0.09f
            }

            // Idle presence + loud load response
            val amplitude = (0.34f + 0.44f * smoothedLoad + 0.22f * rpmNorm) * shiftCutGain * smoothedVolume
            val mixed = (lowPassState + turboSample) * amplitude

            // Soft master limiter into 16-bit PCM
            val limited = tanh((mixed * 1.25f).toDouble()).toFloat()
            buffer[i] = (limited * 30500f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }

    private fun nextWhiteNoise(): Float {
        var x = rngState
        x = x xor (x shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        rngState = x
        return (x and 0xFFFF) / 32768.0f - 1.0f
    }

    companion object {
        const val DEFAULT_SAMPLE_RATE = 44100
    }
}
