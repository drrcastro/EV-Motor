package com.evmotor.app.sensors

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import com.evmotor.app.model.VehicleTelemetry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Android hardware wrapper streaming Linear Acceleration + Gravity + GPS into [VehicleSensorFusion].
 */
class PhoneSensorManager(context: Context) : SensorEventListener, LocationListener {
    private val appContext = context.applicationContext
    private val sensorManager = appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val locationManager = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager

    private val fusion = VehicleSensorFusion()

    private val _snapshot = MutableStateFlow(SensorFusionSnapshot())
    val snapshot: StateFlow<SensorFusionSnapshot> = _snapshot.asStateFlow()

    private var sensorsRegistered = false
    private var gpsRegistered = false
    private var lastAccelNs = 0L
    private var usingFallbackAccel = false
    private val fallbackGravity = FloatArray(3)

    fun hasMotionSensors(): Boolean {
        val sm = sensorManager ?: return false
        return sm.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION) != null ||
            sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null
    }

    @SuppressLint("MissingPermission")
    fun start(needGps: Boolean) {
        val sm = sensorManager
        if (sm != null && !sensorsRegistered) {
            lastAccelNs = 0L
            val linear = sm.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
            val accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            val gravity = sm.getDefaultSensor(Sensor.TYPE_GRAVITY)

            if (linear != null) {
                usingFallbackAccel = false
                sm.registerListener(this, linear, SensorManager.SENSOR_DELAY_GAME)
            } else if (accel != null) {
                usingFallbackAccel = true
                sm.registerListener(this, accel, SensorManager.SENSOR_DELAY_GAME)
            }
            if (gravity != null) {
                sm.registerListener(this, gravity, SensorManager.SENSOR_DELAY_GAME)
            }
            sensorsRegistered = true
        }

        val lm = locationManager
        if (needGps && lm != null && !gpsRegistered) {
            var registeredAny = false
            try {
                if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                    lm.requestLocationUpdates(
                        LocationManager.GPS_PROVIDER,
                        250L,
                        0f,
                        this,
                        Looper.getMainLooper()
                    )
                    registeredAny = true
                }
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S &&
                    lm.allProviders.contains(LocationManager.FUSED_PROVIDER)
                ) {
                    lm.requestLocationUpdates(
                        LocationManager.FUSED_PROVIDER,
                        250L,
                        0f,
                        this,
                        Looper.getMainLooper()
                    )
                    registeredAny = true
                }
            } catch (_: SecurityException) {
                // Handled gracefully by UI permission prompt
            } catch (_: IllegalArgumentException) {
                // Provider unavailable on emulator/device
            }
            gpsRegistered = registeredAny
        } else if (!needGps && gpsRegistered) {
            stopGpsOnly()
        }
    }

    fun stop() {
        if (sensorsRegistered) {
            sensorManager?.unregisterListener(this)
            sensorsRegistered = false
        }
        stopGpsOnly()
        fusion.reset()
        _snapshot.value = SensorFusionSnapshot()
    }

    private fun stopGpsOnly() {
        if (gpsRegistered) {
            try {
                locationManager?.removeUpdates(this)
            } catch (_: SecurityException) {
                // Ignore
            }
            gpsRegistered = false
        }
    }

    fun step(dtSec: Float, nowMs: Long): SensorFusionSnapshot {
        val next = fusion.step(dtSec, nowMs)
        _snapshot.value = next
        return next
    }

    fun fuseWithObd(
        obd: VehicleTelemetry,
        obdAgeMs: Long,
        dtSec: Float,
        nowMs: Long
    ): VehicleTelemetry {
        val fused = fusion.fuseWithObd(obd, obdAgeMs, dtSec, nowMs)
        _snapshot.value = _snapshot.value.copy(telemetry = fused)
        return fused
    }

    fun startCalibration() = fusion.startCalibration()

    fun toggleInvertAxis() = fusion.toggleInvertAxis()

    fun setMaxAccelG(g: Float) = fusion.setMaxAccelG(g)

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_GRAVITY -> {
                fusion.onGravitySample(event.values[0], event.values[1], event.values[2])
            }

            Sensor.TYPE_LINEAR_ACCELERATION -> {
                val dtSec = computeDtSec(event.timestamp)
                fusion.onLinearAccelerationSample(event.values[0], event.values[1], event.values[2], dtSec)
            }

            Sensor.TYPE_ACCELEROMETER -> {
                if (usingFallbackAccel) {
                    val alpha = 0.8f
                    fallbackGravity[0] = alpha * fallbackGravity[0] + (1f - alpha) * event.values[0]
                    fallbackGravity[1] = alpha * fallbackGravity[1] + (1f - alpha) * event.values[1]
                    fallbackGravity[2] = alpha * fallbackGravity[2] + (1f - alpha) * event.values[2]
                    fusion.onGravitySample(fallbackGravity[0], fallbackGravity[1], fallbackGravity[2])

                    val lx = event.values[0] - fallbackGravity[0]
                    val ly = event.values[1] - fallbackGravity[1]
                    val lz = event.values[2] - fallbackGravity[2]
                    val dtSec = computeDtSec(event.timestamp)
                    fusion.onLinearAccelerationSample(lx, ly, lz, dtSec)
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onLocationChanged(location: Location) {
        if (location.hasSpeed()) {
            val acc = if (location.hasAccuracy()) location.accuracy else 10f
            fusion.onGpsSpeed(location.speed, acc, System.currentTimeMillis())
        }
    }

    @Deprecated("Deprecated in Android API 29")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit

    private fun computeDtSec(timestampNs: Long): Float {
        if (lastAccelNs == 0L) {
            lastAccelNs = timestampNs
            return 0.02f
        }
        val dt = ((timestampNs - lastAccelNs) / 1_000_000_000.0).toFloat().coerceIn(0.002f, 0.08f)
        lastAccelNs = timestampNs
        return dt
    }
}
