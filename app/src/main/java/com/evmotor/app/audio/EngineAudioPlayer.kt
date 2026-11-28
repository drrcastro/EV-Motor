package com.evmotor.app.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import com.evmotor.app.model.EngineProfile
import com.evmotor.app.model.EngineState
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Low-latency AudioTrack wrapper that continuously streams synthesized engine audio
 * on a dedicated high-priority audio thread. Routes cleanly to AUX or Bluetooth A2DP.
 */
class EngineAudioPlayer {
    private val synthesizer = EngineAudioSynthesizer()
    private val running = AtomicBoolean(false)

    @Volatile
    private var latestState: EngineState = EngineState()

    @Volatile
    private var currentProfile: EngineProfile = EngineProfile.V8_MUSCLE

    @Volatile
    private var masterVolume: Float = 0.85f

    private var audioThread: Thread? = null

    val isPlaying: Boolean
        get() = running.get()

    fun updateState(state: EngineState) {
        latestState = state
    }

    fun setProfile(profile: EngineProfile) {
        currentProfile = profile
    }

    fun setVolume(volume: Float) {
        masterVolume = volume.coerceIn(0f, 1f)
    }

    fun start() {
        if (!running.compareAndSet(false, true)) return

        synthesizer.reset()

        audioThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            runAudioLoop()
        }, "EvMotorAudioThread").apply {
            start()
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        try {
            audioThread?.join(500)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            audioThread = null
        }
    }

    private fun runAudioLoop() {
        val sampleRate = synthesizer.sampleRate
        val minBufBytes = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(CHUNK_SAMPLES * 2 * 2)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(minBufBytes)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()

        val pcmBuffer = ShortArray(CHUNK_SAMPLES)

        try {
            track.play()
            while (running.get()) {
                synthesizer.render(
                    buffer = pcmBuffer,
                    sampleCount = CHUNK_SAMPLES,
                    state = latestState,
                    profile = currentProfile,
                    masterVolume = masterVolume
                )
                val written = track.write(pcmBuffer, 0, CHUNK_SAMPLES, AudioTrack.WRITE_BLOCKING)
                if (written < 0) {
                    break
                }
            }
        } finally {
            try {
                track.pause()
                track.flush()
                track.release()
            } catch (_: IllegalStateException) {
                // Track already released
            }
        }
    }

    companion object {
        // 256 samples @ 44.1 kHz ≈ 5.8 ms per chunk
        private const val CHUNK_SAMPLES = 256
    }
}
