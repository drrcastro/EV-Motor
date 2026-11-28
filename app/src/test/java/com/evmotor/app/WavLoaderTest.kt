package com.evmotor.app

import com.evmotor.app.audio.WavLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class WavLoaderTest {

    @Test
    fun decodeBytes_parses16BitMonoWavAndTrimsSeamlessOverlap() {
        val wav = buildTestWav(sampleRate = 32000, channels = 1, bitsPerSample = 16, frames = 1200)
        val decoded = WavLoader.decodeBytes(wav, loopable = true)

        assertEquals(32000, decoded.sampleRate)
        assertEquals(16, decoded.bitsPerSample)
        assertEquals(1000, decoded.samples.size) // 1200 - (1200 / 6) overlap-add trim
        val peak = decoded.samples.maxOf { abs(it) }
        assertTrue("Expected non-zero RMS-normalized peak, got $peak", peak in 0.25f..1.0f)
    }

    @Test
    fun decodeBytes_parses8BitStereoAndAppliesDeHiss() {
        val wav = buildTestWav(sampleRate = 22050, channels = 2, bitsPerSample = 8, frames = 512)
        val decoded = WavLoader.decodeBytes(wav, loopable = true, deHissCutoffHz = 6500f)

        assertEquals(22050, decoded.sampleRate)
        assertEquals(8, decoded.bitsPerSample)
        assertEquals(512, decoded.samples.size)
        val peak = decoded.samples.maxOf { abs(it) }
        assertTrue("Expected audible RMS-normalized peak, got $peak", peak > 0.25f)
    }

    private fun buildTestWav(
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int,
        frames: Int
    ): ByteArray {
        val bytesPerSample = bitsPerSample / 8
        val dataSize = frames * channels * bytesPerSample
        val out = ByteArrayOutputStream(44 + dataSize)

        fun writeAscii(s: String) = out.write(s.toByteArray(Charsets.US_ASCII))
        fun writeIntLE(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
            out.write((v ushr 16) and 0xFF)
            out.write((v ushr 24) and 0xFF)
        }
        fun writeShortLE(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }

        writeAscii("RIFF")
        writeIntLE(36 + dataSize)
        writeAscii("WAVE")
        writeAscii("fmt ")
        writeIntLE(16)
        writeShortLE(1) // PCM
        writeShortLE(channels)
        writeIntLE(sampleRate)
        writeIntLE(sampleRate * channels * bytesPerSample)
        writeShortLE(channels * bytesPerSample)
        writeShortLE(bitsPerSample)
        writeAscii("data")
        writeIntLE(dataSize)

        for (i in 0 until frames) {
            val s = sin(2.0 * PI * 120.0 * i / sampleRate.toDouble())
            for (ch in 0 until channels) {
                if (bitsPerSample == 16) {
                    writeShortLE((s * 24000.0).toInt())
                } else {
                    out.write(((s * 90.0) + 128.0).toInt().coerceIn(0, 255))
                }
            }
        }
        return out.toByteArray()
    }
}
