package com.evmotor.app.audio

import com.evmotor.app.model.EngineState
import com.evmotor.app.model.ExhaustMode
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Game-grade real-time stereo multi-sample engine audio processor (44.1 kHz).
 *
 * DSP v3 Chain (strictly zero-allocation inside [renderStereo]):
 * 1. Constant-power RPM band crossfading (cos/sin) with 4-point Hermite cubic resampling
 * 2. Dual On-Load / Off-Load mixing + starter crank synthesis + throttle tip-in & redline one-shots
 * 3. Biquad Low-Shelf exhaust body boost (95 Hz) + Dynamic Resonant Throttle-Body LPF (Q=0.85)
 * 4. DSG/DCT upshift bang & multi-pop overrun pops/bangs scheduler
 * 5. Turbo spool + BOV flutter
 * 6. Stereo cabin/exhaust early-reflection reverb + soft limiter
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
    private var prevShiftCut = false
    private var bovEnvelope = 0f
    private var lastPopTrigger = 0f

    // Starter crank oscillators
    private var starterWhirPhase = 0.0
    private var starterChugPhase = 0.0

    // DSG shift bang state
    private var dsgBangLeft = 0
    private var dsgBangTotal = 1
    private var dsgBangPhase = 0.0

    // Multi-pop overrun scheduler (primitive fields, zero allocation)
    private var popsQueued = 0
    private var popDelaySamples = 0
    private var popBurstLeft = 0
    private var popBurstTotal = 1
    private var popBurstPhase = 0.0

    // Biquad 1: Low-Shelf 95 Hz (Direct Form II Transposed)
    private var lsB0 = 1f; private var lsB1 = 0f; private var lsB2 = 0f
    private var lsA1 = 0f; private var lsA2 = 0f
    private var lsZ1 = 0f; private var lsZ2 = 0f

    // Biquad 2: Dynamic Resonant Throttle-Body Low-Pass
    private var lpB0 = 1f; private var lpB1 = 0f; private var lpB2 = 0f
    private var lpA1 = 0f; private var lpA2 = 0f
    private var lpZ1 = 0f; private var lpZ2 = 0f

    private var noiseLp = 0f
    private var turboPhase = 0.0
    private var rngState = 0x2468ACE1

    // Stereo early-reflection buffer
    private val reverbBuf = FloatArray(REVERB_BUF_SIZE)
    private var reverbWriteIdx = 0
    private var reverbLpL = 0f
    private var reverbLpR = 0f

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
        prevShiftCut = false
        bovEnvelope = 0f
        lastPopTrigger = 0f
        starterWhirPhase = 0.0
        starterChugPhase = 0.0
        dsgBangLeft = 0
        popsQueued = 0
        popDelaySamples = 0
        popBurstLeft = 0
        lsZ1 = 0f; lsZ2 = 0f
        lpZ1 = 0f; lpZ2 = 0f
        noiseLp = 0f
        reverbBuf.fill(0f)
        reverbWriteIdx = 0
        reverbLpL = 0f
        reverbLpR = 0f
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

        // Detect rapid throttle tip-in for intake gulp one-shot
        val throttleDelta = state.throttlePercent - prevThrottle
        if (throttleDelta > 15f && bank.throttleOpenClip != null && !throttleOpenPlaying) {
            throttleOpenPlaying = true
            throttleOpenPhase = 0.0
        }
        prevThrottle = state.throttlePercent

        // Detect turbo blow-off flutter on rapid throttle lift under boost
        if (profile.hasTurbo && prevBoost > 0.26f && throttleDelta < -14f) {
            bovEnvelope = (prevBoost * 1.15f).coerceAtMost(1f)
        }
        prevBoost = state.turboBoost

        // Trigger DSG upshift bang on rising edge of shift cut
        if (state.isShiftCut && !prevShiftCut && mode != ExhaustMode.NORMAL) {
            dsgBangTotal = (sampleRate * 0.068f).toInt().coerceAtLeast(64)
            dsgBangLeft = dsgBangTotal
            dsgBangPhase = 0.0
        }
        prevShiftCut = state.isShiftCut

        // Schedule multi-pop overrun sequence
        if (state.popTrigger > lastPopTrigger + 0.14f && mode != ExhaustMode.NORMAL) {
            val extra = if (mode == ExhaustMode.RACE) 3 else 2
            popsQueued = (popsQueued + extra).coerceAtMost(5)
            if (popDelaySamples <= 0 && popBurstLeft <= 0) {
                popDelaySamples = (sampleRate * 0.025f).toInt()
            }
        }
        lastPopTrigger = state.popTrigger

        val targetShiftGain = if (state.isShiftCut) 0.18f else 1.0f
        val targetRedlineMix = if (bank.redlineClip != null && state.rpm >= profile.redlineRpm * 0.96f) 0.75f else 0f
        val targetVolume = masterVolume.coerceIn(0f, 1f)
        val invSampleRate = 1.0f / sampleRate.toFloat()
        val twoPi = 2.0 * PI

        val baseLowShelfDb = when (mode) {
            ExhaustMode.NORMAL -> 2.5f
            ExhaustMode.SPORT -> 4.5f
            ExhaustMode.RACE -> 6.0f
        }
        val minCutoffHz = when (mode) {
            ExhaustMode.NORMAL -> 1500f
            ExhaustMode.SPORT -> 1950f
            ExhaustMode.RACE -> 2650f
        }
        val wetMix = when (mode) {
            ExhaustMode.NORMAL -> 0.14f
            ExhaustMode.SPORT -> 0.22f
            ExhaustMode.RACE -> 0.30f
        }
        val driveScale = when (mode) {
            ExhaustMode.NORMAL -> 0.45f
            ExhaustMode.SPORT -> 0.85f
            ExhaustMode.RACE -> 1.18f
        }

        for (i in 0 until frames) {
            smoothedRpm += (state.rpm - smoothedRpm) * 0.0034f
            smoothedLoad += (state.load - smoothedLoad) * 0.0042f
            smoothedVolume += (targetVolume - smoothedVolume) * 0.0045f
            smoothedBoost += (state.turboBoost - smoothedBoost) * 0.0035f
            shiftCutGain += (targetShiftGain - shiftCutGain) * 0.016f
            redlineMix += (targetRedlineMix - redlineMix) * 0.006f

            if ((i and 15) == 0) {
                computeBandTargets(onClips, smoothedRpm, onTargetGains)
                computeBandTargets(offClips, smoothedRpm, offTargetGains)
            }
            if ((i and 31) == 0) {
                val shelfGainDb = baseLowShelfDb * (0.55f + 0.45f * smoothedLoad)
                updateLowShelfCoeffs(95f, shelfGainDb)

                val rpmNorm = ((smoothedRpm - profile.idleRpm) /
                    (profile.redlineRpm - profile.idleRpm).coerceAtLeast(500f)).coerceIn(0f, 1f)
                val cutoff = (minCutoffHz + (11500f - minCutoffHz) * (0.22f * rpmNorm + 0.78f * smoothedLoad))
                    .coerceIn(500f, sampleRate * 0.43f)
                updateLowPassCoeffs(cutoff, q = 0.85f)
            }

            // Render On-Load layer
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

            // Render Off-Load layer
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
                val onWeight = 0.25f + 0.85f * smoothedLoad
                val offWeight = 0.90f - 0.36f * smoothedLoad
                onSample * onWeight + offSample * offWeight
            } else {
                if (onClips.isNotEmpty()) onSample else offSample
            }

            // Blend intake throttle tip-in one-shot
            val throttleClip = bank.throttleOpenClip
            if (throttleOpenPlaying && throttleClip != null) {
                val idx = throttleOpenPhase.toInt()
                if (idx >= throttleClip.samples.size - 2) {
                    throttleOpenPlaying = false
                } else {
                    coreSample += sampleCubicHermite(throttleClip.samples, throttleOpenPhase) * 0.45f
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
                    sampleCubicHermite(redlineClip.samples, redlinePhase) * redlineMix * 0.78f
            }

            // Starter crank overlay during engine start
            val crank = state.startCrankProgress
            val noise = nextWhiteNoise()
            noiseLp += (noise - noiseLp) * 0.22f
            if (crank > 0.01f) {
                starterChugPhase += 6.5 * invSampleRate
                if (starterChugPhase >= 1.0) starterChugPhase -= 1.0
                val chug = 0.5f + 0.5f * sin(starterChugPhase * twoPi).toFloat()

                val whirHz = 320.0 + chug * 90.0
                starterWhirPhase += whirHz * invSampleRate
                if (starterWhirPhase >= 1.0) starterWhirPhase -= 1.0

                val starterWhir = (sin(starterWhirPhase * twoPi).toFloat() * 0.14f +
                    sin(starterWhirPhase * twoPi * 2.0).toFloat() * 0.06f)
                val compressionThump = sin(starterChugPhase * twoPi).toFloat() * 0.24f + chug * noiseLp * 0.14f

                val engineGate = 1.0f - crank * 0.72f
                coreSample = coreSample * engineGate + (starterWhir + compressionThump) * crank
            }

            // Apply warmth saturation -> Low-Shelf body EQ -> Dynamic Throttle-Body Resonant LPF
            val driven = tanh((coreSample * (1.0f + smoothedLoad * driveScale)).toDouble()).toFloat()
            val eqLow = processLowShelf(driven)
            val eqFiltered = processLowPass(eqLow)

            // DSG upshift bang + multi-pop overrun crackles + turbo/BOV
            var fxSample = 0f

            if (dsgBangLeft > 0) {
                val p = 1.0f - (dsgBangLeft.toFloat() / dsgBangTotal.toFloat())
                val env = (1.0f - p) * (1.0f - p)
                val bangHz = 118.0 - p * 56.0
                dsgBangPhase += bangHz * invSampleRate
                if (dsgBangPhase >= 1.0) dsgBangPhase -= 1.0
                val thump = sin(dsgBangPhase * twoPi).toFloat() * env * 0.55f
                val snap = noiseLp * env * 0.35f
                fxSample += thump + snap
                dsgBangLeft--
            }

            // Multi-pop overrun scheduler
            if (popBurstLeft > 0) {
                val p = 1.0f - (popBurstLeft.toFloat() / popBurstTotal.toFloat())
                val env = (1.0f - p) * (1.0f - p)
                val popHz = 155.0 - p * 82.0
                popBurstPhase += popHz * invSampleRate
                if (popBurstPhase >= 1.0) popBurstPhase -= 1.0
                val popThump = sin(popBurstPhase * twoPi).toFloat() * env * 0.48f
                val popSnap = (if (noise > 0.6f) noise * 1.8f else noiseLp * 0.5f) * env * 0.38f
                fxSample += (popThump + popSnap) * (if (mode == ExhaustMode.RACE) 1.2f else 0.85f)
                popBurstLeft--
            } else if (popsQueued > 0) {
                if (popDelaySamples > 0) {
                    popDelaySamples--
                } else {
                    popsQueued--
                    popBurstTotal = (sampleRate * 0.026f).toInt().coerceAtLeast(64)
                    popBurstLeft = popBurstTotal
                    popBurstPhase = 0.0
                    // Randomize delay until next pop (45ms .. 145ms)
                    val randUnit = ((rngState and 0x7FFF) / 32768.0f)
                    popDelaySamples = (sampleRate * (0.045f + randUnit * 0.10f)).toInt()
                }
            }

            if (profile.hasTurbo) {
                if (smoothedBoost > 0.03f) {
                    val turboHz = 1950.0 + smoothedBoost * 4200.0
                    turboPhase += turboHz * invSampleRate
                    if (turboPhase >= 1.0) turboPhase -= 1.0
                    fxSample += sin(turboPhase * twoPi).toFloat() * smoothedBoost * 0.055f
                }
                if (bovEnvelope > 0.01f) {
                    val flutterMod = 0.5f + 0.5f * sin(i * 0.019)
                    fxSample += noiseLp * bovEnvelope * flutterMod.toFloat() * 0.34f
                    bovEnvelope *= 0.9991f
                }
            }

            val presence = (0.58f + 0.48f * smoothedLoad) * shiftCutGain * smoothedVolume
            val dryMono = tanh(((eqFiltered * presence) + (fxSample * smoothedVolume)) * 1.12)
                .toFloat()

            // Stereo early-reflection cabin/exhaust reverb
            reverbBuf[reverbWriteIdx] = dryMono
            val tapL1 = reverbBuf[(reverbWriteIdx - TAP_L1) and REVERB_MASK]
            val tapL2 = reverbBuf[(reverbWriteIdx - TAP_L2) and REVERB_MASK]
            val tapR1 = reverbBuf[(reverbWriteIdx - TAP_R1) and REVERB_MASK]
            val tapR2 = reverbBuf[(reverbWriteIdx - TAP_R2) and REVERB_MASK]
            reverbWriteIdx = (reverbWriteIdx + 1) and REVERB_MASK

            val rawWetL = (tapL1 * 0.62f + tapL2 * 0.38f)
            val rawWetR = (tapR1 * 0.60f + tapR2 * 0.40f)
            reverbLpL += (rawWetL - reverbLpL) * 0.32f
            reverbLpR += (rawWetR - reverbLpR) * 0.32f

            val left = (dryMono * (1f - wetMix * 0.25f) + reverbLpL * wetMix).coerceIn(-1f, 1f)
            val right = (dryMono * (1f - wetMix * 0.25f) + reverbLpR * wetMix).coerceIn(-1f, 1f)

            val outIdx = i * 2
            buffer[outIdx] = (left * 31000f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            buffer[outIdx + 1] = (right * 31000f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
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
        private const val REVERB_BUF_SIZE = 2048
        private const val REVERB_MASK = REVERB_BUF_SIZE - 1
        private const val TAP_L1 = 510
        private const val TAP_L2 = 1210
        private const val TAP_R1 = 740
        private const val TAP_R2 = 1720
    }
}
