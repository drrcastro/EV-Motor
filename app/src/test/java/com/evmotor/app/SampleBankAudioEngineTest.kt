package com.evmotor.app

import com.evmotor.app.audio.LoadedSampleClip
import com.evmotor.app.audio.LoadedSoundBank
import com.evmotor.app.audio.SampleBankAudioEngine
import com.evmotor.app.audio.SoundPackDescriptor
import com.evmotor.app.audio.SoundPackSource
import com.evmotor.app.model.EngineProfile
import com.evmotor.app.model.EngineState
import com.evmotor.app.model.ExhaustMode
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class SampleBankAudioEngineTest {

    @Test
    fun renderStereo_crossfadesAndAppliesDspAcrossModesAndCrank() {
        val engine = SampleBankAudioEngine()
        val bank = buildMockBank()
        val stereoBuf = ShortArray(512 * 2)

        for (mode in ExhaustMode.entries) {
            val state = EngineState(
                rpm = 3000f,
                gear = 2,
                load = 0.8f,
                throttlePercent = 80f,
                isShiftCut = mode == ExhaustMode.RACE,
                popTrigger = if (mode == ExhaustMode.RACE) 0.9f else 0f,
                startCrankProgress = if (mode == ExhaustMode.NORMAL) 0.7f else 0f,
                exhaustMode = mode
            )

            repeat(8) {
                engine.renderStereo(stereoBuf, 512, bank, state, masterVolume = 0.9f)
            }

            val maxAbs = stereoBuf.maxOf { abs(it.toInt()) }
            assertTrue("Expected audible stereo sample output for $mode, got maxAbs=$maxAbs", maxAbs > 800)
            assertTrue("Expected bounded 16-bit PCM output for $mode, got maxAbs=$maxAbs", maxAbs <= Short.MAX_VALUE.toInt())
        }
    }

    @Test
    fun renderStereo_zeroVolumeFadesToSilence() {
        val engine = SampleBankAudioEngine()
        val bank = buildMockBank()
        val stereoBuf = ShortArray(512 * 2)
        val state = EngineState(rpm = 2500f, load = 0.5f)

        repeat(24) {
            engine.renderStereo(stereoBuf, 512, bank, state, masterVolume = 0f)
        }

        val maxAbs = stereoBuf.maxOf { abs(it.toInt()) }
        assertTrue("Expected silence at masterVolume=0, got maxAbs=$maxAbs", maxAbs < 25)
    }

    private fun buildMockBank(): LoadedSoundBank {
        fun makeClip(rpm: Float, freqHz: Double): LoadedSampleClip {
            val sr = 44100
            val n = 1024
            val data = FloatArray(n) { i ->
                (0.75 * sin(2.0 * PI * freqHz * i / sr)).toFloat()
            }
            return LoadedSampleClip(rpm = rpm, samples = data, sampleRate = sr)
        }

        val descriptor = SoundPackDescriptor(
            id = "test_pack",
            name = "Test Pack",
            subtitle = "Test",
            sourceType = SoundPackSource.ASSET,
            basePath = "",
            engineProfile = EngineProfile.V8_MUSCLE
        )

        return LoadedSoundBank(
            descriptor = descriptor,
            onLoadClips = listOf(makeClip(1500f, 80.0), makeClip(4500f, 220.0)),
            offLoadClips = listOf(makeClip(1500f, 60.0), makeClip(4500f, 170.0)),
            throttleOpenClip = makeClip(1000f, 110.0),
            redlineClip = null,
            burbleClip = makeClip(2500f, 95.0)
        )
    }
}
