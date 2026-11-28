package com.evmotor.app.model

/**
 * Selector gear position from the Nissan Leaf ZE1 CAN bus (0x421) or simulator.
 */
enum class ShifterPosition(val label: String) {
    PARK("P"),
    REVERSE("R"),
    NEUTRAL("N"),
    DRIVE("D"),
    ECO("B/ECO"),
    UNKNOWN("?")
}

/**
 * Real-time vehicle telemetry normalized across OBD2 CAN frames and the built-in simulator.
 */
data class VehicleTelemetry(
    val speedKmh: Float = 0f,
    val throttlePercent: Float = 0f,
    val brakePercent: Float = 0f,
    val shifter: ShifterPosition = ShifterPosition.DRIVE,
    val timestampMs: Long = 0L
)
