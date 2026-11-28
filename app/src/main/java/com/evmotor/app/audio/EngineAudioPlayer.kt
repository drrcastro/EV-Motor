package com.evmotor.app.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import com.evmotor.app.model.EngineProfile
import com.evmotor.app.model.EngineState
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Low-latency stereo AudioTrack wrapper streaming either a multi-sample [LoadedSoundBank]
 * via [SampleBankAudioEngine] or the procedural [EngineAudioSynthesizer] fallback.
 */
class EngineAudioPlayer {
    private val sampleEngine = SampleBankAudioEngine()
    private val synthEngine = EngineAudioSynthesizer()
    private val running = AtomicBoolean(false)

    @Volatile
    private var latestState: EngineState = EngineState()

    @Volatile
    private var currentProfile: EngineProfile = EngineProfile.V8_MUSCLE

    @Volatile
    private var activeSoundBank: LoadedSoundBank? = null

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

    fun setSoundBank(bank: LoadedSoundBank?) {
        activeSoundBank = bank
        if (bank != null) {
            currentProfile = bank.descriptor.engineProfile
        }
    }

    fun setVolume(volume: Float) {
        masterVolume = volume.coerceIn(0f, 1f)
    }

    fun start() {
        if (!running.compareAndSet(false, true)) return

        sampleEngine.reset()
        synthEngine.reset()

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
        val sampleRate = SampleBankAudioEngine.DEFAULT_SAMPLE_RATE
        val minBufBytes = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(CHUNK_FRAMES * 4 * 2)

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
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(minBufBytes)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()

        val stereoBuffer = ShortArray(CHUNK_FRAMES * 2)
        val monoScratch = ShortArray(CHUNK_FRAMES)

        try {
            track.play()
            while (running.get()) {
                val bank = activeSoundBank
                if (bank != null) {
                    sampleEngine.renderStereo(
                        buffer = stereoBuffer,
                        frameCount = CHUNK_FRAMES,
                        bank = bank,
                        state = latestState,
                        masterVolume = masterVolume
                    )
                } else {
                    synthEngine.render(
                        buffer = monoScratch,
                        sampleCount = CHUNK_FRAMES,
                        state = latestState,
                        profile = currentProfile,
                        masterVolume = masterVolume
                    )
                    for (i in 0 until CHUNK_FRAMES) {
                        val s = monoScratch[i]
                        stereoBuffer[i * 2] = s
                        stereoBuffer[i * 2 + 1] = s
                    }
                }

                val written = track.write(stereoBuffer, 0, stereoBuffer.size, AudioTrack.WRITE_BLOCKING)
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
        // 256 stereo frames @ 44.1 kHz ≈ 5.8 ms per chunk
        private const val CHUNK_FRAMES = 256
    }
}
