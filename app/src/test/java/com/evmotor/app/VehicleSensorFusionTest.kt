package com.evmotor.app

import com.evmotor.app.model.ShifterPosition
import com.evmotor.app.model.VehicleTelemetry
import com.evmotor.app.sensors.VehicleSensorFusion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VehicleSensorFusionTest {

    @Test
    fun sensorFusion_acceleratesFastAndRejectsBumpsAndCornering() {
        val fusion = VehicleSensorFusion()
        // Phone upright in mount: gravity along +Y
        fusion.onGravitySample(0f, 9.81f, 0f)

        // Pure vertical bump (+4 m/s^2 on Y) and lateral cornering (+3.5 m/s^2 on X) should NOT rev
        repeat(15) {
            fusion.onLinearAccelerationSample(3.5f, 4.0f, 0f, 0.02f)
            fusion.step(0.02f, it * 20L)
        }
        val bumpSnap = fusion.step(0.02f, 400L)
        assertTrue("Expected near-zero speed from vertical/lateral G, got ${bumpSnap.telemetry.speedKmh}", bumpSnap.telemetry.speedKmh < 1.5f)
        assertTrue("Expected near-zero throttle from cornering, got ${bumpSnap.telemetry.throttlePercent}", bumpSnap.telemetry.throttlePercent < 5f)

        // Forward launch along -Z (2.8 m/s^2)
        repeat(30) {
            fusion.onLinearAccelerationSample(0f, 0f, -2.8f, 0.02f)
            fusion.step(0.02f, 500L + it * 20L)
        }
        val launchSnap = fusion.step(0.02f, 1200L)
        assertTrue("Expected positive speed after forward acceleration, got ${launchSnap.telemetry.speedKmh}", launchSnap.telemetry.speedKmh > 4f)
        assertTrue("Expected high throttle estimate, got ${launchSnap.telemetry.throttlePercent}", launchSnap.telemetry.throttlePercent > 45f)
        assertEquals(0f, launchSnap.telemetry.brakePercent, 0.01f)
    }

    @Test
    fun sensorFusion_detectsBrakingGAndClampsAtZeroOnZupt() {
        val fusion = VehicleSensorFusion()
        fusion.onGravitySample(0f, 9.81f, 0f)
        fusion.onGpsSpeed(15.0f, 5f, 100L) // 54 km/h

        // Strong braking (-3.2 m/s^2 along forward -Z -> +3.2 on +Z)
        repeat(20) {
            fusion.onLinearAccelerationSample(0f, 0f, 3.2f, 0.02f)
            fusion.step(0.02f, 200L + it * 20L)
        }
        val brakeSnap = fusion.step(0.02f, 700L)
        assertTrue("Expected brake detection > 30%, got ${brakeSnap.telemetry.brakePercent}", brakeSnap.telemetry.brakePercent > 30f)

        // Stop at traffic light -> GPS near 0 & tiny noise -> ZUPT clamps speed to 0
        fusion.onGpsSpeed(0.1f, 5f, 1000L)
        repeat(80) {
            fusion.onLinearAccelerationSample(0f, 0f, 0.02f, 0.02f)
            fusion.step(0.02f, 1100L + it * 20L)
        }
        val stoppedSnap = fusion.step(0.02f, 3000L)
        assertEquals(0f, stoppedSnap.telemetry.speedKmh, 0.01f)
    }

    @Test
    fun sensorFusion_calibrationAndAxisInversionWork() {
        val fusion = VehicleSensorFusion()
        // Tilted mount: gravity (0, 8.5, 4.9)
        fusion.onGravitySample(0f, 8.5f, 4.9f)
        fusion.startCalibration()

        // Accelerate along phone +X (sideways landscape mount!)
        repeat(15) {
            fusion.onLinearAccelerationSample(2.4f, 0f, 0f, 0.02f)
            fusion.step(0.02f, it * 20L)
        }
        val calSnap = fusion.step(0.02f, 500L)
        assertTrue("Expected calibration to complete", calSnap.isCalibrated)
        assertFalse(calSnap.isCalibrating)
        assertTrue("Expected positive forward G after calibrating to +X, got ${calSnap.forwardAccelG}", calSnap.forwardAccelG > 0.15f)

        fusion.toggleInvertAxis()
        val invertedSnap = fusion.step(0.02f, 520L)
        assertTrue(invertedSnap.axisInverted)
        assertTrue("Expected flipped sign after invert, got ${invertedSnap.forwardAccelG}", invertedSnap.forwardAccelG < -0.15f)
    }

    @Test
    fun hybridObdFusion_extrapolatesSpeedAndDetectsBrakingG() {
        val fusion = VehicleSensorFusion()
        fusion.onGravitySample(0f, 9.81f, 0f)

        // Simulate 2.5 m/s^2 acceleration while OBD frame is 300 ms old
        repeat(20) {
            fusion.onLinearAccelerationSample(0f, 0f, -2.5f, 0.02f)
        }
        val staleObd = VehicleTelemetry(
            speedKmh = 40f,
            throttlePercent = 10f,
            brakePercent = 0f,
            shifter = ShifterPosition.DRIVE
        )
        val fusedAccel = fusion.fuseWithObd(staleObd, obdAgeMs = 300L, dtSec = 0.02f, nowMs = 1000L)
        assertTrue("Expected extrapolated speed > 40 km/h, got ${fusedAccel.speedKmh}", fusedAccel.speedKmh > 41.5f)
        assertTrue("Expected accelerometer throttle lead > 10%, got ${fusedAccel.throttlePercent}", fusedAccel.throttlePercent > 25f)

        // Simulate hard braking G while CAN 0x292 brake wasn't polled (brakePercent=0 in OBD)
        repeat(25) {
            fusion.onLinearAccelerationSample(0f, 0f, 3.0f, 0.02f)
        }
        val fusedBrake = fusion.fuseWithObd(staleObd, obdAgeMs = 50L, dtSec = 0.02f, nowMs = 1500L)
        assertTrue("Expected hybrid brake detection > 25%, got ${fusedBrake.brakePercent}", fusedBrake.brakePercent > 25f)
    }
}
