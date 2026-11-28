package com.evmotor.app.obd

import com.evmotor.app.model.ShifterPosition
import com.evmotor.app.model.VehicleTelemetry

/**
 * Decoded 11-bit CAN bus frame from an ELM327 / Vgate iCar Pro 2S stream.
 */
data class CanFrame(
    val id: Int,
    val data: ByteArray,
    val rawLine: String,
    val timestampMs: Long
) {
    fun hexId(): String = "0x%03X".format(id)

    fun hexBytes(): String = data.joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CanFrame) return false
        return id == other.id &&
            timestampMs == other.timestampMs &&
            rawLine == other.rawLine &&
            data.contentEquals(other.data)
    }

    override fun hashCode(): Int {
        var result = id
        result = 31 * result + data.contentHashCode()
        result = 31 * result + rawLine.hashCode()
        result = 31 * result + timestampMs.hashCode()
        return result
    }
}

/**
 * Parser and signal decoder for Nissan Leaf ZE1 CAR-CAN (OBD2 pins 6 & 14, 500 kbps).
 *
 * Verified CAN IDs from Leaf CAR-CAN DBC:
 * - 0x180: Byte[5] * 0.5 -> Throttle / Accelerator Pedal (%) (0xFF = invalid)
 * - 0x284: ((Byte[4] << 8) | Byte[5]) * speedScale -> Vehicle Speed (km/h)
 * - 0x292: Byte[6] -> Friction Brake Pressure (0..100%)
 * - 0x421: (Byte[0] & 0xF8) >> 3 -> Shifter Position (1=P, 2=R, 3=N, 4=D, 5=ECO)
 */
object LeafCanParser {
    const val CAN_ID_THROTTLE = 0x180
    const val CAN_ID_SPEED = 0x284
    const val CAN_ID_BRAKE = 0x292
    const val CAN_ID_SHIFTER = 0x421

    const val DEFAULT_SPEED_SCALE = 0.01f
    const val ALT_SPEED_SCALE_92 = 1.0f / 92.0f

    private val IGNORED_TOKENS = setOf(
        "OK", "STOPPED", "NO DATA", "SEARCHING...", "BUFFER FULL",
        "CAN ERROR", "BUS INIT: ERROR", "?"
    )

    fun parseRawLine(line: String, timestampMs: Long = System.currentTimeMillis()): CanFrame? {
        val cleaned = line
            .replace(">", "")
            .trim()
            .uppercase()

        if (cleaned.isEmpty() || cleaned in IGNORED_TOKENS) return null
        if (cleaned.startsWith("AT") || cleaned.startsWith("ELM") || cleaned.startsWith("STN")) return null

        // Format 1: Space-separated tokens, e.g. "180 00 00 00 00 00 64 00 00"
        if (cleaned.contains(' ')) {
            val parts = cleaned.split(Regex("\\s+"))
            if (parts.size < 2) return null
            val id = parts[0].toIntOrNull(16) ?: return null
            if (id < 0 || id > 0x7FF) return null

            val byteCount = (parts.size - 1).coerceAtMost(8)
            val bytes = ByteArray(byteCount)
            for (i in 0 until byteCount) {
                val b = parts[i + 1].toIntOrNull(16) ?: return null
                bytes[i] = b.toByte()
            }
            return CanFrame(id = id, data = bytes, rawLine = cleaned, timestampMs = timestampMs)
        }

        // Format 2: Compact hex (ATS0), e.g. "180000000000640000" (3-char ID + 1..8 bytes)
        if (cleaned.length < 5 || cleaned.length > 19 || (cleaned.length - 3) % 2 != 0) {
            return null
        }
        val id = cleaned.substring(0, 3).toIntOrNull(16) ?: return null
        val byteCount = (cleaned.length - 3) / 2
        val bytes = ByteArray(byteCount)
        for (i in 0 until byteCount) {
            val start = 3 + i * 2
            val b = cleaned.substring(start, start + 2).toIntOrNull(16) ?: return null
            bytes[i] = b.toByte()
        }
        return CanFrame(id = id, data = bytes, rawLine = cleaned, timestampMs = timestampMs)
    }

    fun applyFrame(
        current: VehicleTelemetry,
        frame: CanFrame,
        speedScale: Float = DEFAULT_SPEED_SCALE
    ): VehicleTelemetry {
        val data = frame.data
        return when (frame.id) {
            CAN_ID_THROTTLE -> {
                if (data.size < 6) return current
                val raw = data[5].toInt() and 0xFF
                if (raw == 0xFF) return current
                current.copy(
                    throttlePercent = (raw * 0.5f).coerceIn(0f, 100f),
                    timestampMs = frame.timestampMs
                )
            }

            CAN_ID_SPEED -> {
                if (data.size < 6) return current
                val raw16 = ((data[4].toInt() and 0xFF) shl 8) or (data[5].toInt() and 0xFF)
                current.copy(
                    speedKmh = (raw16 * speedScale).coerceIn(0f, 220f),
                    timestampMs = frame.timestampMs
                )
            }

            CAN_ID_BRAKE -> {
                if (data.size < 7) return current
                val rawBrake = data[6].toInt() and 0xFF
                current.copy(
                    brakePercent = rawBrake.toFloat().coerceIn(0f, 100f),
                    timestampMs = frame.timestampMs
                )
            }

            CAN_ID_SHIFTER -> {
                if (data.isEmpty()) return current
                val code = (data[0].toInt() and 0xF8) ushr 3
                val shifter = when (code) {
                    1 -> ShifterPosition.PARK
                    2 -> ShifterPosition.REVERSE
                    3 -> ShifterPosition.NEUTRAL
                    4 -> ShifterPosition.DRIVE
                    5 -> ShifterPosition.ECO
                    else -> ShifterPosition.UNKNOWN
                }
                current.copy(shifter = shifter, timestampMs = frame.timestampMs)
            }

            else -> current
        }
    }
}
