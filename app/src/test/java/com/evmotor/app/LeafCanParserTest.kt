package com.evmotor.app

import com.evmotor.app.model.ShifterPosition
import com.evmotor.app.model.VehicleTelemetry
import com.evmotor.app.obd.LeafCanParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LeafCanParserTest {

    @Test
    fun parseRawLine_supportsSpacedAndCompactElm327Formats() {
        val spaced = LeafCanParser.parseRawLine("180 00 00 00 00 00 64 00 00", timestampMs = 1000L)
        assertNotNull(spaced)
        assertEquals(0x180, spaced!!.id)
        assertEquals(8, spaced.data.size)
        assertEquals(0x64, spaced.data[5].toInt() and 0xFF)

        val compact = LeafCanParser.parseRawLine("2840102030413880000>", timestampMs = 2000L)
        assertNotNull(compact)
        assertEquals(0x284, compact!!.id)
        assertEquals(8, compact.data.size)
        assertEquals(0x13, compact.data[4].toInt() and 0xFF)
        assertEquals(0x88, compact.data[5].toInt() and 0xFF)
    }

    @Test
    fun parseRawLine_ignoresNonFrameElmResponses() {
        assertNull(LeafCanParser.parseRawLine("OK"))
        assertNull(LeafCanParser.parseRawLine("BUFFER FULL"))
        assertNull(LeafCanParser.parseRawLine("STOPPED"))
        assertNull(LeafCanParser.parseRawLine(">"))
        assertNull(LeafCanParser.parseRawLine("ATMA"))
    }

    @Test
    fun applyFrame_decodesThrottleSpeedBrakeAndShifter() {
        var telemetry = VehicleTelemetry()

        // 0x180 byte[5] = 0xC8 (200) -> 100.0%
        val throttleFrame = LeafCanParser.parseRawLine("180 00 00 00 00 00 C8 00 00")!!
        telemetry = LeafCanParser.applyFrame(telemetry, throttleFrame)
        assertEquals(100f, telemetry.throttlePercent, 0.01f)

        // 0x180 byte[5] = 0xFF (invalid signal) should preserve previous throttle
        val invalidThrottleFrame = LeafCanParser.parseRawLine("180 00 00 00 00 00 FF 00 00")!!
        telemetry = LeafCanParser.applyFrame(telemetry, invalidThrottleFrame)
        assertEquals(100f, telemetry.throttlePercent, 0.01f)

        // 0x284 bytes[4..5] = 0x1388 (5000) * 0.01 -> 50.0 km/h
        val speedFrame = LeafCanParser.parseRawLine("284 00 00 00 00 13 88 00 00")!!
        telemetry = LeafCanParser.applyFrame(telemetry, speedFrame)
        assertEquals(50.0f, telemetry.speedKmh, 0.01f)

        // 0x292 byte[6] = 0x2D (45) -> 45% brake
        val brakeFrame = LeafCanParser.parseRawLine("292 00 00 00 00 00 00 2D 00")!!
        telemetry = LeafCanParser.applyFrame(telemetry, brakeFrame)
        assertEquals(45f, telemetry.brakePercent, 0.01f)

        // 0x421 byte[0] = 0x28 ((0x28 & 0xF8) >> 3 = 5) -> ECO
        val shifterFrame = LeafCanParser.parseRawLine("421 28")!!
        telemetry = LeafCanParser.applyFrame(telemetry, shifterFrame)
        assertEquals(ShifterPosition.ECO, telemetry.shifter)
    }
}
