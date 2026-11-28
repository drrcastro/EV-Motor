package com.evmotor.app.audio

import android.content.Context
import android.net.Uri
import android.util.Log
import com.evmotor.app.model.EngineProfile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.util.zip.ZipInputStream

/**
 * Pure Kotlin manifest parser & ZIP auto-discovery helper (testable without Android Context).
 */
object SoundPackManifestParser {
    private val DEFAULT_RATIOS = listOf(3.75f, 2.10f, 1.38f, 1.05f, 0.85f, 0.70f)
    private val RPM_REGEX = Regex("(\\d{3,5})")

    fun parseManifestJson(
        jsonString: String,
        idFallback: String,
        sourceType: SoundPackSource,
        basePath: String
    ): SoundPackDescriptor {
        val obj = JSONObject(jsonString)
        val id = obj.optString("id", idFallback).ifBlank { idFallback }
        val name = obj.optString("name", id).ifBlank { id }
        val subtitle = obj.optString("subtitle", "Multi-Sample WAV")

        val idleRpm = obj.optDouble("idleRpm", 800.0).toFloat()
        val redlineRpm = obj.optDouble("redlineRpm", 6000.0).toFloat()
        val maxRpm = obj.optDouble("maxRpm", (redlineRpm + 1000f).toDouble()).toFloat()
            .coerceAtLeast(redlineRpm + 200f)
        val shiftUpLight = obj.optDouble("shiftUpRpmLight", 2500.0).toFloat()
        val shiftUpHard = obj.optDouble("shiftUpRpmHard", 6350.0).toFloat()
        val shiftDown = obj.optDouble("shiftDownRpm", 1600.0).toFloat()
        val finalDrive = obj.optDouble("finalDrive", 3.85).toFloat()
        val hasTurbo = obj.optBoolean("hasTurbo", false)
        val popIntensity = obj.optDouble("exhaustPopIntensity", 0.65).toFloat()
        val deHissCutoffHz = obj.optDouble("deHissCutoffHz", 0.0).toFloat()
        val pitchSensitivity = obj.optDouble("pitchSensitivity", 1.0).toFloat()

        val ratiosArr = obj.optJSONArray("gearRatios")
        val gearRatios = if (ratiosArr != null && ratiosArr.length() > 0) {
            List(ratiosArr.length()) { idx -> ratiosArr.getDouble(idx).toFloat() }
        } else {
            DEFAULT_RATIOS
        }

        val onEntries = parseEntryList(obj.optJSONArray("onLoad"))
        val offEntries = parseEntryList(obj.optJSONArray("offLoad"))
        val throttleOpen = obj.optString("throttleOpen", "").ifBlank { null }
        val redline = obj.optString("redline", "").ifBlank { null }
        val burble = obj.optString("burble", "").ifBlank { null }

        val profile = EngineProfile.V8_MUSCLE.copy(
            id = id,
            name = name,
            subtitle = subtitle,
            idleRpm = idleRpm,
            redlineRpm = redlineRpm,
            maxRpm = maxRpm,
            shiftUpRpmLight = shiftUpLight,
            shiftUpRpmHard = shiftUpHard,
            shiftDownRpm = shiftDown,
            gearRatios = gearRatios,
            finalDrive = finalDrive,
            hasTurbo = hasTurbo,
            exhaustPopIntensity = popIntensity
        )

        return SoundPackDescriptor(
            id = id,
            name = name,
            subtitle = subtitle,
            sourceType = sourceType,
            basePath = basePath,
            engineProfile = profile,
            onLoadEntries = onEntries,
            offLoadEntries = offEntries,
            throttleOpenPath = throttleOpen,
            redlinePath = redline,
            burblePath = burble,
            deHissCutoffHz = deHissCutoffHz,
            pitchSensitivity = pitchSensitivity
        )
    }

    fun autoDiscoverFromPaths(
        packId: String,
        packName: String,
        relativeWavPaths: List<String>,
        basePath: String
    ): SoundPackDescriptor {
        val onList = mutableListOf<SampleEntry>()
        val offList = mutableListOf<SampleEntry>()
        var throttleOpenPath: String? = null
        var redlinePath: String? = null
        var burblePath: String? = null

        for (rawPath in relativeWavPaths) {
            val path = rawPath.replace('\\', '/')
            val lower = path.lowercase()
            if (!lower.endsWith(".wav")) continue

            val fileName = lower.substringAfterLast('/')
            when {
                fileName.contains("throttle") || fileName.contains("tipin") -> {
                    throttleOpenPath = path
                    continue
                }
                fileName.contains("redline") || fileName.contains("limiter") -> {
                    redlinePath = path
                    continue
                }
                fileName.contains("burble") || fileName.contains("pop") || fileName.contains("crackle") -> {
                    burblePath = path
                    continue
                }
            }

            val rpm = extractRpm(lower) ?: continue
            val padded = "/$lower"
            val isOff = padded.contains("/off/") ||
                padded.contains("/off_") ||
                lower.contains("off_") ||
                lower.contains("off-") ||
                lower.contains("decel") ||
                padded.contains("/eng/") ||
                lower.contains("intake")

            if (isOff) {
                offList.add(SampleEntry(rpm, path))
            } else {
                onList.add(SampleEntry(rpm, path))
            }
        }

        val sortedOn = onList.sortedBy { it.rpm }
        val sortedOff = offList.sortedBy { it.rpm }
        val allRpms = (sortedOn + sortedOff).map { it.rpm }
        val minRpm = (allRpms.minOrNull() ?: 800f).coerceIn(600f, 1100f)
        val maxRpm = (allRpms.maxOrNull() ?: 7000f).coerceIn(6500f, 7000f)
        val redlineRpm = maxRpm - 1000f

        val totalCount = sortedOn.size + sortedOff.size
        val subtitle = "$totalCount Samples Importados" +
            if (sortedOff.isNotEmpty()) " • On/Off-Load" else " • On-Load"

        val profile = EngineProfile.V8_MUSCLE.copy(
            id = packId,
            name = packName,
            subtitle = subtitle,
            idleRpm = minRpm,
            redlineRpm = redlineRpm,
            maxRpm = maxRpm,
            shiftUpRpmLight = 2500f,
            shiftUpRpmHard = redlineRpm + 350f,
            shiftDownRpm = 1600f,
            gearRatios = DEFAULT_RATIOS,
            finalDrive = 3.85f,
            hasTurbo = packName.lowercase().contains("turbo") || packName.lowercase().contains("gtr"),
            exhaustPopIntensity = 0.70f
        )

        return SoundPackDescriptor(
            id = packId,
            name = packName,
            subtitle = subtitle,
            sourceType = SoundPackSource.USER_IMPORTED,
            basePath = basePath,
            engineProfile = profile,
            onLoadEntries = sortedOn,
            offLoadEntries = sortedOff,
            throttleOpenPath = throttleOpenPath,
            redlinePath = redlinePath,
            burblePath = burblePath,
            deHissCutoffHz = 0f
        )
    }

    fun toManifestJson(descriptor: SoundPackDescriptor): String {
        val p = descriptor.engineProfile
        val root = JSONObject()
        root.put("id", descriptor.id)
        root.put("name", descriptor.name)
        root.put("subtitle", descriptor.subtitle)
        root.put("idleRpm", p.idleRpm.toDouble())
        root.put("redlineRpm", p.redlineRpm.toDouble())
        root.put("maxRpm", p.maxRpm.toDouble())
        root.put("shiftUpRpmLight", p.shiftUpRpmLight.toDouble())
        root.put("shiftUpRpmHard", p.shiftUpRpmHard.toDouble())
        root.put("shiftDownRpm", p.shiftDownRpm.toDouble())
        root.put("finalDrive", p.finalDrive.toDouble())
        root.put("hasTurbo", p.hasTurbo)
        root.put("exhaustPopIntensity", p.exhaustPopIntensity.toDouble())
        root.put("deHissCutoffHz", descriptor.deHissCutoffHz.toDouble())
        root.put("pitchSensitivity", descriptor.pitchSensitivity.toDouble())
        if (descriptor.throttleOpenPath != null) root.put("throttleOpen", descriptor.throttleOpenPath)
        if (descriptor.redlinePath != null) root.put("redline", descriptor.redlinePath)
        if (descriptor.burblePath != null) root.put("burble", descriptor.burblePath)
        root.put("gearRatios", JSONArray(p.gearRatios.map { it.toDouble() }))
        root.put("onLoad", entriesToJson(descriptor.onLoadEntries))
        root.put("offLoad", entriesToJson(descriptor.offLoadEntries))
        return root.toString(2)
    }

    private fun parseEntryList(array: JSONArray?): List<SampleEntry> {
        if (array == null) return emptyList()
        val list = mutableListOf<SampleEntry>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val rpm = item.optDouble("rpm", -1.0).toFloat()
            val file = item.optString("file", "")
            if (rpm > 0f && file.isNotBlank()) {
                list.add(SampleEntry(rpm, file))
            }
        }
        return list.sortedBy { it.rpm }
    }

    private fun entriesToJson(entries: List<SampleEntry>): JSONArray {
        val arr = JSONArray()
        for (e in entries) {
            arr.put(JSONObject().apply {
                put("rpm", e.rpm.toDouble())
                put("file", e.relativePath)
            })
        }
        return arr
    }

    private fun extractRpm(lowerPath: String): Float? {
        val fileName = lowerPath.substringAfterLast('/')
        if (fileName.contains("idle")) return 900f
        val matches = RPM_REGEX.findAll(fileName).toList()
        for (m in matches) {
            val num = m.groupValues[1].toIntOrNull() ?: continue
            if (num in 350..16000) return num.toFloat()
        }
        return null
    }
}

/**
 * Discovers built-in asset Sound Packs, loads WAV sample banks into memory,
 * and imports/deletes custom user .zip Sound Packs.
 */
class SoundPackRepository(private val context: Context) {

    private val userPacksRoot = File(context.filesDir, "soundpacks")

    fun listPacks(): List<SoundPackDescriptor> {
        val packs = mutableListOf<SoundPackDescriptor>()

        // 1. Built-in multi-sample WAV packs from assets/soundpacks/
        val assetDirs = context.assets.list(ASSETS_ROOT).orEmpty().sorted()
        // Put gt_sport_pro first as the flagship pack
        val orderedDirs = assetDirs.sortedBy { if (it == "gt_sport_pro") "" else it }
        for (dir in orderedDirs) {
            val manifestPath = "$ASSETS_ROOT/$dir/pack.json"
            try {
                val json = context.assets.open(manifestPath).bufferedReader().use { it.readText() }
                packs.add(
                    SoundPackManifestParser.parseManifestJson(
                        jsonString = json,
                        idFallback = dir,
                        sourceType = SoundPackSource.ASSET,
                        basePath = "$ASSETS_ROOT/$dir"
                    )
                )
            } catch (_: Exception) {
                // Skip invalid folder
            }
        }

        // 2. User-imported custom packs from filesDir/soundpacks/
        if (userPacksRoot.exists()) {
            userPacksRoot.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }?.forEach { dir ->
                val manifestFile = File(dir, "pack.json")
                if (manifestFile.exists()) {
                    try {
                        val json = manifestFile.readText()
                        packs.add(
                            SoundPackManifestParser.parseManifestJson(
                                jsonString = json,
                                idFallback = dir.name,
                                sourceType = SoundPackSource.USER_IMPORTED,
                                basePath = dir.absolutePath
                            )
                        )
                    } catch (_: Exception) {
                        // Skip corrupted pack
                    }
                }
            }
        }

        // 3. Fallback procedural synth option (lightweight sci-fi EV turbine)
        packs.add(
            SoundPackDescriptor(
                id = EngineProfile.EV_SCIFI.id,
                name = EngineProfile.EV_SCIFI.name,
                subtitle = EngineProfile.EV_SCIFI.subtitle,
                sourceType = SoundPackSource.SYNTH_FALLBACK,
                basePath = "",
                engineProfile = EngineProfile.EV_SCIFI
            )
        )

        return packs
    }

    fun loadBank(descriptor: SoundPackDescriptor): LoadedSoundBank? {
        if (descriptor.sourceType == SoundPackSource.SYNTH_FALLBACK) {
            return null
        }

        fun decodeEntry(entry: SampleEntry): LoadedSampleClip? {
            return try {
                val decoded = openPackStream(descriptor, entry.relativePath).use { stream ->
                    WavLoader.decode(
                        input = stream,
                        loopable = true,
                        deHissCutoffHz = descriptor.deHissCutoffHz
                    )
                }
                LoadedSampleClip(
                    rpm = entry.rpm,
                    samples = decoded.samples,
                    sampleRate = decoded.sampleRate
                )
            } catch (e: Exception) {
                Log.w("EvMotor", "Failed to decode ${descriptor.id}/${entry.relativePath}: ${e.message}")
                null
            }
        }

        val onClips = descriptor.onLoadEntries.mapNotNull(::decodeEntry)
        val offClips = descriptor.offLoadEntries.mapNotNull(::decodeEntry)
        val throttleOpenClip = descriptor.throttleOpenPath?.let { path ->
            try {
                openPackStream(descriptor, path).use { stream ->
                    val decoded = WavLoader.decode(stream, loopable = false, deHissCutoffHz = descriptor.deHissCutoffHz)
                    LoadedSampleClip(1000f, decoded.samples, decoded.sampleRate)
                }
            } catch (_: Exception) {
                null
            }
        }
        val redlineClip = descriptor.redlinePath?.let { path ->
            try {
                openPackStream(descriptor, path).use { stream ->
                    val decoded = WavLoader.decode(stream, loopable = true, deHissCutoffHz = descriptor.deHissCutoffHz)
                    LoadedSampleClip(descriptor.engineProfile.maxRpm, decoded.samples, decoded.sampleRate)
                }
            } catch (_: Exception) {
                null
            }
        }
        val burbleClip = descriptor.burblePath?.let { path ->
            try {
                openPackStream(descriptor, path).use { stream ->
                    val decoded = WavLoader.decode(stream, loopable = false, deHissCutoffHz = descriptor.deHissCutoffHz)
                    LoadedSampleClip(2500f, decoded.samples, decoded.sampleRate)
                }
            } catch (_: Exception) {
                null
            }
        }

        if (onClips.isEmpty() && offClips.isEmpty()) {
            Log.w("EvMotor", "No audio clips loaded for pack ${descriptor.id}")
            return null
        }

        Log.i(
            "EvMotor",
            "Loaded pack '${descriptor.id}': on=${onClips.size}, off=${offClips.size}, pitchSens=${descriptor.pitchSensitivity}"
        )

        return LoadedSoundBank(
            descriptor = descriptor,
            onLoadClips = onClips,
            offLoadClips = offClips,
            throttleOpenClip = throttleOpenClip,
            redlineClip = redlineClip,
            burbleClip = burbleClip
        )
    }

    fun importZip(uri: Uri, displayNameHint: String? = null): Result<SoundPackDescriptor> {
        return runCatching {
            val rawName = displayNameHint?.substringBeforeLast('.') ?: "custom_${System.currentTimeMillis()}"
            val packId = rawName.lowercase()
                .replace(Regex("[^a-z0-9_]+"), "_")
                .trim('_')
                .ifBlank { "custom_pack" }

            val targetDir = File(userPacksRoot, packId)
            if (targetDir.exists()) targetDir.deleteRecursively()
            targetDir.mkdirs()

            val extractedFiles = mutableListOf<String>()
            var manifestContent: String? = null

            context.contentResolver.openInputStream(uri)?.use { rawInput ->
                ZipInputStream(rawInput).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        if (!entry.isDirectory) {
                            val cleanName = entry.name.replace('\\', '/').trimStart('/')
                            if (cleanName.contains("..")) {
                                throw SecurityException("Caminho inválido no ZIP: $cleanName")
                            }
                            val outFile = File(targetDir, cleanName)
                            outFile.parentFile?.mkdirs()
                            outFile.outputStream().use { out ->
                                zis.copyTo(out)
                            }
                            if (cleanName.equals("pack.json", ignoreCase = true) ||
                                cleanName.endsWith("/pack.json", ignoreCase = true)
                            ) {
                                manifestContent = outFile.readText()
                            } else if (cleanName.endsWith(".wav", ignoreCase = true)) {
                                extractedFiles.add(cleanName)
                            }
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }
            } ?: throw IllegalStateException("Não foi possível abrir o ficheiro ZIP selecionado.")

            if (extractedFiles.isEmpty()) {
                targetDir.deleteRecursively()
                throw IllegalArgumentException("O ficheiro ZIP não contém samples .wav.")
            }

            // Handle ZIPs that wrap everything in a single top-level folder
            val commonPrefix = findCommonRootPrefix(extractedFiles)
            if (commonPrefix.isNotEmpty()) {
                val rootSubdir = File(targetDir, commonPrefix.trimEnd('/'))
                if (rootSubdir.exists() && rootSubdir.isDirectory) {
                    rootSubdir.listFiles()?.forEach { child ->
                        child.renameTo(File(targetDir, child.name))
                    }
                    rootSubdir.deleteRecursively()
                }
            }

            val normalizedWavs = extractedFiles.map {
                if (commonPrefix.isNotEmpty() && it.startsWith(commonPrefix)) {
                    it.removePrefix(commonPrefix)
                } else {
                    it
                }
            }

            val descriptor = if (manifestContent != null) {
                SoundPackManifestParser.parseManifestJson(
                    jsonString = manifestContent!!,
                    idFallback = packId,
                    sourceType = SoundPackSource.USER_IMPORTED,
                    basePath = targetDir.absolutePath
                )
            } else {
                val prettyName = rawName.replace('_', ' ').replace('-', ' ').trim()
                    .replaceFirstChar { it.uppercase() }
                SoundPackManifestParser.autoDiscoverFromPaths(
                    packId = packId,
                    packName = prettyName.ifBlank { "Pack Personalizado" },
                    relativeWavPaths = normalizedWavs,
                    basePath = targetDir.absolutePath
                )
            }

            if (descriptor.onLoadEntries.isEmpty() && descriptor.offLoadEntries.isEmpty()) {
                targetDir.deleteRecursively()
                throw IllegalArgumentException(
                    "Nenhum .wav com RPM no nome encontrado (ex.: on/2500.wav, off/2500.wav)."
                )
            }

            File(targetDir, "pack.json").writeText(SoundPackManifestParser.toManifestJson(descriptor))
            descriptor
        }
    }

    fun deleteUserPack(id: String) {
        val dir = File(userPacksRoot, id)
        if (dir.exists() && dir.parentFile == userPacksRoot) {
            dir.deleteRecursively()
        }
    }

    private fun openPackStream(descriptor: SoundPackDescriptor, relativePath: String) =
        when (descriptor.sourceType) {
            SoundPackSource.ASSET -> context.assets.open("${descriptor.basePath}/$relativePath")
            SoundPackSource.USER_IMPORTED -> FileInputStream(File(descriptor.basePath, relativePath))
            SoundPackSource.SYNTH_FALLBACK -> throw IllegalStateException("No streams for synth pack")
        }

    private fun findCommonRootPrefix(paths: List<String>): String {
        if (paths.isEmpty()) return ""
        val firstSlash = paths.first().indexOf('/')
        if (firstSlash <= 0) return ""
        val candidate = paths.first().substring(0, firstSlash + 1)
        return if (paths.all { it.startsWith(candidate) }) candidate else ""
    }

    companion object {
        private const val ASSETS_ROOT = "soundpacks"
    }
}
