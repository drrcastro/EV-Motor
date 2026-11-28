package com.evmotor.app

import com.evmotor.app.model.ShifterPosition
import com.evmotor.app.model.VehicleTelemetry
import com.evmotor.app.obd.LeafCanParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LeafCanParserTest {

    @Test
    fun parseRawLine_supportsSpacedAndCompactElm327Formats() {
        val spaced = LeafCanParser.parseRawLine("180 00 00 00 00 00 64 00 00", timestampMs = 1000L)
        assertNotNull(spaced)
        assertEquals(0x180, spaced!!.id)
        assertEquals(8, spaced.data.size)
        assertEquals(0x64, spaced.data[5].toInt() and 0xFF)

        val compact = LeafCanParser.parseRawLine("79A0562121A01F40000>", timestampMs = 2000L)
        assertNotNull(compact)
        assertEquals(0x79A, compact!!.id)
        assertEquals(8, compact.data.size)
        assertEquals(0x62, compact.data[1].toInt() and 0xFF)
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
    fun applyFrame_decodesPassiveCarCanFrames() {
        var telemetry = VehicleTelemetry()

        val throttleFrame = LeafCanParser.parseRawLine("180 00 00 00 00 00 C8 00 00")!!
        telemetry = LeafCanParser.applyFrame(telemetry, throttleFrame)
        assertEquals(100f, telemetry.throttlePercent, 0.01f)

        val invalidThrottleFrame = LeafCanParser.parseRawLine("180 00 00 00 00 00 FF 00 00")!!
        telemetry = LeafCanParser.applyFrame(telemetry, invalidThrottleFrame)
        assertEquals(100f, telemetry.throttlePercent, 0.01f)

        val speedFrame = LeafCanParser.parseRawLine("284 00 00 00 00 13 88 00 00")!!
        telemetry = LeafCanParser.applyFrame(telemetry, speedFrame)
        assertEquals(50.0f, telemetry.speedKmh, 0.01f)

        val brakeFrame = LeafCanParser.parseRawLine("292 00 00 00 00 00 00 2D 00")!!
        telemetry = LeafCanParser.applyFrame(telemetry, brakeFrame)
        assertEquals(45f, telemetry.brakePercent, 0.01f)

        val shifterFrame = LeafCanParser.parseRawLine("421 28")!!
        telemetry = LeafCanParser.applyFrame(telemetry, shifterFrame)
        assertEquals(ShifterPosition.ECO, telemetry.shifter)
    }

    @Test
    fun applyFrame_decodesLeafZe1Uds79aAndStandardObd7e8() {
        var telemetry = VehicleTelemetry()

        // UDS 0x79A Speed 0x121A: 0x028A (650) / 10 = 65.0 km/h
        val udsSpeed = LeafCanParser.parseRawLine("79A0562121A028A0000")!!
        telemetry = LeafCanParser.applyFrame(telemetry, udsSpeed)
        assertEquals(65.0f, telemetry.speedKmh, 0.01f)

        // UDS 0x79A Motor Power 0x1146: +1500 * 40 = 60,000 W -> ~63% throttle
        val udsAccel = LeafCanParser.parseRawLine("79A0562114605DC0000")!!
        telemetry = LeafCanParser.applyFrame(telemetry, udsAccel)
        assertTrue("Expected throttle > 55%, got ${telemetry.throttlePercent}", telemetry.throttlePercent > 55f)
        assertEquals(0f, telemetry.brakePercent, 0.01f)

        // UDS 0x79A Regen Braking 0x1146: -500 (0xFE0C) * 40 = -20,000 W -> ~52% brake
        val udsRegen = LeafCanParser.parseRawLine("79A05621146FE0C0000")!!
        telemetry = LeafCanParser.applyFrame(telemetry, udsRegen)
        assertEquals(0f, telemetry.throttlePercent, 0.01f)
        assertTrue("Expected regen brake > 45%, got ${telemetry.brakePercent}", telemetry.brakePercent > 45f)

        // UDS 0x79A Gear 0x1156: 04 = Drive
        val udsGear = LeafCanParser.parseRawLine("79A0462115604000000")!!
        telemetry = LeafCanParser.applyFrame(telemetry, udsGear)
        assertEquals(ShifterPosition.DRIVE, telemetry.shifter)

        // Standard OBD2 Mode 01 fallback 0x7E8: 41 0D 50 (80 km/h)
        val stdSpeed = LeafCanParser.parseRawLine("7E803410D5000000000")!!
        telemetry = LeafCanParser.applyFrame(telemetry, stdSpeed)
        assertEquals(80f, telemetry.speedKmh, 0.01f)
    }
}
