package com.evmotor.app

import com.evmotor.app.audio.SoundPackManifestParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SoundPackManifestTest {

    @Test
    fun bundledPackManifests_existAndSpecifyCleanCalibration() {
        val packsDir = File("src/main/assets/soundpacks")
        if (!packsDir.exists()) return

        val dirs = packsDir.listFiles()?.filter { it.isDirectory }.orEmpty()
        assertEquals(1, dirs.size)
        assertEquals("gt_sport_pro", dirs[0].name)

        val manifestFile = File(dirs[0], "pack.json")
        assertTrue("Missing pack.json in gt_sport_pro", manifestFile.exists())
        val text = manifestFile.readText()
        assertTrue("gt_sport_pro missing onLoad", text.contains("\"onLoad\""))
        assertTrue("gt_sport_pro missing offLoad", text.contains("\"offLoad\""))
        val match = Regex("\"pitchSensitivity\"\\s*:\\s*([0-9.]+)").find(text)
        assertTrue("gt_sport_pro missing pitchSensitivity", match != null)
        assertEquals(1.0, match!!.groupValues[1].toDouble(), 0.001)

        val redlineMatch = Regex("\"redlineRpm\"\\s*:\\s*([0-9.]+)").find(text)
        assertEquals(6000.0, redlineMatch!!.groupValues[1].toDouble(), 0.01)
        val maxRpmMatch = Regex("\"maxRpm\"\\s*:\\s*([0-9.]+)").find(text)
        assertEquals(7000.0, maxRpmMatch!!.groupValues[1].toDouble(), 0.01)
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
