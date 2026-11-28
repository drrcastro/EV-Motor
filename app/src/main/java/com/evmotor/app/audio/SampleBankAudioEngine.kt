package com.evmotor.app.audio

import com.evmotor.app.model.EngineState
import com.evmotor.app.model.ExhaustMode
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Pure-sample stereo engine audio processor (44.1 kHz).
 *
 * Strictly zero synthetic sine/noise oscillators, zero comb-filter delay taps,
 * and zero fuzz distortion. All acoustic character comes directly from real
 * multi-band On-Load / Off-Load WAV recordings shaped through transparent EQ.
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

    // Real recorded burble/pop one-shot playback state
    private var burblePlaying = false
    private var burblePhase = 0.0
    private var burblePitch = 1.0f
    private var burblesQueued = 0
    private var burbleDelaySamples = 0

    private var smoothedRpm = 900f
    private var smoothedLoad = 0f
    private var smoothedVolume = 0.85f
    private var shiftCutGain = 1f
    private var redlineMix = 0f
    private var prevThrottle = 0f
    private var prevShiftCut = false
    private var prevCrankActive = false
    private var lastPopTrigger = 0f
    private var rngState = 0x2468ACE1

    // Biquad 1: Gentle Low-Shelf 90 Hz (warm exhaust body)
    private var lsB0 = 1f; private var lsB1 = 0f; private var lsB2 = 0f
    private var lsA1 = 0f; private var lsA2 = 0f
    private var lsZ1 = 0f; private var lsZ2 = 0f

    // Biquad 2: Transparent Butterworth Low-Pass (Q = 0.707, throttle-body opening)
    private var lpB0 = 1f; private var lpB1 = 0f; private var lpB2 = 0f
    private var lpA1 = 0f; private var lpA2 = 0f
    private var lpZ1 = 0f; private var lpZ2 = 0f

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
        burblePlaying = false
        burblePhase = 0.0
        burblesQueued = 0
        burbleDelaySamples = 0
        shiftCutGain = 1f
        redlineMix = 0f
        prevShiftCut = false
        prevCrankActive = false
        lastPopTrigger = 0f
        lsZ1 = 0f; lsZ2 = 0f
        lpZ1 = 0f; lpZ2 = 0f
    }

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
        val mode = state.exhaustMode
        val onClips = bank.onLoadClips
        val offClips = bank.offLoadClips
        val hasDualLayers = onClips.isNotEmpty() && offClips.isNotEmpty()

        // Fire intake throttle tip-in one-shot on rapid throttle push or right as engine catches
        val crankActive = state.startCrankProgress > 0.01f
        val throttleDelta = state.throttlePercent - prevThrottle
        val engineJustCaught = prevCrankActive && !crankActive
        if ((throttleDelta > 15f || engineJustCaught) &&
            bank.throttleOpenClip != null &&
            !throttleOpenPlaying
        ) {
            throttleOpenPlaying = true
            throttleOpenPhase = 0.0
        }
        prevThrottle = state.throttlePercent
        prevCrankActive = crankActive

        // Trigger real recorded burble on upshift cut (Sport/Race) or overrun popTrigger
        val burbleAvailable = bank.burbleClip != null && mode != ExhaustMode.NORMAL
        if (state.isShiftCut && !prevShiftCut && burbleAvailable && !burblePlaying) {
            burblePlaying = true
            burblePhase = 0.0
            burblePitch = 0.94f + nextRandUnit() * 0.14f
        }
        prevShiftCut = state.isShiftCut

        if (state.popTrigger > lastPopTrigger + 0.14f && burbleAvailable) {
            val extra = if (mode == ExhaustMode.RACE) 3 else 2
            burblesQueued = (burblesQueued + extra).coerceAtMost(4)
            if (burbleDelaySamples <= 0 && !burblePlaying) {
                burbleDelaySamples = (sampleRate * 0.02f).toInt()
            }
        }
        lastPopTrigger = state.popTrigger

        val targetShiftGain = if (state.isShiftCut) 0.22f else 1.0f
        val targetRedlineMix = if (bank.redlineClip != null && state.rpm >= profile.redlineRpm * 0.96f) 0.70f else 0f
        val targetVolume = masterVolume.coerceIn(0f, 1f)
        val startGate = if (crankActive) (1.0f - state.startCrankProgress * 0.65f) else 1.0f

        val baseLowShelfDb = when (mode) {
            ExhaustMode.NORMAL -> 1.5f
            ExhaustMode.SPORT -> 3.0f
            ExhaustMode.RACE -> 4.5f
        }
        val minCutoffHz = when (mode) {
            ExhaustMode.NORMAL -> 3800f
            ExhaustMode.SPORT -> 5400f
            ExhaustMode.RACE -> 7500f
        }
        val pitchSensitivity = bank.descriptor.pitchSensitivity.coerceIn(0.35f, 1.25f)

        for (i in 0 until frames) {
            smoothedRpm += (state.rpm - smoothedRpm) * 0.0034f
            smoothedLoad += (state.load - smoothedLoad) * 0.0042f
            smoothedVolume += (targetVolume - smoothedVolume) * 0.0045f
            shiftCutGain += (targetShiftGain - shiftCutGain) * 0.016f
            redlineMix += (targetRedlineMix - redlineMix) * 0.006f

            if ((i and 15) == 0) {
                computeBandTargets(onClips, smoothedRpm, onTargetGains)
                computeBandTargets(offClips, smoothedRpm, offTargetGains)
            }
            if ((i and 31) == 0) {
                val shelfGainDb = baseLowShelfDb * (0.60f + 0.40f * smoothedLoad)
                updateLowShelfCoeffs(90f, shelfGainDb)

                val rpmNorm = ((smoothedRpm - profile.idleRpm) /
                    (profile.redlineRpm - profile.idleRpm).coerceAtLeast(500f)).coerceIn(0f, 1f)
                val cutoff = (minCutoffHz + (15000f - minCutoffHz) * (0.20f * rpmNorm + 0.80f * smoothedLoad))
                    .coerceIn(800f, sampleRate * 0.44f)
                updateLowPassCoeffs(cutoff, q = 0.707f)
            }

            // Render On-Load layer
            var onSample = 0f
            val onCount = onClips.size.coerceAtMost(MAX_CLIPS)
            for (c in 0 until onCount) {
                val g = onGains[c] + (onTargetGains[c] - onGains[c]) * 0.005f
                onGains[c] = g
                if (g > 0.0004f) {
                    val clip = onClips[c]
                    val rawRatio = smoothedRpm / clip.rpm
                    val ratio = (1.0f + (rawRatio - 1.0f) * pitchSensitivity).coerceIn(0.65f, 2.85f)
                    val step = ratio.toDouble() * (clip.sampleRate.toDouble() / sampleRate.toDouble())
                    val p = advanceLoopPhase(onPhases[c], step, clip.samples.size)
                    onPhases[c] = p
                    onSample += sampleCubicHermite(clip.samples, p) * g
                }
            }

            // Render Off-Load layer
            var offSample = 0f
            val offCount = offClips.size.coerceAtMost(MAX_CLIPS)
            for (c in 0 until offCount) {
                val g = offGains[c] + (offTargetGains[c] - offGains[c]) * 0.005f
                offGains[c] = g
                if (g > 0.0004f) {
                    val clip = offClips[c]
                    val rawRatio = smoothedRpm / clip.rpm
                    val ratio = (1.0f + (rawRatio - 1.0f) * pitchSensitivity).coerceIn(0.65f, 2.85f)
                    val step = ratio.toDouble() * (clip.sampleRate.toDouble() / sampleRate.toDouble())
                    val p = advanceLoopPhase(offPhases[c], step, clip.samples.size)
                    offPhases[c] = p
                    offSample += sampleCubicHermite(clip.samples, p) * g
                }
            }

            var coreSample = if (hasDualLayers) {
                val onWeight = 0.25f + 0.85f * smoothedLoad
                val offWeight = 0.90f - 0.36f * smoothedLoad
                onSample * onWeight + offSample * offWeight
            } else {
                if (onClips.isNotEmpty()) onSample else offSample
            }

            // Real recorded throttle tip-in one-shot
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

            // Real recorded redline limiter clip
            val redlineClip = bank.redlineClip
            if (redlineMix > 0.01f && redlineClip != null) {
                redlinePhase = advanceLoopPhase(
                    redlinePhase,
                    redlineClip.sampleRate.toDouble() / sampleRate.toDouble(),
                    redlineClip.samples.size
                )
                coreSample = coreSample * (1f - redlineMix * 0.45f) +
                    sampleCubicHermite(redlineClip.samples, redlinePhase) * redlineMix * 0.78f
            }

            // Real recorded exhaust burble/pop one-shot
            val burbleClip = bank.burbleClip
            if (burbleClip != null) {
                if (burblePlaying) {
                    val idx = burblePhase.toInt()
                    if (idx >= burbleClip.samples.size - 2) {
                        burblePlaying = false
                    } else {
                        val burbleGain = if (mode == ExhaustMode.RACE) 0.72f else 0.48f
                        coreSample += sampleCubicHermite(burbleClip.samples, burblePhase) * burbleGain
                        burblePhase += (burbleClip.sampleRate.toDouble() / sampleRate.toDouble()) * burblePitch
                    }
                } else if (burblesQueued > 0) {
                    if (burbleDelaySamples > 0) {
                        burbleDelaySamples--
                    } else {
                        burblesQueued--
                        burblePlaying = true
                        burblePhase = 0.0
                        burblePitch = 0.88f + nextRandUnit() * 0.26f
                        burbleDelaySamples = (sampleRate * (0.055f + nextRandUnit() * 0.11f)).toInt()
                    }
                }
            }

            // Transparent EQ only (zero fuzz waveshaping, zero comb-filter delay)
            val eqLow = processLowShelf(coreSample)
            val eqFiltered = processLowPass(eqLow)

            val presence = (0.62f + 0.48f * smoothedLoad) * shiftCutGain * startGate * smoothedVolume
            val outSample = softSafetyLimit(eqFiltered * presence)
            val pcm = (outSample * 31000f).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()

            val outIdx = i * 2
            buffer[outIdx] = pcm
            buffer[outIdx + 1] = pcm
        }
    }

    /**
     * Completely linear below |x| <= 0.85, smoothly compresses peaks above 0.85
     * without introducing harmonic buzz into quiet/cruising ranges.
     */
    private fun softSafetyLimit(x: Float): Float {
        val ax = abs(x)
        if (ax <= 0.85f) return x
        val excess = ax - 0.85f
        val compressed = 0.85f + 0.15f * tanh((excess / 0.15f).toDouble()).toFloat()
        return if (x >= 0f) compressed else -compressed
    }

    private fun updateLowShelfCoeffs(freqHz: Float, gainDb: Float) {
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * freqHz / sampleRate.toDouble()
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val alpha = sinW0 * 0.5 * sqrt(2.0)
        val sqrtA2Alpha = 2.0 * sqrt(a) * alpha

        val a0 = (a + 1.0) + (a - 1.0) * cosW0 + sqrtA2Alpha
        val invA0 = 1.0 / a0
        lsB0 = (a * ((a + 1.0) - (a - 1.0) * cosW0 + sqrtA2Alpha) * invA0).toFloat()
        lsB1 = (2.0 * a * ((a - 1.0) - (a + 1.0) * cosW0) * invA0).toFloat()
        lsB2 = (a * ((a + 1.0) - (a - 1.0) * cosW0 - sqrtA2Alpha) * invA0).toFloat()
        lsA1 = (-2.0 * ((a - 1.0) + (a + 1.0) * cosW0) * invA0).toFloat()
        lsA2 = (((a + 1.0) + (a - 1.0) * cosW0 - sqrtA2Alpha) * invA0).toFloat()
    }

    private fun updateLowPassCoeffs(cutoffHz: Float, q: Float) {
        val w0 = 2.0 * PI * cutoffHz / sampleRate.toDouble()
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val alpha = sinW0 / (2.0 * q)

        val a0 = 1.0 + alpha
        val invA0 = 1.0 / a0
        lpB0 = (((1.0 - cosW0) * 0.5) * invA0).toFloat()
        lpB1 = ((1.0 - cosW0) * invA0).toFloat()
        lpB2 = lpB0
        lpA1 = ((-2.0 * cosW0) * invA0).toFloat()
        lpA2 = ((1.0 - alpha) * invA0).toFloat()
    }

    private fun processLowShelf(x: Float): Float {
        val y = lsB0 * x + lsZ1
        lsZ1 = lsB1 * x - lsA1 * y + lsZ2
        lsZ2 = lsB2 * x - lsA2 * y
        if (!y.isFinite()) {
            lsZ1 = 0f; lsZ2 = 0f
            return x
        }
        return y
    }

    private fun processLowPass(x: Float): Float {
        val y = lpB0 * x + lpZ1
        lpZ1 = lpB1 * x - lpA1 * y + lpZ2
        lpZ2 = lpB2 * x - lpA2 * y
        if (!y.isFinite()) {
            lpZ1 = 0f; lpZ2 = 0f
            return x
        }
        return y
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

    private fun nextRandUnit(): Float {
        var x = rngState
        x = x xor (x shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        rngState = x
        return (x and 0x7FFF) / 32768.0f
    }

    companion object {
        const val DEFAULT_SAMPLE_RATE = 44100
        const val MAX_CLIPS = 32
    }
}
