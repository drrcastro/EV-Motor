package com.evmotor.app.audio

import com.evmotor.app.model.EngineProfile

enum class SoundPackSource {
    ASSET,
    USER_IMPORTED,
    SYNTH_FALLBACK
}

data class SampleEntry(
    val rpm: Float,
    val relativePath: String
)

/**
 * Metadata and sample map for either a built-in multi-sample WAV pack,
 * a user-imported .zip Sound Pack, or a fallback procedural synth preset.
 */
data class SoundPackDescriptor(
    val id: String,
    val name: String,
    val subtitle: String,
    val sourceType: SoundPackSource,
    val basePath: String,
    val engineProfile: EngineProfile,
    val onLoadEntries: List<SampleEntry> = emptyList(),
    val offLoadEntries: List<SampleEntry> = emptyList(),
    val throttleOpenPath: String? = null,
    val redlinePath: String? = null,
    val burblePath: String? = null,
    val deHissCutoffHz: Float = 0f,
    val pitchSensitivity: Float = 1.0f
) {
    val totalWavCount: Int
        get() = onLoadEntries.size + offLoadEntries.size +
            (if (throttleOpenPath != null) 1 else 0) +
            (if (redlinePath != null) 1 else 0) +
            (if (burblePath != null) 1 else 0)

    val hasDualLoadLayers: Boolean
        get() = onLoadEntries.isNotEmpty() && offLoadEntries.isNotEmpty()

    val badgeLabel: String
        get() = when (sourceType) {
            SoundPackSource.SYNTH_FALLBACK -> "SYNTH"
            SoundPackSource.USER_IMPORTED -> "CUSTOM $totalWavCount WAV"
            SoundPackSource.ASSET -> if (totalWavCount >= 10) "$totalWavCount WAV" else "REAL WAV"
        }
}

class LoadedSampleClip(
    val rpm: Float,
    val samples: FloatArray,
    val sampleRate: Int
)

class LoadedSoundBank(
    val descriptor: SoundPackDescriptor,
    val onLoadClips: List<LoadedSampleClip>,
    val offLoadClips: List<LoadedSampleClip>,
    val throttleOpenClip: LoadedSampleClip?,
    val redlineClip: LoadedSampleClip?,
    val burbleClip: LoadedSampleClip? = null
)
