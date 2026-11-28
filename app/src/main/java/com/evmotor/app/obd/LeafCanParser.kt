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
 * Parser and signal decoder for Nissan Leaf ZE1:
 * 1) Active UDS Mode 22 on VCM 0x797 -> 0x79A (works across the ZE1 OBD2 gateway!):
 *    - 0x121A: Speed = signed16(data[4..5]) / 10.0 km/h
 *    - 0x1146: Traction Motor Power = signed16(data[4..5]) * 40 W (positive -> throttle %, negative -> regen brake %)
 *    - 0x1156: Gear = data[4] (1=P, 2=R, 3=N, 4=D, 5=ECO)
 * 2) Passive CAR-CAN broadcasts (when exposed directly):
 *    - 0x180: Byte[5] * 0.5 -> Throttle (%)
 *    - 0x284: ((Byte[4] << 8) | Byte[5]) * speedScale -> Vehicle Speed (km/h)
 *    - 0x292: Byte[6] -> Brake Pressure (%)
 *    - 0x421: (Byte[0] & 0xF8) >> 3 -> Shifter
 * 3) Standard OBD2 Mode 01 fallback (0x7E8):
 *    - 41 0D [speed], 41 11 / 41 49 [throttle]
 */
object LeafCanParser {
    const val CAN_ID_THROTTLE = 0x180
    const val CAN_ID_SPEED = 0x284
    const val CAN_ID_BRAKE = 0x292
    const val CAN_ID_SHIFTER = 0x421
    const val CAN_ID_VCM_RESPONSE = 0x79A
    const val CAN_ID_OBD_STD_RESPONSE = 0x7E8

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

        // Format 1: Space-separated tokens, e.g. "79A 05 62 12 1A 01 F4 00 00"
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

        // Format 2: Compact hex (ATS0), e.g. "79A0562121A01F40000" (3-char ID + 1..8 bytes)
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
            CAN_ID_VCM_RESPONSE -> applyUdsResponse(current, frame)

            CAN_ID_OBD_STD_RESPONSE -> applyStandardObdResponse(current, frame)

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
                current.copy(shifter = mapShifterCode(code), timestampMs = frame.timestampMs)
            }

            else -> current
        }
    }

    fun applyUdsResponse(current: VehicleTelemetry, frame: CanFrame): VehicleTelemetry {
        val data = frame.data
        if (data.size < 5) return current
        val service = data[1].toInt() and 0xFF
        if (service != 0x62) return current

        val pid = ((data[2].toInt() and 0xFF) shl 8) or (data[3].toInt() and 0xFF)
        return when (pid) {
            UDS_PID_SPEED -> {
                if (data.size < 6) return current
                val rawSigned = readSigned16BE(data[4], data[5])
                val speed = (rawSigned / 10.0f).coerceIn(0f, 220f)
                current.copy(speedKmh = speed, timestampMs = frame.timestampMs)
            }

            UDS_PID_MOTOR_POWER -> {
                if (data.size < 6) return current
                val powerW = readSigned16BE(data[4], data[5]) * 40.0f
                val throttle: Float
                val brake: Float
                when {
                    powerW > 500f -> {
                        throttle = ((powerW / 95000f) * 100f).coerceIn(0f, 100f)
                        brake = 0f
                    }
                    powerW < -1500f -> {
                        throttle = 0f
                        brake = (((-powerW) / 38000f) * 100f).coerceIn(0f, 100f)
                    }
                    else -> {
                        throttle = 0f
                        brake = 0f
                    }
                }
                current.copy(
                    throttlePercent = throttle,
                    brakePercent = brake,
                    timestampMs = frame.timestampMs
                )
            }

            UDS_PID_GEAR -> {
                val code = data[4].toInt() and 0xFF
                current.copy(shifter = mapShifterCode(code), timestampMs = frame.timestampMs)
            }

            else -> current
        }
    }

    private fun applyStandardObdResponse(current: VehicleTelemetry, frame: CanFrame): VehicleTelemetry {
        val data = frame.data
        if (data.size < 4) return current
        val service = data[1].toInt() and 0xFF
        if (service != 0x41) return current

        val pid = data[2].toInt() and 0xFF
        return when (pid) {
            0x0D -> {
                val speed = (data[3].toInt() and 0xFF).toFloat().coerceIn(0f, 220f)
                current.copy(speedKmh = speed, timestampMs = frame.timestampMs)
            }

            0x11, 0x49 -> {
                val raw = data[3].toInt() and 0xFF
                val pct = (raw * 100.0f / 255.0f).coerceIn(0f, 100f)
                current.copy(throttlePercent = pct, timestampMs = frame.timestampMs)
            }

            else -> current
        }
    }

    private fun mapShifterCode(code: Int): ShifterPosition = when (code) {
        1 -> ShifterPosition.PARK
        2 -> ShifterPosition.REVERSE
        3 -> ShifterPosition.NEUTRAL
        4 -> ShifterPosition.DRIVE
        5 -> ShifterPosition.ECO
        else -> ShifterPosition.UNKNOWN
    }

    private fun readSigned16BE(hi: Byte, lo: Byte): Int {
        val u = ((hi.toInt() and 0xFF) shl 8) or (lo.toInt() and 0xFF)
        return if (u and 0x8000 != 0) u - 0x10000 else u
    }

    private const val UDS_PID_SPEED = 0x121A
    private const val UDS_PID_MOTOR_POWER = 0x1146
    private const val UDS_PID_GEAR = 0x1156
}
