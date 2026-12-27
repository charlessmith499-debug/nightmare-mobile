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
                    val keyframes: List<Pair<Int, String>>, val transition: String = "continuous",
                    val camera: String = "", val dialogue: String = "", val sound: String = "")
    data class Inspection(val shotCount: Int, val shots: List<Shot>, val workflowJson: String,
                          val missingGuides: List<String>)

    /**
     * Materialize verified shot guides for the H3 binding layer. Each guide is
     * extracted once, and repeated continuous boundaries reuse the same file.
     * Callers must not treat this as a completed video import: the renderer still
     * needs to bind the returned paths per shot.
     */
    data class MaterializedShot(
        val index: Int,
        val action: String,
        val startGuide: File,
        val endGuide: File,
        val keyframes: List<Pair<Int, File>>,
        val transition: String,
        val camera: String,
        val dialogue: String,
        val sound: String,
    )

    /**
     * An ordered, frame-addressable H3 shot plan. A guide is never silently
     * discarded: the current h3.sample exposes only one reference input,
     * so callers must use a renderer with timed guide support before running.
     */
    data class TimedGuide(val frame: Int, val image: File)
    data class RenderShot(
        val index: Int,
        val prompt: String,
        val transition: String,
        val guides: List<TimedGuide>,
        val firstGlobalFrame: Int,
        val lastGlobalFrame: Int,
    )

    /**
     * Director keyframes are authored on a 56-frame guide timeline, not at a
     * fixed phone render duration. Map them onto the selected H3 latent length
     * while keeping boundaries exact and rejecting collapsed keyframes.
     */
    /**
     * Explicit Android-to-native handoff. The current engine does NOT accept
     * this structure yet; callers must verify native ABI support before use.
     * No guide is silently dropped or replaced with a single image.
     */
    data class NativeTimedGuideRequest(
        val shotIndex: Int,
        val frames: Int,
        val startImage: File,
        val interiorImages: List<File>,
        val interiorFrames: List<Int>,
        val endImage: File,
        val transition: String,
        val prompt: String,
    )

    fun nativeGuideRequests(plan: List<RenderShot>): List<NativeTimedGuideRequest> {
        require(plan.isNotEmpty()) { "Empty H3 shot plan" }
        return plan.mapIndexed { index, shot ->
            require(shot.index == index + 1) { "Out-of-order H3 shot plan" }
            val frames = shot.lastGlobalFrame - shot.firstGlobalFrame + 1
            require(frames in com.abrah.nightmare.npu.H3Node.LENGTHS) {
                "Unsupported H3 native request duration"
            }
            require(shot.guides.size in 2..4) { "H3 native request requires 2-4 guides" }
            require(shot.guides.first().frame == 0 && shot.guides.last().frame == frames - 1) {
                "H3 native request must include both boundary guides"
            }
            val interior = shot.guides.drop(1).dropLast(1)
            require(interior.size <= 2 && interior.map { it.frame } ==
                interior.map { it.frame }.sorted().distinct() &&
                interior.all { it.frame in 1 until frames - 1 }) {
                "Invalid H3 native interior guide frames"
            }
            require(shot.guides.all { it.image.isFile }) { "H3 native guide missing" }
            NativeTimedGuideRequest(
                shot.index, frames, shot.guides.first().image,
                interior.map { it.image }, interior.map { it.frame },
                shot.guides.last().image, shot.transition, shot.prompt
            )
        }
    }

    fun renderPlanForH3(shots: List<MaterializedShot>, selectedFrames: Int): List<RenderShot> {
        require(selectedFrames in com.abrah.nightmare.npu.H3Node.LENGTHS) {
            "Unsupported selected H3 frame count"
        }
        val last = selectedFrames - 1
        val mapped = shots.map { shot ->
            val frames = shot.keyframes.map { (frame, image) ->
                require(frame in 1..54) { "Director guide frame must be within 1..54" }
                val target = ((frame.toLong() * last + 27L) / 55L).toInt()
                require(target in 1 until last) { "Director guide collapsed onto H3 boundary" }
                target to image
            }
            require(frames.map { it.first } == frames.map { it.first }.sorted().distinct()) {
                "Director keyframes collide at selected H3 duration"
            }
            // Only generated Director event prefixes carry the editor's 0..55 clock.
            // Dialogue and quoted/user-authored frame numbers are left unchanged.
            val timing = shot.keyframes.map { it.first }.zip(frames.map { it.first }).toMap()
            val action = Regex("(?m)^Director guide frame ([0-9]+) of 55:").replace(shot.action) { event ->
                val target = timing[event.groupValues[1].toIntOrNull()]
                if (target == null) event.value else "Director guide frame $target of $last:"
            }
            shot.copy(keyframes = frames, action = action)
        }
        return renderPlan(mapped, selectedFrames)
    }

    fun renderPlan(shots: List<MaterializedShot>, framesPerShot: Int = 56): List<RenderShot> {
        require(framesPerShot in 2..10000) { "Invalid H3 frames per shot" }
        val lastFrame = framesPerShot - 1
        require(shots.isNotEmpty()) { "Director render plan has no shots" }
        var cursor = 0
        return shots.mapIndexed { i, shot ->
            require(shot.index == i + 1) { "Director shots must be in order" }
            require(shot.transition == "cut" || shot.transition == "continuous") {
                "Unsupported Director transition"
            }
            if (i > 0 && shot.transition == "continuous") {
                require(shot.startGuide.canonicalFile == shots[i - 1].endGuide.canonicalFile) {
                    "Director continuation boundary differs from previous shot"
                }
            }
            val guides = listOf(TimedGuide(0, shot.startGuide)) +
                shot.keyframes.map { (frame, image) -> TimedGuide(frame, image) } +
                TimedGuide(lastFrame, shot.endGuide)
            require(guides.all { it.frame in 0..lastFrame }) {
                "Director timed guide frame must be within the selected shot duration"
            }
            require(guides.map { it.frame } == guides.map { it.frame }.sorted().distinct()) {
                "Director timed guides must be strictly ordered"
            }
            // Inheritance changes the source of frame zero. The wrapper still
            // consumes that picture in addition to the interior and end guides.
            require(guides.size <= 4) {
                "Director shot ${shot.index} exceeds H3 four-guide conditioning budget"
            }
            require(guides.all { it.image.isFile }) { "Director guide missing on disk" }
            val prompt = buildString {
                append("[Shot ").append(shot.index).append("]\n")
                append(shot.action.trim())
                if (shot.camera.isNotBlank()) append("\nCamera: ").append(shot.camera.trim())
                if (shot.dialogue.isNotBlank()) append("\nDialogue: ").append(shot.dialogue.trim())
                if (shot.sound.isNotBlank()) append("\nSound: ").append(shot.sound.trim())
            }
            val first = cursor
            cursor = Math.addExact(first, lastFrame)
            val rendered = RenderShot(shot.index, prompt, shot.transition, guides, first, cursor)
            if (shots.getOrNull(i+1)?.transition == "cut") cursor = Math.addExact(cursor, 1)
            rendered
        }
    }

    fun materializeGuides(zipFile: File, destination: File): List<MaterializedShot> {
        val inspection = inspect(zipFile)
        require(destination.isDirectory || destination.mkdirs()) {
            "Cannot create Director guide directory"
        }
        val guideNames = inspection.shots.flatMap { shot ->
            listOfNotNull(shot.startGuide, shot.endGuide) + shot.keyframes.map { it.second }
        }.toSet()
        val extracted = mutableMapOf<String, File>()
        val created = mutableListOf<File>()
        try {
            ZipFile(zipFile).use { zip ->
                for (name in guideNames) {
                    require(name.startsWith("Assets/") && !name.contains("..") &&
                        !name.contains('\\') && name.substringAfter("Assets/").matches(
                            Regex("""[a-fA-F0-9]{64}\.(png|jpg|jpeg|webp)""")
                        )) { "Invalid Director guide filename" }
                    val entry = zip.getEntry(name) ?: error("Missing guide: $name")
                    require(!entry.isDirectory && entry.size in 1..16_000_000) {
                        "Invalid guide image size: $name"
                    }
                    val target = File(destination, name.substringAfter("Assets/"))
                    val staging = File(destination, target.name + ".part")
                    val digest = MessageDigest.getInstance("SHA-256")
                    zip.getInputStream(entry).use { input ->
                        staging.outputStream().use { output ->
                            val buffer = ByteArray(65536)
                            var total = 0L
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                total += count
                                require(total <= 16_000_000L) { "Guide image too large: $name" }
                                digest.update(buffer, 0, count)
                                output.write(buffer, 0, count)
                            }
                            require(total == entry.size) { "Truncated guide: $name" }
                        }
                    }
                    val actual = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
                    require(actual.equals(name.substringAfter("Assets/").substringBefore('.'), ignoreCase = true)) {
                        "Director guide filename checksum mismatch: $name"
                    }
                    // A reused destination must never silently overwrite a guide from
                    // another archive. The filename is content-addressed; matching
                    // bytes are safe to reuse, differing bytes are rejected.
                    if (target.exists()) {
                        require(target.isFile && target.length() == entry.size) {
                            "Conflicting cached Director guide: $name"
                        }
                        val existing = MessageDigest.getInstance("SHA-256")
                        target.inputStream().use { stream ->
                            val buffer = ByteArray(65536)
                            while (true) {
                                val count = stream.read(buffer)
                                if (count < 0) break
                                existing.update(buffer, 0, count)
                            }
                        }
                        val existingHash = existing.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
                        require(existingHash == actual) { "Damaged cached Director guide: $name" }
                        check(staging.delete())
                    } else {
                        require(staging.renameTo(target)) { "Cannot save Director guide: $name" }
                        created += target
                    }
                    extracted[name] = target
                }
            }
            return inspection.shots.map { shot ->
                MaterializedShot(
                    shot.index, shot.action,
                    extracted.getValue(shot.startGuide!!),
                    extracted.getValue(shot.endGuide!!),
                    shot.keyframes.map { (frame, name) -> frame to extracted.getValue(name) },
                    shot.transition, shot.camera, shot.dialogue, shot.sound,
                )
            }
        } catch (failure: Exception) {
            created.forEach { it.delete() }
            destination.listFiles()?.filter { it.name.endsWith(".part") }?.forEach { it.delete() }
            throw failure
        }
    }

    fun inspect(zipFile: File): Inspection {
        require(zipFile.isFile) { "Director archive not found" }
        ZipFile(zipFile).use { zip ->
            fun read(name: String): ByteArray {
                require(!name.startsWith("/") && !name.contains("..") && !name.contains('\\')) {
                    "Unsafe Director archive path"
                }
                val entry = zip.getEntry(name) ?: error("Director archive missing $name")
                require(!entry.isDirectory && entry.size in 0..16_000_000) { "Invalid $name" }
                return zip.getInputStream(entry).use { input ->
                    val output = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(65536)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= 16_000_000L) { "Oversized Director metadata: $name" }
                        output.write(buffer, 0, count)
                    }
                    require(total == entry.size) { "Truncated Director metadata: $name" }
                    output.toByteArray()
                }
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
                    guide(shot.optString("end_guide"), "shot ${i + 1} end"), keyframes,
                    transition, shot.optString("camera"), shot.optString("dialogue"), shot.optString("sound"))
            }
            // The legacy manifest name is retained for old ZIPs. Never trust
            // its optimistic accounting for inherited start frames.
            shots.forEachIndexed { i, shot ->
                val guideCount = shot.keyframes.size + 2
                require(guideCount <= 4) {
                    "Director shot ${i + 1} uses $guideCount guides; H3 supports at most 4"
                }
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
