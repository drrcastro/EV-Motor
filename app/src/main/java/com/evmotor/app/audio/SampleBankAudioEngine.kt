package com.evmotor.app.audio

import com.evmotor.app.model.EngineState
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Game-grade real-time stereo multi-sample engine audio processor (44.1 kHz).
 *
 * Features:
 * - Constant-power RPM band crossfading (cos/sin) with 4-point Hermite cubic resampling
 * - Dual On-Load (exhaust) / Off-Load (engine/intake) blending, or dynamic throttle-body
 *   low-pass shaping for single-layer packs
 * - Real throttle tip-in & redline one-shot overlays
 * - Overrun exhaust crackles/pops, shift-cut ignition dip, turbo spool & BOV flutter
 * - Subtle high-frequency stereo widening while keeping low-end centered
 *
 * Strictly zero-allocation inside [renderStereo].
 */
class SampleBankAudioEngine(
    val sampleRate: Int = DEFAULT_SAMPLE_RATE
) {
    private var activeBank: LoadedSoundBank? = null

    private val onPhases = DoubleArray(MAX_CLIPS)
    private val offPhases = DoubleArray(MAX_CLIPS)
    private val onGains = FloatArray(MAX_CLIPS)
    private val offGains = FloatArray(MAX_CLIPS)
    private val onTargetGains = FloatArray(MAX_CLIPS)
    private val offTargetGains = FloatArray(MAX_CLIPS)

    private var throttleOpenPlaying = false
    private var throttleOpenPhase = 0.0
    private var redlinePhase = 0.0

    private var smoothedRpm = 900f
    private var smoothedLoad = 0f
    private var smoothedVolume = 0.85f
    private var smoothedBoost = 0f
    private var shiftCutGain = 1f
    private var redlineMix = 0f
    private var prevThrottle = 0f
    private var prevBoost = 0f
    private var bovEnvelope = 0f
    private var popEnvelope = 0f
    private var lastPopTrigger = 0f

    private var lp1 = 0f
    private var lp2 = 0f
    private var noiseLp = 0f
    private var turboPhase = 0.0
    private var rngState = 0x2468ACE1

    private val stereoDelayBuf = FloatArray(STEREO_DELAY_SAMPLES)
    private var stereoDelayIdx = 0
    private var stereoHpPrevIn = 0f
    private var stereoHpPrevOut = 0f

    fun reset() {
        onPhases.fill(0.0)
        offPhases.fill(0.0)
        onGains.fill(0f)
        offGains.fill(0f)
        onTargetGains.fill(0f)
        offTargetGains.fill(0f)
        throttleOpenPlaying = false
        throttleOpenPhase = 0.0
        redlinePhase = 0.0
        shiftCutGain = 1f
        redlineMix = 0f
        bovEnvelope = 0f
        popEnvelope = 0f
        lastPopTrigger = 0f
        lp1 = 0f
        lp2 = 0f
        noiseLp = 0f
        stereoDelayBuf.fill(0f)
        stereoDelayIdx = 0
        stereoHpPrevIn = 0f
        stereoHpPrevOut = 0f
    }

    /**
     * Fills interleaved stereo [buffer] (`frameCount * 2` shorts).
     */
    fun renderStereo(
        buffer: ShortArray,
        frameCount: Int,
        bank: LoadedSoundBank,
        state: EngineState,
        masterVolume: Float
    ) {
        val frames = frameCount.coerceAtMost(buffer.size / 2)
        if (frames <= 0) return

        if (activeBank !== bank) {
            activeBank = bank
            reset()
            smoothedRpm = state.rpm
        }

        val profile = bank.descriptor.engineProfile
        val onClips = bank.onLoadClips
        val offClips = bank.offLoadClips
        val hasDualLayers = onClips.isNotEmpty() && offClips.isNotEmpty()

        // Detect rapid throttle tip-in for intake gulp one-shot
        val throttleDelta = state.throttlePercent - prevThrottle
        if (throttleDelta > 16f && bank.throttleOpenClip != null && !throttleOpenPlaying) {
            throttleOpenPlaying = true
            throttleOpenPhase = 0.0
        }
        prevThrottle = state.throttlePercent

        // Detect turbo blow-off flutter on rapid throttle lift under boost
        if (profile.hasTurbo && prevBoost > 0.28f && throttleDelta < -14f) {
            bovEnvelope = (prevBoost * 1.1f).coerceAtMost(1f)
        }
        prevBoost = state.turboBoost

        // Trigger overrun exhaust pops
        if (state.popTrigger > lastPopTrigger + 0.14f) {
            popEnvelope = (popEnvelope + state.popTrigger).coerceAtMost(1.25f)
        }
        lastPopTrigger = state.popTrigger

        val targetShiftGain = if (state.isShiftCut) 0.16f else 1.0f
        val targetRedlineMix = if (bank.redlineClip != null && state.rpm >= profile.redlineRpm * 0.96f) 0.75f else 0f
        val targetVolume = masterVolume.coerceIn(0f, 1f)
        val invSampleRate = 1.0f / sampleRate.toFloat()
        val twoPi = 2.0 * PI

        for (i in 0 until frames) {
            smoothedRpm += (state.rpm - smoothedRpm) * 0.0032f
            smoothedLoad += (state.load - smoothedLoad) * 0.0040f
            smoothedVolume += (targetVolume - smoothedVolume) * 0.0045f
            smoothedBoost += (state.turboBoost - smoothedBoost) * 0.0035f
            shiftCutGain += (targetShiftGain - shiftCutGain) * 0.016f
            redlineMix += (targetRedlineMix - redlineMix) * 0.006f

            // Recompute constant-power RPM weights every 16 samples to keep CPU ultra-low
            if ((i and 15) == 0) {
                computeBandTargets(onClips, smoothedRpm, onTargetGains)
                computeBandTargets(offClips, smoothedRpm, offTargetGains)
            }

            // Render On-Load layer (or primary layer)
            var onSample = 0f
            val onCount = onClips.size.coerceAtMost(MAX_CLIPS)
            for (c in 0 until onCount) {
                val g = onGains[c] + (onTargetGains[c] - onGains[c]) * 0.005f
                onGains[c] = g
                if (g > 0.0004f) {
                    val clip = onClips[c]
                    val ratio = (smoothedRpm / clip.rpm).coerceIn(0.35f, 2.35f)
                    val step = ratio.toDouble() * (clip.sampleRate.toDouble() / sampleRate.toDouble())
                    val p = advanceLoopPhase(onPhases[c], step, clip.samples.size)
                    onPhases[c] = p
                    onSample += sampleCubicHermite(clip.samples, p) * g
                }
            }

            // Render Off-Load / Mechanical engine layer (if present)
            var offSample = 0f
            val offCount = offClips.size.coerceAtMost(MAX_CLIPS)
            for (c in 0 until offCount) {
                val g = offGains[c] + (offTargetGains[c] - offGains[c]) * 0.005f
                offGains[c] = g
                if (g > 0.0004f) {
                    val clip = offClips[c]
                    val ratio = (smoothedRpm / clip.rpm).coerceIn(0.35f, 2.35f)
                    val step = ratio.toDouble() * (clip.sampleRate.toDouble() / sampleRate.toDouble())
                    val p = advanceLoopPhase(offPhases[c], step, clip.samples.size)
                    offPhases[c] = p
                    offSample += sampleCubicHermite(clip.samples, p) * g
                }
            }

            // Blend On-Load & Off-Load layers
            var coreSample = if (hasDualLayers) {
                val onWeight = 0.28f + 0.82f * smoothedLoad
                val offWeight = 0.88f - 0.34f * smoothedLoad
                val blended = onSample * onWeight + offSample * offWeight
                // Mild saturation on heavy load gives aggressive exhaust bark
                if (smoothedLoad > 0.2f) {
                    val drive = 1.0f + smoothedLoad * 0.85f
                    tanh((blended * drive).toDouble()).toFloat() * 0.92f
                } else {
                    blended
                }
            } else {
                // Single-layer pack: shape throttle-body response dynamically with 2-pole LPF + load drive
                val rawSingle = if (onClips.isNotEmpty()) onSample else offSample
                val rpmNorm = ((smoothedRpm - profile.idleRpm) /
                    (profile.redlineRpm - profile.idleRpm).coerceAtLeast(500f)).coerceIn(0f, 1f)
                val cutoffHz = (1350f + 7200f * (0.2f * rpmNorm + 0.8f * smoothedLoad))
                    .coerceIn(400f, sampleRate * 0.42f)
                val alpha = (2f * PI.toFloat() * cutoffHz * invSampleRate).let { it / (1f + it) }
                val driven = tanh((rawSingle * (1.0f + smoothedLoad * 0.95f)).toDouble()).toFloat()
                lp1 += (driven - lp1) * alpha
                lp2 += (lp1 - lp2) * alpha
                lp2
            }

            // Blend intake throttle tip-in one-shot
            val throttleClip = bank.throttleOpenClip
            if (throttleOpenPlaying && throttleClip != null) {
                val idx = throttleOpenPhase.toInt()
                if (idx >= throttleClip.samples.size - 2) {
                    throttleOpenPlaying = false
                } else {
                    coreSample += sampleCubicHermite(throttleClip.samples, throttleOpenPhase) * 0.42f
                    throttleOpenPhase += throttleClip.sampleRate.toDouble() / sampleRate.toDouble()
                }
            }

            // Blend redline limiter clip
            val redlineClip = bank.redlineClip
            if (redlineMix > 0.01f && redlineClip != null) {
                redlinePhase = advanceLoopPhase(
                    redlinePhase,
                    redlineClip.sampleRate.toDouble() / sampleRate.toDouble(),
                    redlineClip.samples.size
                )
                coreSample = coreSample * (1f - redlineMix * 0.45f) +
                    sampleCubicHermite(redlineClip.samples, redlinePhase) * redlineMix * 0.75f
            }

            // Overrun exhaust pops / crackles
            val noise = nextWhiteNoise()
            noiseLp += (noise - noiseLp) * 0.22f
            var extraSample = 0f
            if (popEnvelope > 0.008f) {
                val crackle = if (noise > 0.72f) noise * 2.4f else noiseLp * 0.4f
                extraSample += crackle * popEnvelope * 0.48f
                popEnvelope *= 0.9983f
            }

            // Turbo spool + blow-off valve flutter
            if (profile.hasTurbo) {
                if (smoothedBoost > 0.03f) {
                    val turboHz = 1900.0 + smoothedBoost * 4100.0
                    turboPhase += turboHz * invSampleRate
                    if (turboPhase >= 1.0) turboPhase -= 1.0
                    extraSample += sin(turboPhase * twoPi).toFloat() * smoothedBoost * 0.055f
                }
                if (bovEnvelope > 0.01f) {
                    val flutterMod = 0.5f + 0.5f * sin(i * 0.018)
                    extraSample += noiseLp * bovEnvelope * flutterMod.toFloat() * 0.35f
                    bovEnvelope *= 0.9991f
                }
            }

            val presence = (0.58f + 0.48f * smoothedLoad) * shiftCutGain * smoothedVolume
            val monoOut = tanh(((coreSample + extraSample) * presence * 1.15f).toDouble()).toFloat()

            // Subtle stereo width: keep low end mono, delay high-frequency detail ~0.45 ms on Right
            val hp = monoOut - stereoHpPrevIn + 0.94f * stereoHpPrevOut
            stereoHpPrevIn = monoOut
            stereoHpPrevOut = hp

            val delayedHigh = stereoDelayBuf[stereoDelayIdx]
            stereoDelayBuf[stereoDelayIdx] = hp
            stereoDelayIdx = (stereoDelayIdx + 1) % STEREO_DELAY_SAMPLES

            val left = (monoOut + hp * 0.10f).coerceIn(-1f, 1f)
            val right = (monoOut - hp * 0.08f + delayedHigh * 0.18f).coerceIn(-1f, 1f)

            val outIdx = i * 2
            buffer[outIdx] = (left * 31000f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            buffer[outIdx + 1] = (right * 31000f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }

    private fun computeBandTargets(
        clips: List<LoadedSampleClip>,
        rpm: Float,
        targets: FloatArray
    ) {
        val count = clips.size.coerceAtMost(MAX_CLIPS)
        for (i in 0 until count) targets[i] = 0f
        if (count == 0) return
        if (count == 1) {
            targets[0] = 1f
            return
        }

        if (rpm <= clips[0].rpm) {
            targets[0] = 1f
            return
        }
        val last = count - 1
        if (rpm >= clips[last].rpm) {
            targets[last] = 1f
            return
        }

        var lo = 0
        for (i in 0 until last) {
            if (rpm >= clips[i].rpm && rpm <= clips[i + 1].rpm) {
                lo = i
                break
            }
        }
        val hi = lo + 1
        val span = (clips[hi].rpm - clips[lo].rpm).coerceAtLeast(1f)
        val t = ((rpm - clips[lo].rpm) / span).coerceIn(0f, 1f)
        val angle = t * (PI.toFloat() * 0.5f)
        targets[lo] = cos(angle)
        targets[hi] = sin(angle)
    }

    private fun advanceLoopPhase(phase: Double, step: Double, size: Int): Double {
        var next = phase + step
        val dSize = size.toDouble()
        while (next >= dSize) next -= dSize
        while (next < 0.0) next += dSize
        return next
    }

    private fun sampleCubicHermite(samples: FloatArray, phase: Double): Float {
        val n = samples.size
        val i1 = phase.toInt().coerceIn(0, n - 1)
        val frac = (phase - i1).toFloat()
        val i0 = if (i1 == 0) n - 1 else i1 - 1
        val i2 = if (i1 + 1 >= n) 0 else i1 + 1
        val i3 = if (i2 + 1 >= n) 0 else i2 + 1

        val y0 = samples[i0]
        val y1 = samples[i1]
        val y2 = samples[i2]
        val y3 = samples[i3]

        val c0 = y1
        val c1 = 0.5f * (y2 - y0)
        val c2 = y0 - 2.5f * y1 + 2.0f * y2 - 0.5f * y3
        val c3 = 0.5f * (y3 - y0) + 1.5f * (y1 - y2)
        return ((c3 * frac + c2) * frac + c1) * frac + c0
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
        const val MAX_CLIPS = 32
        private const val STEREO_DELAY_SAMPLES = 20
    }
}
