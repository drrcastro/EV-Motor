package com.evmotor.app.model

/**
 * Acoustic and transmission configuration for a virtual engine character.
 */
data class EngineProfile(
    val id: String,
    val name: String,
    val subtitle: String,
    val idleRpm: Float,
    val redlineRpm: Float,
    val maxRpm: Float = redlineRpm + 1000f,
    val shiftUpRpmLight: Float,
    val shiftUpRpmHard: Float,
    val shiftDownRpm: Float,
    val gearRatios: List<Float>,
    val finalDrive: Float,
    val firingOrderRatio: Float,
    val subHarmonicWeight: Float,
    val harmonicWeights: FloatArray,
    val baseFilterCutoffHz: Float,
    val loadFilterRangeHz: Float,
    val saturationDrive: Float,
    val exhaustNoiseGain: Float,
    val hasTurbo: Boolean,
    val exhaustPopIntensity: Float
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EngineProfile) return false
        return id == other.id
    }

    override fun hashCode(): Int = id.hashCode()

    companion object {
        val V8_MUSCLE = EngineProfile(
            id = "v8_muscle",
            name = "V8 Muscle",
            subtitle = "6.2L Cross-Plane • Grave & Pulsante",
            idleRpm = 800f,
            redlineRpm = 6000f,
            maxRpm = 7000f,
            shiftUpRpmLight = 2500f,
            shiftUpRpmHard = 6350f,
            shiftDownRpm = 1600f,
            gearRatios = listOf(3.75f, 2.10f, 1.38f, 1.05f, 0.85f, 0.70f),
            finalDrive = 3.85f,
            firingOrderRatio = 4.0f, // 4 firing events per revolution
            subHarmonicWeight = 0.52f, // Pronounced half-order cross-plane rumble
            harmonicWeights = floatArrayOf(1.0f, 0.78f, 0.45f, 0.34f, 0.18f, 0.10f),
            baseFilterCutoffHz = 280f,
            loadFilterRangeHz = 1650f,
            saturationDrive = 2.6f,
            exhaustNoiseGain = 0.18f,
            hasTurbo = false,
            exhaustPopIntensity = 0.85f
        )

        val I4_TURBO = EngineProfile(
            id = "i4_turbo",
            name = "4 Cil. Turbo",
            subtitle = "2.0T Desportivo • Turbo & BOV",
            idleRpm = 800f,
            redlineRpm = 6000f,
            maxRpm = 7000f,
            shiftUpRpmLight = 2500f,
            shiftUpRpmHard = 6350f,
            shiftDownRpm = 1600f,
            gearRatios = listOf(3.75f, 2.10f, 1.38f, 1.05f, 0.85f, 0.70f),
            finalDrive = 3.85f,
            firingOrderRatio = 2.0f, // 2 firing events per revolution
            subHarmonicWeight = 0.18f,
            harmonicWeights = floatArrayOf(1.0f, 0.92f, 0.52f, 0.42f, 0.24f, 0.14f),
            baseFilterCutoffHz = 340f,
            loadFilterRangeHz = 2200f,
            saturationDrive = 2.2f,
            exhaustNoiseGain = 0.22f,
            hasTurbo = true,
            exhaustPopIntensity = 0.70f
        )

        val V10_EXOTIC = EngineProfile(
            id = "v10_exotic",
            name = "V10 F1",
            subtitle = "5.2L Atmosférico • Agudo & 7000 RPM",
            idleRpm = 800f,
            redlineRpm = 6000f,
            maxRpm = 7000f,
            shiftUpRpmLight = 2500f,
            shiftUpRpmHard = 6350f,
            shiftDownRpm = 1600f,
            gearRatios = listOf(3.75f, 2.10f, 1.38f, 1.05f, 0.85f, 0.70f),
            finalDrive = 3.85f,
            firingOrderRatio = 5.0f, // 5 firing events per revolution
            subHarmonicWeight = 0.10f,
            harmonicWeights = floatArrayOf(1.0f, 0.72f, 0.65f, 0.48f, 0.36f, 0.25f, 0.16f),
            baseFilterCutoffHz = 450f,
            loadFilterRangeHz = 3400f,
            saturationDrive = 1.9f,
            exhaustNoiseGain = 0.15f,
            hasTurbo = false,
            exhaustPopIntensity = 0.45f
        )

        val EV_SCIFI = EngineProfile(
            id = "ev_scifi",
            name = "EV Futurista",
            subtitle = "Turbina Harmónica • Estilo N Active",
            idleRpm = 800f,
            redlineRpm = 6000f,
            maxRpm = 7000f,
            shiftUpRpmLight = 2500f,
            shiftUpRpmHard = 6350f,
            shiftDownRpm = 1600f,
            gearRatios = listOf(3.75f, 2.10f, 1.38f, 1.05f, 0.85f, 0.70f),
            finalDrive = 3.85f,
            firingOrderRatio = 3.0f,
            subHarmonicWeight = 0.05f,
            harmonicWeights = floatArrayOf(1.0f, 0.45f, 0.28f, 0.18f, 0.10f),
            baseFilterCutoffHz = 520f,
            loadFilterRangeHz = 2800f,
            saturationDrive = 1.15f,
            exhaustNoiseGain = 0.06f,
            hasTurbo = true,
            exhaustPopIntensity = 0.0f
        )

        val ALL: List<EngineProfile> = listOf(V8_MUSCLE, I4_TURBO, V10_EXOTIC, EV_SCIFI)
    }
}
