package com.evmotor.app.audio

import java.io.InputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min

data class DecodedWav(
    val samples: FloatArray,
    val sampleRate: Int,
    val bitsPerSample: Int
)

/**
 * Decodes RIFF/WAVE streams (PCM 8/16/24-bit and IEEE Float 32-bit, mono or stereo)
 * into normalized mono [-1f, 1f] float loops with optional DC removal, loop edge smoothing,
 * and gentle de-hiss filtering for 8-bit clips.
 */
object WavLoader {

    fun decode(
        input: InputStream,
        loopable: Boolean = true,
        deHissCutoffHz: Float = 0f
    ): DecodedWav {
        val bytes = input.readBytes()
        return decodeBytes(bytes, loopable = loopable, deHissCutoffHz = deHissCutoffHz)
    }

    fun decodeBytes(
        bytes: ByteArray,
        loopable: Boolean = true,
        deHissCutoffHz: Float = 0f
    ): DecodedWav {
        require(bytes.size >= 44) { "Ficheiro WAV demasiado pequeno (${bytes.size} bytes)" }
        require(ascii4(bytes, 0) == "RIFF" && ascii4(bytes, 8) == "WAVE") {
            "Cabeçalho RIFF/WAVE inválido"
        }

        var audioFormat = 0
        var channels = 0
        var sampleRate = 44100
        var bitsPerSample = 16
        var dataOffset = -1
        var dataSize = 0

        var pos = 12
        while (pos + 8 <= bytes.size) {
            val chunkId = ascii4(bytes, pos)
            val chunkSize = readIntLE(bytes, pos + 4)
            val payloadStart = pos + 8
            if (chunkSize < 0 || payloadStart + chunkSize > bytes.size) {
                if (chunkId == "data" && payloadStart < bytes.size) {
                    dataOffset = payloadStart
                    dataSize = bytes.size - payloadStart
                }
                break
            }

            when (chunkId) {
                "fmt " -> {
                    if (chunkSize >= 16) {
                        audioFormat = readUShortLE(bytes, payloadStart)
                        channels = readUShortLE(bytes, payloadStart + 2)
                        sampleRate = readIntLE(bytes, payloadStart + 4).coerceIn(8000, 192000)
                        bitsPerSample = readUShortLE(bytes, payloadStart + 14)
                    }
                }
                "data" -> {
                    dataOffset = payloadStart
                    dataSize = chunkSize
                    break
                }
            }
            // RIFF chunks are word-aligned (even byte boundary)
            pos = payloadStart + chunkSize + (chunkSize and 1)
        }

        require(dataOffset >= 0 && dataSize > 0) { "Chunk 'data' não encontrado no WAV" }
        require(channels >= 1) { "Número de canais inválido: $channels" }

        val bytesPerSample = (bitsPerSample / 8).coerceAtLeast(1)
        val frameSize = bytesPerSample * channels
        val frameCount = (dataSize / frameSize).coerceAtLeast(1)
        val mono = FloatArray(frameCount)

        var offset = dataOffset
        val chScale = 1.0f / channels.toFloat()

        for (i in 0 until frameCount) {
            var sum = 0f
            for (ch in 0 until channels) {
                val sample = when {
                    audioFormat == 3 && bitsPerSample == 32 -> {
                        java.lang.Float.intBitsToFloat(readIntLE(bytes, offset)).coerceIn(-1f, 1f)
                    }
                    bitsPerSample == 8 -> {
                        val u = bytes[offset].toInt() and 0xFF
                        (u - 128) / 128.0f
                    }
                    bitsPerSample == 16 -> {
                        val s = readShortLE(bytes, offset)
                        s / 32768.0f
                    }
                    bitsPerSample == 24 -> {
                        val b0 = bytes[offset].toInt() and 0xFF
                        val b1 = bytes[offset + 1].toInt() and 0xFF
                        val b2 = bytes[offset + 2].toInt() // signed high byte
                        val signed24 = (b2 shl 16) or (b1 shl 8) or b0
                        signed24 / 8388608.0f
                    }
                    bitsPerSample == 32 -> {
                        readIntLE(bytes, offset) / 2147483648.0f
                    }
                    else -> {
                        throw IllegalArgumentException("Formato WAV não suportado: fmt=$audioFormat bps=$bitsPerSample")
                    }
                }
                sum += sample
                offset += bytesPerSample
            }
            mono[i] = sum * chScale
        }

        removeDcOffset(mono)

        if (deHissCutoffHz > 0f && deHissCutoffHz < sampleRate * 0.45f) {
            applyGentleLowPass(mono, sampleRate, deHissCutoffHz)
        }

        normalizeHealthyLevel(mono)

        if (loopable && mono.size > 64) {
            smoothLoopBoundary(mono)
        }

        return DecodedWav(
            samples = mono,
            sampleRate = sampleRate,
            bitsPerSample = bitsPerSample
        )
    }

    private fun removeDcOffset(samples: FloatArray) {
        var mean = 0.0
        for (s in samples) mean += s
        mean /= samples.size.toDouble()
        val dc = mean.toFloat()
        if (abs(dc) > 0.001f) {
            for (i in samples.indices) {
                samples[i] -= dc
            }
        }
    }

    private fun applyGentleLowPass(samples: FloatArray, sampleRate: Int, cutoffHz: Float) {
        val rc = 1.0f / (2.0f * PI.toFloat() * cutoffHz)
        val dt = 1.0f / sampleRate.toFloat()
        val alpha = dt / (rc + dt)
        var y1 = 0f
        var y2 = 0f
        for (i in samples.indices) {
            y1 += (samples[i] - y1) * alpha
            y2 += (y1 - y2) * alpha
            samples[i] = y2
        }
    }

    private fun normalizeHealthyLevel(samples: FloatArray) {
        var peak = 0f
        for (s in samples) {
            val a = abs(s)
            if (a > peak) peak = a
        }
        if (peak > 0.01f && (peak < 0.55f || peak > 0.98f)) {
            val gain = 0.85f / peak
            for (i in samples.indices) {
                samples[i] = (samples[i] * gain).coerceIn(-1f, 1f)
            }
        }
    }

    /**
     * If a loop clip wasn't cut at an exact zero-crossing, blend a tiny tail into the head
     * so wrap-around is click-free.
     */
    private fun smoothLoopBoundary(samples: FloatArray) {
        val diff = abs(samples[0] - samples[samples.lastIndex])
        if (diff <= 0.015f) return
        val fadeLen = min(192, samples.size / 12)
        if (fadeLen < 8) return
        val n = samples.size
        for (i in 0 until fadeLen) {
            val t = i.toFloat() / fadeLen.toFloat()
            val w = 0.5f - 0.5f * cos(t * PI.toFloat())
            val head = samples[i]
            val tail = samples[n - fadeLen + i]
            samples[i] = tail * (1f - w) + head * w
        }
    }

    private fun ascii4(bytes: ByteArray, offset: Int): String {
        return String(bytes, offset, 4, Charsets.US_ASCII)
    }

    private fun readUShortLE(bytes: ByteArray, offset: Int): Int {
        return (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8)
    }

    private fun readShortLE(bytes: ByteArray, offset: Int): Int {
        val raw = readUShortLE(bytes, offset)
        return if (raw and 0x8000 != 0) raw - 0x10000 else raw
    }

    private fun readIntLE(bytes: ByteArray, offset: Int): Int {
        return (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
    }
}
