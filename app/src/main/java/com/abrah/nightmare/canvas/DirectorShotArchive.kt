package com.abrah.nightmare.canvas

import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipFile

/**
 * Validates Director.ShotGuides.1 before any workflow is admitted to Nightmare.
 * A Director ZIP is not an ordinary workflow JSON file: its image URIs are archive-relative.
 * Do not silently load its graph without resolving assets and shot boundaries.
 */
object DirectorShotArchive {
    data class Shot(val index: Int, val action: String, val startGuide: String?, val endGuide: String?,
                    val keyframes: List<Pair<Int, String>>)
    data class Inspection(val shotCount: Int, val shots: List<Shot>, val workflowJson: String,
                          val missingGuides: List<String>)

    fun inspect(zipFile: File): Inspection {
        require(zipFile.isFile) { "Director archive not found" }
        ZipFile(zipFile).use { zip ->
            fun read(name: String): ByteArray {
                require(!name.startsWith("/") && !name.contains("..") && !name.contains('\\')) {
                    "Unsafe Director archive path"
                }
                val entry = zip.getEntry(name) ?: error("Director archive missing $name")
                require(!entry.isDirectory && entry.size in 0..16_000_000) { "Invalid $name" }
                return zip.getInputStream(entry).use { it.readBytes() }
            }
            val manifest = JSONObject(String(read("Metadata/manifest.json"), Charsets.UTF_8))
            require(manifest.optString("profile") == "Director.ShotGuides.1" && manifest.optInt("schema") == 1) {
                "Not a supported Director shot archive"
            }
            val timeline = JSONObject(String(read("Workflow/timeline.json"), Charsets.UTF_8))
            val shotArray = timeline.getJSONArray("shots")
            require(shotArray.length() in 1..1000 && manifest.optInt("shots") == shotArray.length()) {
                "Director shot count mismatch"
            }
            val assets = manifest.getJSONObject("assets")
            require(assets.length() <= 4000) { "Too many Director assets" }
            val validAssets = mutableSetOf<String>()
            for (name in assets.keys()) {
                require(name.startsWith("Assets/") && !name.contains("..") && !name.contains('\\')) {
                    "Invalid asset name"
                }
                val info = assets.getJSONObject(name)
                val expectedSize = info.getLong("bytes")
                require(expectedSize in 1..200_000_000) { "Invalid asset size: $name" }
                val entry = zip.getEntry(name) ?: error("Missing asset: $name")
                require(!entry.isDirectory && entry.size == expectedSize) { "Asset size mismatch: $name" }
                val hash = MessageDigest.getInstance("SHA-256")
                var actualSize = 0L
                zip.getInputStream(entry).use { stream ->
                    val buffer = ByteArray(65536)
                    while (true) {
                        val count = stream.read(buffer)
                        if (count < 0) break
                        actualSize += count
                        require(actualSize <= expectedSize) { "Asset exceeds declared size: $name" }
                        hash.update(buffer, 0, count)
                    }
                }
                require(actualSize == expectedSize) { "Asset size mismatch: $name" }
                val digest = hash.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
                require(digest.equals(info.getString("sha256"), ignoreCase = true)) {
                    "Asset checksum mismatch: $name"
                }
                validAssets += name
            }
            val missing = mutableListOf<String>()
            fun guide(name: String, label: String): String? {
                if (name.isEmpty()) { missing += label; return null }
                require(name in validAssets) { "Unbundled guide: $label" }
                return name
            }
            val shots = (0 until shotArray.length()).map { i ->
                val shot = shotArray.getJSONObject(i)
                val keys = shot.getJSONArray("keyframes")
                val keyframes = (0 until keys.length()).map { k ->
                    val key = keys.getJSONObject(k)
                    val frame = key.getInt("frame")
                    require(frame in 1..54) { "Invalid keyframe position" }
                    frame to (guide(key.optString("guide"), "shot ${i + 1} frame $frame") ?: "")
                }
                require(keyframes.map { it.first } == keyframes.map { it.first }.sorted().distinct()) {
                    "Director keyframes must be strictly increasing without duplicates"
                }
                val transition = shot.optString("transition", "continuous")
                require(transition == "continuous" || transition == "cut") {
                    "Invalid shot transition"
                }
                if (i > 0 && transition == "continuous") {
                    val previous = shotArray.getJSONObject(i - 1)
                    require(shot.optString("start_guide") == previous.optString("end_guide")) {
                        "Continuous shot must inherit the previous end guide"
                    }
                }
                Shot(i + 1, shot.getString("action"),
                    guide(shot.optString("start_guide"), "shot ${i + 1} start"),
                    guide(shot.optString("end_guide"), "shot ${i + 1} end"), keyframes)
            }
            require(missing.isEmpty()) {
                "Director archive is missing rendered guides: " + missing.take(8).joinToString() +
                    if (missing.size > 8) " (and ${missing.size - 8} more)" else ""
            }
            val guideReport = manifest.optJSONObject("abi114_guide_report")
            val overflow = guideReport?.optJSONArray("overflow_shots")
            require(overflow == null || overflow.length() == 0) {
                "Director archive exceeds H3 four-guide limit"
            }
            val workflowJson = String(read("Workflow/shot.json"), Charsets.UTF_8)
            require(JSONObject(workflowJson).optInt("format") == 2) { "Unsupported workflow graph" }
            return Inspection(shots.size, shots, workflowJson, missing)
        }
    }
}
