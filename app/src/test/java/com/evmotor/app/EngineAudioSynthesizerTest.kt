package com.evmotor.app

import com.evmotor.app.audio.EngineAudioSynthesizer
import com.evmotor.app.model.EngineProfile
import com.evmotor.app.model.EngineState
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class EngineAudioSynthesizerTest {

    @Test
    fun render_producesNonSilentBoundedSamplesAcrossProfiles() {
        val synth = EngineAudioSynthesizer()
        val buffer = ShortArray(512)

        for (profile in EngineProfile.ALL) {
            synth.reset()
            val state = EngineState(
                rpm = profile.idleRpm + (profile.redlineRpm - profile.idleRpm) * 0.45f,
                gear = 2,
                load = 0.75f,
                turboBoost = if (profile.hasTurbo) 0.6f else 0f
            )

            // Warm up smoothing filters
            repeat(5) {
                synth.render(buffer, buffer.size, state, profile, masterVolume = 0.9f)
            }

            val maxAbs = buffer.maxOf { abs(it.toInt()) }
            assertTrue("Expected audible output for ${profile.name}, maxAbs=$maxAbs", maxAbs > 500)
            assertTrue("Expected no hard overflow for ${profile.name}", maxAbs <= Short.MAX_VALUE.toInt())
        }
    }

    @Test
    fun render_zeroVolumeConvergesToSilence() {
        val synth = EngineAudioSynthesizer()
        val buffer = ShortArray(512)
        val state = EngineState(rpm = 3000f, load = 0.5f)

        repeat(20) {
            synth.render(buffer, buffer.size, state, EngineProfile.V8_MUSCLE, masterVolume = 0f)
        }

        val maxAbs = buffer.maxOf { abs(it.toInt()) }
        assertTrue("Expected near-silent buffer when volume=0, maxAbs=$maxAbs", maxAbs < 25)
    }
}
