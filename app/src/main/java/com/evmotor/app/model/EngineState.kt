package com.evmotor.app.model

/**
 * Snapshot of the virtual drivetrain and acoustic modulation state computed at ~100 Hz.
 */
data class EngineState(
    val rpm: Float = 750f,
    val gear: Int = 1,
    val load: Float = 0f,
    val speedKmh: Float = 0f,
    val throttlePercent: Float = 0f,
    val brakePercent: Float = 0f,
    val shifter: ShifterPosition = ShifterPosition.DRIVE,
    val isShiftCut: Boolean = false,
    val isRevMatching: Boolean = false,
    val turboBoost: Float = 0f,
    val popTrigger: Float = 0f,
    val manualMode: Boolean = false
)
