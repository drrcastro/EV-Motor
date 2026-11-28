package com.evmotor.app

import com.evmotor.app.audio.SoundPackManifestParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundPackManifestTest {

    @Test
    fun autoDiscoverFromPaths_separatesOnLoadOffLoadAndSpecialClips() {
        val descriptor = SoundPackManifestParser.autoDiscoverFromPaths(
            packId = "ferrari_v8",
            packName = "Ferrari V8",
            relativeWavPaths = listOf(
                "exh/3500.wav",
                "exh/1200.wav",
                "eng/1500.wav",
                "eng/4200.wav",
                "Intake_Throttle_Open.wav",
                "Exhaust_Redline.wav"
            ),
            basePath = "/tmp/ferrari_v8"
        )

        assertEquals(2, descriptor.onLoadEntries.size)
        assertEquals(1200f, descriptor.onLoadEntries[0].rpm, 0.01f)
        assertEquals(3500f, descriptor.onLoadEntries[1].rpm, 0.01f)

        assertEquals(2, descriptor.offLoadEntries.size)
        assertEquals(1500f, descriptor.offLoadEntries[0].rpm, 0.01f)
        assertEquals(4200f, descriptor.offLoadEntries[1].rpm, 0.01f)

        assertEquals("Intake_Throttle_Open.wav", descriptor.throttleOpenPath)
        assertEquals("Exhaust_Redline.wav", descriptor.redlinePath)
        assertTrue(descriptor.hasDualLoadLayers)
    }
}
