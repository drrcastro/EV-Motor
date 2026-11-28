package com.evmotor.app

import com.evmotor.app.audio.SoundPackManifestParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SoundPackManifestTest {

    @Test
    fun bundledPackManifests_existAndSpecifyDistinctPitchCalibration() {
        val packsDir = File("src/main/assets/soundpacks")
        if (!packsDir.exists()) return

        val dirs = packsDir.listFiles()?.filter { it.isDirectory }.orEmpty()
        assertEquals(4, dirs.size)

        val sensitivities = mutableMapOf<String, Double>()
        for (d in dirs) {
            val manifestFile = File(d, "pack.json")
            assertTrue("Missing pack.json in ${d.name}", manifestFile.exists())
            val text = manifestFile.readText()
            assertTrue("${d.name} missing onLoad", text.contains("\"onLoad\""))
            val match = Regex("\"pitchSensitivity\"\\s*:\\s*([0-9.]+)").find(text)
            assertTrue("${d.name} missing pitchSensitivity", match != null)
            sensitivities[d.name] = match!!.groupValues[1].toDouble()
        }

        assertEquals(1.0, sensitivities["gt_sport_pro"]!!, 0.001)
        assertEquals(0.55, sensitivities["mustang_v8"]!!, 0.001)
        assertEquals(0.72, sensitivities["nissan_gtr"]!!, 0.001)
        assertEquals(0.90, sensitivities["porsche_911"]!!, 0.001)
    }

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
