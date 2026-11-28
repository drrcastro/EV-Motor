package com.evmotor.app

import com.evmotor.app.model.EngineProfile
import com.evmotor.app.model.ExhaustMode
import com.evmotor.app.model.ShifterPosition
import com.evmotor.app.model.VehicleTelemetry
import com.evmotor.app.physics.VirtualEnginePhysics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VirtualEnginePhysicsTest {

    @Test
    fun triggerEngineStart_cranksThenFlaresAboveIdle() {
        val physics = VirtualEnginePhysics(EngineProfile.V8_MUSCLE)
        physics.setExhaustMode(ExhaustMode.RACE)
        physics.triggerEngineStart()

        val crankState = physics.step(VehicleTelemetry(shifter = ShifterPosition.PARK), 0.05f)
        assertTrue("Expected active crank progress, got ${crankState.startCrankProgress}", crankState.startCrankProgress > 0.5f)
        assertEquals(ExhaustMode.RACE, crankState.exhaustMode)

        var peakRpm = 0f
        repeat(45) {
            val s = physics.step(VehicleTelemetry(shifter = ShifterPosition.PARK), 0.02f)
            if (s.rpm > peakRpm) peakRpm = s.rpm
        }
        assertTrue("Expected cold-start flare above idle + 400 RPM, got $peakRpm", peakRpm > EngineProfile.V8_MUSCLE.idleRpm + 400f)
    }

    @Test
    fun automaticTransmission_upshiftsAsSpeedIncreases() {
        val physics = VirtualEnginePhysics(EngineProfile.V8_MUSCLE)
        var state = physics.step(VehicleTelemetry(speedKmh = 0f, throttlePercent = 0f, shifter = ShifterPosition.DRIVE), 0.02f)
        assertEquals(1, state.gear)

        // Accelerate up to 90 km/h at moderate-hard throttle
        for (i in 1..250) {
            val speed = (i / 250f) * 95f
            state = physics.step(
                VehicleTelemetry(speedKmh = speed, throttlePercent = 75f, shifter = ShifterPosition.DRIVE),
                0.02f
            )
        }

        assertTrue("Expected gear > 1 at 95 km/h, got ${state.gear}", state.gear >= 3)
        assertTrue("Expected RPM within idle..maxRpm, got ${state.rpm}", state.rpm in 700f..EngineProfile.V8_MUSCLE.maxRpm)
    }

    @Test
    fun normalMode_calmDriving_upshiftsAround2500To3000RpmAndCruisesRealisticRpm() {
        val physics = VirtualEnginePhysics(EngineProfile.V8_MUSCLE)
        physics.setExhaustMode(ExhaustMode.NORMAL)

        var prevGear = 1
        var prevRpm = EngineProfile.V8_MUSCLE.idleRpm
        val upshiftRpms = mutableListOf<Float>()
        var state = physics.step(VehicleTelemetry(speedKmh = 0f, throttlePercent = 25f, shifter = ShifterPosition.DRIVE), 0.02f)

        // Smooth acceleration from 0 to 120 km/h at 25% calm throttle over 10s
        for (i in 1..500) {
            val speed = (i / 500f) * 120f
            state = physics.step(
                VehicleTelemetry(speedKmh = speed, throttlePercent = 25f, shifter = ShifterPosition.DRIVE),
                0.02f
            )
            if (state.gear > prevGear) {
                upshiftRpms.add(prevRpm)
            }
            prevGear = state.gear
            prevRpm = state.rpm
        }

        // Hold steady 120 km/h cruise so speed/RPM smoothing settles in 6th gear
        repeat(60) {
            state = physics.step(
                VehicleTelemetry(speedKmh = 120f, throttlePercent = 25f, shifter = ShifterPosition.DRIVE),
                0.02f
            )
        }

        assertTrue("Expected upshifts during 0..120 km/h, got $upshiftRpms", upshiftRpms.size >= 4)
        for (shiftRpm in upshiftRpms) {
            assertTrue("Expected calm upshift in 2400..3150 RPM, got $shiftRpm", shiftRpm in 2400f..3150f)
        }
        assertEquals("Expected 6th gear cruising at 120 km/h", 6, state.gear)
        assertTrue("Expected 120 km/h 6th gear RPM in 2500..2850, got ${state.rpm}", state.rpm in 2500f..2850f)
    }

    @Test
    fun raceMode_fullThrottle_holdsPastRedlineAndCapsAtMaxRpm() {
        val physics = VirtualEnginePhysics(EngineProfile.V8_MUSCLE)
        physics.setExhaustMode(ExhaustMode.RACE)

        var peakRpmBeforeShift = 0f
        var prevGear = 1
        var prevRpm = EngineProfile.V8_MUSCLE.idleRpm
        var state = physics.step(VehicleTelemetry(speedKmh = 0f, throttlePercent = 100f, shifter = ShifterPosition.DRIVE), 0.02f)

        for (i in 1..500) {
            val speed = (i / 500f) * 140f
            state = physics.step(
                VehicleTelemetry(speedKmh = speed, throttlePercent = 100f, shifter = ShifterPosition.DRIVE),
                0.02f
            )
            if (state.gear > prevGear && prevRpm > peakRpmBeforeShift) {
                peakRpmBeforeShift = prevRpm
            }
            assertTrue("RPM exceeded maxRpm (${EngineProfile.V8_MUSCLE.maxRpm}): ${state.rpm}", state.rpm <= EngineProfile.V8_MUSCLE.maxRpm)
            prevGear = state.gear
            prevRpm = state.rpm
        }

        assertTrue("Expected aggressive RACE shift above 6000 RPM redline, got $peakRpmBeforeShift", peakRpmBeforeShift > 6000f)

        // Also check Park free-revving reaches redline zone cleanly without exceeding 7000 RPM
        physics.reset()
        repeat(100) {
            state = physics.step(VehicleTelemetry(speedKmh = 0f, throttlePercent = 100f, shifter = ShifterPosition.PARK), 0.02f)
            assertTrue("Free-rev RPM exceeded maxRpm: ${state.rpm}", state.rpm <= EngineProfile.V8_MUSCLE.maxRpm)
        }
        assertTrue("Expected Park full-throttle rev > 6000 RPM, got ${state.rpm}", state.rpm > 6000f)
    }

    @Test
    fun parkAndNeutral_allowFreeRevvingWithoutMoving() {
        val physics = VirtualEnginePhysics(EngineProfile.I4_TURBO)
        var state = physics.step(VehicleTelemetry(speedKmh = 0f, throttlePercent = 0f, shifter = ShifterPosition.PARK), 0.02f)

        for (i in 1..60) {
            state = physics.step(
                VehicleTelemetry(speedKmh = 0f, throttlePercent = 100f, shifter = ShifterPosition.PARK),
                0.02f
            )
        }

        assertEquals(1, state.gear)
        assertTrue("Expected free-rev RPM > 4500 in Park, got ${state.rpm}", state.rpm > 4500f)
    }

    @Test
    fun manualMode_respectsManualUpshiftAndDownshift() {
        val physics = VirtualEnginePhysics(EngineProfile.V8_MUSCLE)
        physics.setManualMode(true)
        var state = physics.step(VehicleTelemetry(speedKmh = 35f, throttlePercent = 40f, shifter = ShifterPosition.DRIVE), 0.02f)
        assertEquals(1, state.gear)

        physics.shiftUp()
        state = physics.step(VehicleTelemetry(speedKmh = 35f, throttlePercent = 40f, shifter = ShifterPosition.DRIVE), 0.02f)
        assertEquals(2, state.gear)

        physics.shiftDown()
        state = physics.step(VehicleTelemetry(speedKmh = 35f, throttlePercent = 40f, shifter = ShifterPosition.DRIVE), 0.02f)
        assertEquals(1, state.gear)
    }
}
