package com.abrah.nightmare.canvas

import com.abrah.nightmare.npu.H3Node
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Base64
import java.util.zip.CRC32

/**
 * Explicit Director -> H3 /video wire representation.
 *
 * The native backend reports its active ABI and supported H3 conditioning
 * at runtime. Only a matching ABI 113 backend may execute this request.
 */
object DirectorH3WireRequest {
    // ABI 113 is the only Director-capable wire contract. Runtime authorization
    // additionally requires the backend to report a loaded H3 ABI 113 engine
    // with both identity and timed-guide support. An ABI 111 installation
    // remains compatible with ordinary videos but cannot run Director shots.
    private val verifiedEngineAbis = setOf(113)

    internal fun requireVerifiedBuild() {
        check(113 in verifiedEngineAbis) { "Director ABI 113 wire contract unavailable" }
    }

    internal fun requireExecution(code: Int, body: String) {
        check(code == 200 && body.length <= 4096) { "No Director runtime report" }
        val report = JSONObject(body)
        check(report.opt("version") == 1 && report.opt("h3") == true &&
            report.opt("timed_guides") == true && report.opt("director_identities") == true &&
            (report.opt("engine_abi") as? Int) in verifiedEngineAbis) {
            "Director inference is disabled until native validation passes"
        }
    }

    /** Diagnostic only; execution authorization is performed by requireExecution. */
    fun runtimeStatus(code: Int, body: String): String {
        val unavailable = "No compatible Director capability report."
        if (code != 200 || body.length > 4096) return unavailable
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return unavailable
        val abi = json.opt("engine_abi") as? Int ?: return unavailable
        if (json.opt("version") != 1 || abi < 0 || json.opt("h3") !is Boolean ||
            json.opt("timed_guides") !is Boolean) return unavailable
        return when {
            abi == 0 -> "Video engine is not initialized."
            !json.getBoolean("h3") -> "Loaded video engine is not H3."
            abi < 112 || !json.getBoolean("timed_guides") -> "H3 ABI $abi blocks Director guides."
            abi != 113 || json.opt("director_identities") != true ->
                "H3 ABI $abi does not provide the complete Director identity-and-pose contract."
            else -> "H3 ABI 113 reports Director rendering support; phone can execute queued shots."
        }
    }

    data class Settings(val width: Int, val height: Int, val frames: Int, val fps: Int) {
        init {
            require(width in 256..4096 && height in 256..4096 && width % 32 == 0 && height % 32 == 0) {
                "H3 dimensions must be 256 to 4096 and multiples of 32"
            }
            require(frames in H3Node.LENGTHS) { "H3 selected frame count is unsupported" }
            require(fps == 24) { "H3 selected FPS must match the model's 24 FPS" }
        }
    }

    /**
     * A single verified queue revision staged for the native adapter. The
     * identity, prop, background and audio assets stay bound to the snapshot.
     * They are not interchangeable with timed poses or a Ref2VA input.
     * This record has no authority to launch generation.
     */
    data class PreparedLiveShot(
        val projectId: String,
        val shotId: String,
        val revision: Int,
        val snapshot: JSONObject,
        val media: Map<String, File>,
        val wire: JSONObject,
    )

    private fun JSONObject.integer(key: String, range: IntRange): Int {
        val value = opt(key)
        require(value is Number && value.toDouble() == value.toInt().toDouble() &&
            value.toInt() in range) { "Invalid Director $key" }
        return value.toInt()
    }

    private fun JSONObject.text(key: String): String {
        val value = opt(key)
        require(value is String) { "Missing or invalid Director $key" }
        return value
    }

    fun prepareLive(payload: JSONObject, media: Map<String, File>, settings: Settings,
                    outputPath: String): PreparedLiveShot {
        val snapshot = JSONObject(payload.toString())
        require(snapshot.opt("type") == "SHOT_READY")
        snapshot.integer("version", 1..1)
        // Old archives have no settings field. Every new live tablet request
        // pins its sampled duration and resolution to its immutable revision.
        // A retained clip may still be delivered without executing this path.
        if (snapshot.has("h3_settings")) {
            val saved = snapshot.getJSONObject("h3_settings")
            require(saved.length() == 4)
            val width = saved.integer("width",256..4096)
            val height = saved.integer("height",256..4096)
            val frames = saved.integer("frames",2..1000)
            val fps = saved.integer("fps",1..120)
            require(Settings(width,height,frames,fps) == settings) {
                "Restore the phone's H3 settings to ${width}x${height}, ${frames} frames at ${fps} fps before retrying this shot revision"
            }
        }
        val project = snapshot.text("project_id")
        require(project.matches(Regex("[A-Za-z0-9_-]{1,128}")))
        val index = snapshot.integer("index", 0..999)
        val revision = snapshot.integer("revision", 1..Int.MAX_VALUE)
        val id = snapshot.text("shot_id")
        fun token(number: Int) = "shot_" + number.toString().padStart(4, '0')
        require(id == token(index + 1)) { "Director shot index mismatch" }
        val shot = snapshot.getJSONObject("shot")
        val transition = shot.text("transition")
        require(transition in setOf("cut", "continuous"))
        val inherited = index > 0 && transition == "continuous"
        val previous = snapshot.getJSONArray("previous_ending_frames")
        require(snapshot.text("depends_on") == (if (inherited) token(index) else "") &&
            (if (inherited) previous.length() in 1..8 else previous.length() == 0)) {
            "Director continuation requires the exact previous shot"
        }
        // Reuse the transport's full manifest, private-path and SHA checks.
        // Refuse a missing or corrupt file instead of requesting a replacement
        // from an unverified session. The caller can resume staging separately.
        val directory = requireNotNull(media.values.firstOrNull()?.parentFile) { "No staged media" }
        val verified = DirectorMediaTransfer.download(snapshot, directory) {
            throw IllegalArgumentException("Director media missing or corrupt. Resume transfer.")
        }
        require(verified == media) { "Staged Director assets differ from the shot manifest" }
        DirectorMediaTransfer.requirePackageAcknowledged(snapshot, directory)
        fun local(alias: String): File = requireNotNull(verified[alias]) { "Unresolved Director media alias" }
        fun checkOptional(item: JSONObject, key: String) {
            if (item.has(key)) item.text(key).takeIf { it.isNotEmpty() }?.let(::local)
        }
        val presentActors = mutableMapOf<String, String>()
        fun checkScene(scene: JSONObject) {
            checkOptional(scene, "background")
            val items = scene.getJSONArray("items")
            for (i in 0 until items.length()) {
                val item = items.getJSONObject(i)
                checkOptional(item, "reference")
                checkOptional(item, "asset")
                if (item.optString("kind") == "actor") {
                    val id = item.text("id")
                    val photo = item.optString("reference")
                    require(id.isNotBlank() && (presentActors[id].isNullOrEmpty() ||
                        photo.isEmpty() || presentActors[id] == photo)) { "Conflicting actor identity in shot" }
                    if (presentActors[id].isNullOrEmpty()) presentActors[id] = photo
                }
            }
        }
        val refs = snapshot.getJSONObject("references")
        checkOptional(refs, "background")
        checkOptional(refs, "soundtrack")
        val characters = refs.getJSONArray("characters")
        for (i in 0 until characters.length()) checkOptional(characters.getJSONObject(i), "reference")
        checkScene(shot.getJSONObject("start"))
        checkScene(shot.getJSONObject("end"))
        val authoredStart = local(shot.text("start_guide"))
        val prior = (0 until previous.length()).map { local(previous.getString(it)) }
        val keys = shot.getJSONArray("keyframes")
        require(keys.length() <= 2) { "Too many interior guides for the native request" }
        val notes = mutableListOf<String>()
        val keyframes = (0 until keys.length()).map { i ->
            val key = keys.getJSONObject(i)
            checkScene(key.getJSONObject("scene"))
            notes += key.text("note")
            // The wire carries the editor's normalized 56-frame clock. The
            // archive planner maps exactly once to the selected phone length.
            key.integer("frame", 1..54) to local(key.text("guide"))
        }
        // Global subject order survives cuts. Picture numbers are dense within this
        // shot, including actors who enter or leave between the boundary poses.
        val photos = JSONArray()
        val bindings = mutableListOf<String>()
        val known = mutableSetOf<String>()
        for (i in 0 until characters.length()) {
            val actor = characters.getJSONObject(i)
            val id = actor.text("id")
            require(id.isNotBlank() && known.add(id)) { "Invalid Director actor ID" }
            val current = presentActors[id] ?: continue
            val reference = actor.optString("reference")
            require(current.isEmpty() || current == reference) { "Mismatched Director character photo" }
            if (reference.isEmpty()) continue
            require(photos.length() < 4) { "Director supports at most four identity photos per shot" }
            photos.put(JSONObject().put("subject", i + 1).put("image", identityPhoto(local(reference))))
            bindings += "S${i+1} uses <Picture ${photos.length()}> for identity."
        }
        require(known.containsAll(presentActors.keys)) { "Actor missing from Director roster" }
        if (inherited) png(authoredStart, settings)
        // Use the archive planner for its exact grid mapping and collision
        // checks. This single-shot window starts at zero on its local clock.
        val materialized = DirectorShotArchive.MaterializedShot(
            1, shot.text("action"), prior.lastOrNull() ?: authoredStart, local(shot.text("end_guide")),
            keyframes, transition, shot.text("camera"), shot.text("dialogue"), shot.text("sound")
        )
        val plan = DirectorShotArchive.renderPlanForH3(listOf(materialized), settings.frames)
        val native = DirectorShotArchive.nativeGuideRequests(plan).single()
        val sections = snapshot.optJSONObject("prompt_sections")
        fun section(name: String) = if (sections != null && sections.has(name)) sections.text(name) else ""
        val prompt = buildString {
            append("subject_definitions:\n").append(section("subject_definitions"))
            for (binding in bindings) append("\n").append(binding)
            append("\n\nsummary:\n").append(section("summary"))
            append("\n\nretention_analysis:\n").append(section("retention_analysis"))
            append("\n\ndetailed_description:\n")
            append("The target video lasts ").append(
                String.format(java.util.Locale.ROOT, "%.2f", settings.frames.toDouble() / settings.fps)
            ).append(" seconds.\n")
            append(native.prompt.replaceFirst("[Shot 1]", "[Shot ${index + 1}]"))
            notes.forEachIndexed { i, note ->
                if (note.isNotBlank()) append("\nAt local frame ${native.interiorFrames[i]}: $note")
            }
            append("\n\noverall_soundscape:\n").append(section("overall_soundscape"))
            append("\n\nnon_diegetic_music:\n")
            if (refs.optString("soundtrack").isNotEmpty())
                append("Do not generate background music. The selected continuous soundtrack will be mixed with this shot's dialogue and diegetic sound after rendering.")
            else append(section("non_diegetic_music"))
        }
        val wire = encode(native.copy(shotIndex = index + 1, prompt = prompt), settings, outputPath)
        if (photos.length() != 0) wire.put("director_identities", photos)
        return PreparedLiveShot(project, id, revision, snapshot, verified.toMap(), wire)
    }

    // Identity photos originate from Samsung Gallery and may be JPEG or WebP,
    // unlike the PNG-only pose guides. Match the native stb_image decoder's
    // accepted formats without silently dropping an actor's identity.
    private fun identityPhoto(file: File): String {
        require(file.isFile && file.length() in 32L..16_000_000L) {
            "Invalid Director identity photo"
        }
        // PNG guides and PNG actor photos are already validated by the
        // dependency-free PNG parser. Keep this path usable by Android JVM
        // tests and avoid an unnecessary full-resolution Bitmap allocation.
        file.inputStream().use { stream ->
            val signature = ByteArray(8)
            if (stream.read(signature) == 8 && signature.contentEquals(byteArrayOf(
                    0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a
                ))) return png(file, null)
        }
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(file.absolutePath, bounds)
        require(bounds.outWidth in 32..2048 && bounds.outHeight in 32..2048 &&
            bounds.outMimeType in setOf("image/png", "image/jpeg", "image/webp")) {
            "Unsupported Director identity photo format or dimensions"
        }
        // Decode on the phone as well: header-only probing does not establish
        // that the Gallery image is a complete, usable identity reference.
        val bitmap = android.graphics.BitmapFactory.decodeFile(file.absolutePath)
            ?: throw IllegalArgumentException("Corrupt Director identity photo")
        try {
            require(bitmap.width == bounds.outWidth && bitmap.height == bounds.outHeight) {
                "Director identity photo changed during decoding"
            }
            // stb_image in the native engine cannot decode WebP. Normalize
            // every Gallery format to PNG so the phone and engine agree.
            val normalized = java.io.ByteArrayOutputStream()
            require(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, normalized)) {
                "Could not normalize Director identity photo"
            }
            val bytes = normalized.toByteArray()
            require(bytes.isNotEmpty() && bytes.size <= 16_000_000) {
                "Normalized Director identity photo is too large"
            }
            // Reuse the exact bounded PNG integrity checks applied to pose
            // guides and PNG Gallery photos. Never forward an unchecked
            // Bitmap-compressor output into the native identity decoder.
            // Android's default java.io.tmpdir is not guaranteed writable.
            // Validate the compressor output directly, avoiding an unnecessary
            // disk round trip and preserving the same PNG integrity checks.
            return pngBytes(bytes, null)
        } finally {
            bitmap.recycle()
        }
    }

    private fun png(file: File, settings: Settings?): String {
        require(file.isFile && file.length() in 8L..16_000_000L) { "Invalid H3 guide image file" }
        return pngBytes(file.readBytes(), settings)
    }

    private fun pngBytes(bytes: ByteArray, settings: Settings?): String {
        require(bytes.size in 8..16_000_000) { "Invalid H3 guide image size" }
        val signature = byteArrayOf(
            0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a
        )
        require(bytes.size >= 8 && bytes.copyOfRange(0, 8).contentEquals(signature)) {
            "H3 guide must be a PNG image"
        }
        // A PNG signature and 24 bytes alone do not establish a valid IHDR.
        // Reject truncated or spoofed chunk headers before reading dimensions.
        require(bytes.size >= 33 &&
            bytes[8] == 0.toByte() && bytes[9] == 0.toByte() &&
            bytes[10] == 0.toByte() && bytes[11] == 13.toByte() &&
            bytes.copyOfRange(12, 16).contentEquals("IHDR".toByteArray(Charsets.US_ASCII))) {
            "Invalid or truncated H3 PNG IHDR"
        }
        // The backend requires decoded images to match the selected output size.
        // PNG IHDR dimensions are big-endian at byte offsets 16 and 20.
        fun dimension(offset: Int): Long =
            (0..3).fold(0L) { n, i -> (n shl 8) or (bytes[offset + i].toLong() and 255L) }
        val width = dimension(16)
        val height = dimension(20)
        if (settings == null) {
            require(width in 32L..2048L && height in 32L..2048L) { "Invalid Director photo size" }
        } else {
            require(width == settings.width.toLong() && height == settings.height.toLong()) {
                "H3 guide dimensions must match selected output dimensions"
            }
        }
        // The native decoder remains the authority for pixel decompression, but
        // a fabricated IHDR alone is never a complete PNG. Check the header
        // format and bounded chunk framing/CRC before sending anything.
        val depth = bytes[24].toInt() and 255
        val color = bytes[25].toInt() and 255
        val validDepth = when (color) {
            0 -> depth in listOf(1, 2, 4, 8, 16)
            2, 4, 6 -> depth == 8 || depth == 16
            3 -> depth in listOf(1, 2, 4, 8)
            else -> false
        }
        require(validDepth && bytes[26] == 0.toByte() && bytes[27] == 0.toByte() &&
            bytes[28].toInt() in 0..1) { "Invalid H3 PNG IHDR format" }
        // Interlaced guides are not supported by the current native staging
        // contract. Reject them instead of relying on decoder-dependent output.
        require(bytes[28] == 0.toByte()) { "Interlaced H3 PNG guides are unsupported" }
        var offset = 8
        var idatBytes = 0L
        var seenIdat = false
        var idatClosed = false
        var ended = false
        while (offset <= bytes.size - 12) {
            val length = dimension(offset)
            require(length <= bytes.size.toLong() - offset - 12) { "Truncated H3 PNG chunk" }
            val dataEnd = offset + 8 + length.toInt()
            val type = String(bytes, offset + 4, 4, Charsets.US_ASCII)
            require(type.all { it in 'A'..'Z' || it in 'a'..'z' }) { "Invalid H3 PNG chunk type" }
            val crc = CRC32().apply { update(bytes, offset + 4, 4 + length.toInt()) }
            require(crc.value == dimension(dataEnd)) { "Invalid H3 PNG chunk CRC" }
            when (type) {
                "IHDR" -> require(offset == 8 && length == 13L) { "Unexpected H3 PNG IHDR" }
                "IDAT" -> {
                    require(!idatClosed) { "Non-contiguous H3 PNG IDAT chunks" }
                    seenIdat = true
                    idatBytes += length
                }
                "IEND" -> {
                    require(length == 0L && idatBytes > 0 &&
                        dataEnd + 4 == bytes.size) { "Invalid H3 PNG IEND or missing image data" }
                    ended = true
                }
                else -> if (seenIdat) idatClosed = true
            }
            offset = dataEnd + 4
            if (ended) break
        }
        require(ended) { "Incomplete H3 PNG image" }
        // Check the compressed stream before transmission, including CRC-valid
        // IDAT chunks with truncated rows or impossible PNG filter selectors.
        // Inflate one bounded scanline at a time, never an entire bitmap.
        val channels = when (color) { 2 -> 3; 4 -> 2; 6 -> 4; else -> 1 }
        val scanline = ByteArray(1 + (width.toInt() * channels * depth + 7) / 8)
        val inflater = java.util.zip.Inflater()
        try {
            var cursor = 8
            var row = 0
            var filled = 0
            while (cursor < bytes.size) {
                val length = dimension(cursor).toInt()
                if (length > 0 && String(bytes, cursor + 4, 4, Charsets.US_ASCII) == "IDAT") {
                    require(!inflater.finished()) { "Unexpected data after H3 PNG stream" }
                    inflater.setInput(bytes, cursor + 8, length)
                    while (!inflater.needsInput() && !inflater.finished()) {
                        val count = inflater.inflate(scanline, filled, scanline.size - filled)
                        require(count > 0 || inflater.finished() || inflater.needsInput()) { "Invalid H3 PNG stream" }
                        filled += count
                        if (filled == scanline.size) {
                            require(++row <= height && scanline[0].toInt() in 0..4) {
                                "Invalid H3 PNG row"
                            }
                            filled = 0
                        }
                    }
                    require(inflater.remaining == 0) { "Trailing H3 PNG compressed data" }
                }
                cursor += length + 12
            }
            require(inflater.finished() && filled == 0 && row == height.toInt()) { "Incomplete H3 PNG scanlines" }
        } catch (failure: java.util.zip.DataFormatException) {
            throw IllegalArgumentException("Corrupt H3 PNG stream", failure)
        } finally {
            inflater.end()
        }
        return Base64.getEncoder().encodeToString(bytes)
    }

    /**
     * Never infer settings from the 56-frame Director editing grid. The caller
     * must provide the phone's selected H3 settings and an already-remapped plan.
     */
    fun encode(
        request: DirectorShotArchive.NativeTimedGuideRequest,
        settings: Settings,
        outputPath: String
    ): JSONObject {
        require(outputPath.isNotBlank() && outputPath.startsWith("/") &&
            !outputPath.any { it.code == 0 }) { "H3 output path must be an absolute local path" }
        require(request.frames == settings.frames) {
            "Director guide positions do not match selected H3 duration"
        }
        require(request.interiorFrames.size == request.interiorImages.size &&
            request.interiorFrames.size <= 2) { "H3 supports at most two interior guides" }
        require(request.interiorFrames == request.interiorFrames.sorted().distinct() &&
            request.interiorFrames.all { it in 1 until settings.frames - 1 }) {
            "Invalid H3 interior guide frame ordering"
        }
        // Validate every input before constructing any part of the wire JSON.
        val start = png(request.startImage, settings)
        val end = png(request.endImage, settings)
        val interiors = request.interiorFrames.zip(request.interiorImages).map { (frame, file) ->
            frame to png(file, settings)
        }
        val guides = JSONArray()
        interiors.forEach { (frame, image) ->
            guides.put(JSONObject().put("frame", frame).put("image", image))
        }
        return JSONObject()
            .put("prompt", request.prompt)
            .put("out", outputPath)
            .put("width", settings.width)
            .put("height", settings.height)
            .put("frames", settings.frames)
            .put("fps", settings.fps)
            .put("image", start)
            .put("end_image", end)
            .put("timed_guides", guides)
    }
}
