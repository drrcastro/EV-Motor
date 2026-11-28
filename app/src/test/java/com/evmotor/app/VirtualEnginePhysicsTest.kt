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
        assertTrue("Expected RPM within idle..redline, got ${state.rpm}", state.rpm in 700f..EngineProfile.V8_MUSCLE.redlineRpm)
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
