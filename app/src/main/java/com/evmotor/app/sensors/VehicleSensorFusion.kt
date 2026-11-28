package com.evmotor.app.sensors

import com.evmotor.app.model.ShifterPosition
import com.evmotor.app.model.VehicleTelemetry
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class SensorFusionSnapshot(
    val telemetry: VehicleTelemetry = VehicleTelemetry(),
    val gpsSpeedKmh: Float = 0f,
    val hasGpsFix: Boolean = false,
    val gpsAccuracyM: Float = 0f,
    val forwardAccelG: Float = 0f,
    val lateralAccelG: Float = 0f,
    val isCalibrated: Boolean = false,
    val isCalibrating: Boolean = false,
    val axisInverted: Boolean = false
)

/**
 * Pure Kotlin 100 Hz complementary sensor fusion combining:
 * - 3D mount-agnostic gravity projection (isolates horizontal road plane, rejects potholes & cornering)
 * - 50-100 Hz linear acceleration integration for instant (<35 ms) throttle/brake & speed response
 * - 1 Hz GPS drift correction + Zero-Velocity Update (ZUPT) at stops
 * - Hybrid OBD2 extrapolation to bridge slow ELM327 polling/CAN gaps
 */
class VehicleSensorFusion {
    private var ux = 0f
    private var uy = 1f
    private var uz = 0f

    // Default forward vector (-Z projected onto horizontal plane)
    private var fx = 0f
    private var fy = 0f
    private var fz = -1f

    // Orthogonal lateral axis (forward x up)
    private var rx = 1f
    private var ry = 0f
    private var rz = 0f

    private var filteredFwdAccel = 0f
    private var filteredLatAccel = 0f
    private var zeroBias = 0f
    private var fusedSpeedMs = 0f

    private var gpsSpeedMs = 0f
    private var hasGpsFix = false
    private var gpsAccuracyM = 0f
    private var lastGpsSpeedMs = 0f
    private var lastGpsTimeMs = 0L

    private var stationaryTimerSec = 0f
    private var isCalibrated = false
    private var isCalibrating = false
    private var axisInverted = false
    private var maxAccelG = 0.38f

    private var calAccumX = 0f
    private var calAccumY = 0f
    private var calAccumZ = 0f
    private var calSampleCount = 0
    private var calElapsedSec = 0f

    @Synchronized
    fun reset() {
        filteredFwdAccel = 0f
        filteredLatAccel = 0f
        zeroBias = 0f
        fusedSpeedMs = 0f
        gpsSpeedMs = 0f
        hasGpsFix = false
        gpsAccuracyM = 0f
        lastGpsSpeedMs = 0f
        lastGpsTimeMs = 0L
        stationaryTimerSec = 0f
        isCalibrating = false
        calAccumX = 0f
        calAccumY = 0f
        calAccumZ = 0f
        calSampleCount = 0
        calElapsedSec = 0f
    }

    @Synchronized
    fun setMaxAccelG(g: Float) {
        maxAccelG = g.coerceIn(0.22f, 0.65f)
    }

    @Synchronized
    fun getMaxAccelG(): Float = maxAccelG

    @Synchronized
    fun startCalibration() {
        isCalibrating = true
        isCalibrated = false
        axisInverted = false
        calAccumX = 0f
        calAccumY = 0f
        calAccumZ = 0f
        calSampleCount = 0
        calElapsedSec = 0f
    }

    @Synchronized
    fun toggleInvertAxis() {
        axisInverted = !axisInverted
        filteredFwdAccel = -filteredFwdAccel
        zeroBias = -zeroBias
    }

    @Synchronized
    fun onGravitySample(gx: Float, gy: Float, gz: Float) {
        val mag = sqrt(gx * gx + gy * gy + gz * gz)
        if (mag < 2.0f) return

        val nx = gx / mag
        val ny = gy / mag
        val nz = gz / mag

        val alpha = 0.15f
        val sux = ux + (nx - ux) * alpha
        val suy = uy + (ny - uy) * alpha
        val suz = uz + (nz - uz) * alpha
        val uMag = sqrt(sux * sux + suy * suy + suz * suz).coerceAtLeast(1e-4f)
        ux = sux / uMag
        uy = suy / uMag
        uz = suz / uMag

        if (!isCalibrated) {
            deriveDefaultForwardAxis()
        } else {
            reorthogonalizeAxes()
        }
    }

    @Synchronized
    fun onLinearAccelerationSample(ax: Float, ay: Float, az: Float, dtSec: Float) {
        val dt = dtSec.coerceIn(0.002f, 0.08f)

        // Remove vertical bump component along gravity vector
        val dotUp = ax * ux + ay * uy + az * uz
        val hx = ax - dotUp * ux
        val hy = ay - dotUp * uy
        val hz = az - dotUp * uz

        if (isCalibrating) {
            calElapsedSec += dt
            val horizMag = sqrt(hx * hx + hy * hy + hz * hz)
            if (horizMag > 1.05f) {
                calAccumX += hx
                calAccumY += hy
                calAccumZ += hz
                calSampleCount++
            }
            if (calSampleCount >= 12 || (calElapsedSec >= 0.35f && calSampleCount >= 5)) {
                val accMag = sqrt(calAccumX * calAccumX + calAccumY * calAccumY + calAccumZ * calAccumZ)
                if (accMag > 0.5f) {
                    fx = calAccumX / accMag
                    fy = calAccumY / accMag
                    fz = calAccumZ / accMag
                    reorthogonalizeAxes()
                    isCalibrated = true
                }
                isCalibrating = false
            }
        }

        val sign = if (axisInverted) -1f else 1f
        val rawFwd = (hx * fx + hy * fy + hz * fz) * sign
        val rawLat = hx * rx + hy * ry + hz * rz

        // ~4.5 Hz low-pass filter rejects road jitter while keeping <35 ms launch response
        val alpha = 1f - exp((-28f * dt).toDouble()).toFloat()
        filteredFwdAccel += (rawFwd - filteredFwdAccel) * alpha
        filteredLatAccel += (rawLat - filteredLatAccel) * alpha
    }

    @Synchronized
    fun onGpsSpeed(speedMs: Float, accuracyM: Float, nowMs: Long) {
        if (accuracyM > 35f && accuracyM > 0f) return
        val cleanSpeed = speedMs.coerceIn(0f, 65f)
        gpsSpeedMs = cleanSpeed
        gpsAccuracyM = accuracyM
        hasGpsFix = true

        // Complementary correction: stronger pull near zero speed
        val gain = if (cleanSpeed < 0.6f) 0.60f else 0.35f
        fusedSpeedMs += (cleanSpeed - fusedSpeedMs) * gain
        fusedSpeedMs = max(0f, fusedSpeedMs)

        // Auto-detect axis sign if user clearly accelerated forward and GPS rose while sensor showed negative
        if (lastGpsTimeMs > 0L && nowMs - lastGpsTimeMs in 400L..2500L) {
            val gpsDelta = cleanSpeed - lastGpsSpeedMs
            if (gpsDelta > 1.8f && filteredFwdAccel < -0.8f && !isCalibrated) {
                axisInverted = !axisInverted
                filteredFwdAccel = -filteredFwdAccel
                zeroBias = -zeroBias
                isCalibrated = true
            }
        }
        lastGpsSpeedMs = cleanSpeed
        lastGpsTimeMs = nowMs
    }

    @Synchronized
    fun step(dtSec: Float, nowMs: Long): SensorFusionSnapshot {
        val dt = dtSec.coerceIn(0.001f, 0.08f)
        val netAccel = filteredFwdAccel - zeroBias

        // Integrate longitudinal acceleration between GPS updates
        fusedSpeedMs = max(0f, fusedSpeedMs + netAccel * dt)

        // Zero-Velocity Update (ZUPT) when vehicle is stopped
        val gpsIndicatesStopped = !hasGpsFix || gpsSpeedMs < 0.65f
        if (gpsIndicatesStopped && abs(netAccel) < 0.28f) {
            stationaryTimerSec += dt
            if (stationaryTimerSec > 1.2f) {
                fusedSpeedMs = 0f
                // Slowly adapt out steady mount tilt bias at rest
                zeroBias += (filteredFwdAccel - zeroBias) * min(0.06f, dt * 0.5f)
            }
        } else {
            stationaryTimerSec = 0f
        }

        val speedKmh = (fusedSpeedMs * 3.6f).coerceIn(0f, 220f)
        val accelThrottle = if (netAccel > 0.15f) {
            ((netAccel - 0.10f) / (maxAccelG * 9.81f)) * 100f
        } else {
            0f
        }
        val aeroThrottle = if (netAccel >= -0.35f && speedKmh > 5f) {
            (speedKmh * 0.18f).coerceAtMost(28f)
        } else {
            0f
        }
        val throttlePercent = max(accelThrottle, aeroThrottle).coerceIn(0f, 100f)
        val brakePercent = if (netAccel < -0.65f) {
            (((-netAccel) - 0.65f) / 4.5f * 100f).coerceIn(0f, 100f)
        } else {
            0f
        }

        val telemetry = VehicleTelemetry(
            speedKmh = speedKmh,
            throttlePercent = throttlePercent,
            brakePercent = brakePercent,
            shifter = ShifterPosition.DRIVE,
            timestampMs = nowMs
        )

        return SensorFusionSnapshot(
            telemetry = telemetry,
            gpsSpeedKmh = gpsSpeedMs * 3.6f,
            hasGpsFix = hasGpsFix,
            gpsAccuracyM = gpsAccuracyM,
            forwardAccelG = netAccel / 9.81f,
            lateralAccelG = filteredLatAccel / 9.81f,
            isCalibrated = isCalibrated,
            isCalibrating = isCalibrating,
            axisInverted = axisInverted
        )
    }

    /**
     * Bridges slow OBD2 polling/CAN gaps using 100 Hz linear acceleration dead-reckoning
     * and injects G-force braking detection when CAN brake frames aren't polled.
     */
    @Synchronized
    fun fuseWithObd(
        obd: VehicleTelemetry,
        obdAgeMs: Long,
        @Suppress("UNUSED_PARAMETER") dtSec: Float,
        nowMs: Long
    ): VehicleTelemetry {
        val netAccel = filteredFwdAccel - zeroBias
        val ageSec = obdAgeMs.coerceIn(0L, 450L) / 1000f
        val extrapolatedSpeed = if (obd.speedKmh > 0.5f || netAccel > 0.45f) {
            max(0f, obd.speedKmh + netAccel * 3.6f * ageSec).coerceIn(0f, 220f)
        } else {
            obd.speedKmh
        }

        val sensorBrake = if (netAccel < -0.75f) {
            (((-netAccel) - 0.75f) / 4.5f * 100f).coerceIn(0f, 100f)
        } else {
            0f
        }
        val fusedBrake = max(obd.brakePercent, sensorBrake)

        val fusedThrottle = if (obdAgeMs > 120L && netAccel > 0.35f) {
            val leadThrottle = ((netAccel - 0.20f) / (maxAccelG * 9.81f) * 100f).coerceIn(0f, 100f)
            max(obd.throttlePercent, leadThrottle * 0.85f)
        } else {
            obd.throttlePercent
        }

        return obd.copy(
            speedKmh = extrapolatedSpeed,
            throttlePercent = fusedThrottle,
            brakePercent = fusedBrake,
            timestampMs = nowMs
        )
    }

    private fun deriveDefaultForwardAxis() {
        // Project phone -Z (0, 0, -1) onto plane perpendicular to gravity (ux, uy, uz)
        var px = uz * ux
        var py = uz * uy
        var pz = uz * uz - 1f
        var mag = sqrt(px * px + py * py + pz * pz)
        if (mag < 0.15f) {
            // Phone is nearly flat: project phone +Y (0, 1, 0) instead
            px = -uy * ux
            py = 1f - uy * uy
            pz = -uy * uz
            mag = sqrt(px * px + py * py + pz * pz).coerceAtLeast(1e-4f)
        }
        fx = px / mag
        fy = py / mag
        fz = pz / mag
        reorthogonalizeAxes()
    }

    private fun reorthogonalizeAxes() {
        val dot = fx * ux + fy * uy + fz * uz
        var px = fx - dot * ux
        var py = fy - dot * uy
        var pz = fz - dot * uz
        val mag = sqrt(px * px + py * py + pz * pz)
        if (mag < 1e-4f) {
            deriveDefaultForwardAxis()
            return
        }
        fx = px / mag
        fy = py / mag
        fz = pz / mag

        // Right = Forward x Up
        rx = fy * uz - fz * uy
        ry = fz * ux - fx * uz
        rz = fx * uy - fy * ux
    }
}
