package com.abrah.nightmare.canvas

import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Base64

/** Private verified media cache. No execution, H3 import, or path supplied by a peer. */
internal object DirectorMediaTransfer {
    const val CHUNK_BYTES = 32768
    private const val MAX_ASSET_BYTES = 200 * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 256L * 1024 * 1024
    private val id = Regex("[A-Za-z0-9_-]{1,128}")
    private val sha = Regex("[a-f0-9]{64}")
    private val extensions = setOf("png", "jpg", "jpeg", "webp", "glb", "wav", "mp3", "ogg", "m4a")
    private data class Asset(val hash: String, val bytes: Int, val ext: String, val sources: List<String>)

    private fun integer(value: Any?, min: Int, max: Int): Int {
        require(value is Number) { "Invalid media integer" }
        val d = value.toDouble()
        require(d.isFinite() && d in min.toDouble()..max.toDouble() && d == kotlin.math.floor(d)) { "Invalid media integer" }
        return d.toInt()
    }

    fun hash(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { stream ->
            val buffer = ByteArray(CHUNK_BYTES)
            while (true) {
                val length = stream.read(buffer)
                if (length < 0) break
                digest.update(buffer, 0, length)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    private fun privateFile(directory: File, name: String): File {
        val file = File(directory, name)
        require(file.canonicalFile == file.absoluteFile && file.canonicalFile.parentFile == directory) { "Unsafe cache path" }
        return file
    }

    // Local-only metadata. No checkpoint or filesystem path travels over Bluetooth.
    data class NativeTail(val file: File, val pair: String, val width: Int, val height: Int,
                          val frames: Int, val fps: Int, val overlap: Int, val predecessor: String = "")
    data class Output(val result: JSONObject, val frames: List<File>, val clip: File,
                      val tail: NativeTail? = null)
    private const val MAX_TAIL_BYTES = 128L * 1024 * 1024
    private fun tailInfo(tail: NativeTail): JSONObject {
        require(sha.matches(tail.pair) && tail.width in 32..1024 && tail.height in 32..1024 &&
            tail.width % 32 == 0 && tail.height % 32 == 0 && tail.fps == 24 &&
            tail.frames >= 5 && (tail.frames - 5) % 17 == 0 &&
            tail.overlap in setOf(0,5,22) && (tail.overlap == 0 && tail.predecessor.isEmpty() ||
                tail.overlap > 0 && sha.matches(tail.predecessor)))
        require(tail.file.isFile && tail.file.length() in 37..MAX_TAIL_BYTES)
        return JSONObject().put("pair",tail.pair).put("width",tail.width).put("height",tail.height)
            .put("frames",tail.frames).put("fps",tail.fps).put("overlap",tail.overlap)
            .put("predecessor",tail.predecessor).put("sha256",hash(tail.file))
    }
    data class Span(val first: Int, val frames: Int, val startUs: Long, val endUs: Long)

    // Keep the first keyframe of every clip. The following clip carries
    // either the legacy shared frame or its verified 5/22-frame native tail.
    // Trim the preceding clip's duplicate ending for BOTH video and audio;
    // use one clock to avoid cumulative drift.
    fun spans(parts: List<Part>, counts: List<Int>, fps: Int): List<Span> {
        require(fps in 1..120 && parts.isNotEmpty() && !parts.first().continuous && parts.size == counts.size)
        var cursor = 0
        return counts.mapIndexed { i, count ->
            require(count > 0)
            val keep = count - (parts.getOrNull(i + 1)?.leadingOverlap ?: 0)
            require(keep > 0)
            val first = cursor
            cursor = Math.addExact(cursor, keep)
            Span(first, keep, first * 1_000_000L / fps, cursor * 1_000_000L / fps)
        }
    }

    /** Resume the immutable assembly soundtrack without a shot lease or H3 model. */
    fun downloadAssemblySoundtrack(cache: File, request: JSONObject, key: String,
                                  fetch: (JSONObject) -> JSONObject): File? {
        val name = request.getString("soundtrack_uri")
        if (name.isEmpty()) return null
        val digest = request.getString("soundtrack_sha256")
        val ext = name.substringAfterLast('.').lowercase(java.util.Locale.ROOT)
        require(sha.matches(key) && sha.matches(digest) && ext in setOf("wav", "mp3", "ogg", "m4a"))
        val project = request.getString("project_id")
        require(id.matches(project))
        require(cache.isDirectory || cache.mkdirs())
        val final = privateFile(cache.canonicalFile, digest + "." + ext)
        if (final.exists() && (!final.isFile || final.length() !in 1..MAX_ASSET_BYTES.toLong() || hash(final) != digest)) {
            require(final.isFile && final.delete())
        }
        if (final.isFile) return final
        val part = privateFile(cache.canonicalFile, final.name + ".part")
        // A crash may occur after the final chunk was fsynced but before
        // rename. Promote the already complete, hash-verified partial without
        // requesting an out-of-range offset or destroying recovered bytes.
        if (part.isFile && part.length() in 1..MAX_ASSET_BYTES.toLong() && hash(part) == digest) {
            check(part.renameTo(final)) { "Cannot commit recovered Director soundtrack" }
            return final
        }
        var verified = false
        for (attempt in 0..1) {
            java.io.RandomAccessFile(part, "rw").use { file ->
                // The tablet rejects offset == total. A crashed download may
                // end exactly on a chunk boundary, including the final byte.
                // Re-fetch one boundary chunk so the resume request is always
                // inside the asset; the complete verified case was promoted
                // above without network access.
                val offset = if (attempt == 0 && file.length() <= MAX_ASSET_BYTES)
                    ((file.length() - 1).coerceAtLeast(0) / CHUNK_BYTES) * CHUNK_BYTES else 0L
                file.setLength(offset)
                file.seek(offset)
                var total = -1
                while (total < 0 || file.filePointer < total) {
                    val start = file.filePointer.toInt()
                    val reply = fetch(JSONObject().put("project_id", project).put("assembly_id", key)
                        .put("sha256", digest).put("offset", start))
                    require(reply.optString("type") == "ASSEMBLY_AUDIO_CHUNK" &&
                        reply.optString("project_id") == project && reply.optString("assembly_id") == key &&
                        reply.optString("sha256") == digest && reply.optInt("offset", -1) == start)
                    val bytes = integer(reply.opt("bytes"), 1, MAX_ASSET_BYTES)
                    if (total < 0) total = bytes else require(total == bytes)
                    val count = minOf(CHUNK_BYTES, total - start)
                    require(count > 0 && reply.opt("eof") == (start + count == total))
                    val encoded = reply.getString("base64")
                    require(encoded.length == ((count + 2) / 3) * 4)
                    val decoded = java.util.Base64.getDecoder().decode(encoded)
                    require(decoded.size == count)
                    file.write(decoded)
                }
                file.fd.sync()
            }
            if (part.length() in 1..MAX_ASSET_BYTES.toLong() && hash(part) == digest) {
                verified = true
                break
            }
        }
        if (!verified) {
            part.delete()
            throw IllegalArgumentException("Director assembly soundtrack SHA-256 mismatch")
        }
        check(!final.exists() && part.renameTo(final))
        return final
    }

    fun soundtrack(cache: File, request: JSONObject): File? {
        val name = request.get("soundtrack_uri")
        require(name is String)
        if (name.isEmpty()) return null
        val digest = request.getString("soundtrack_sha256")
        val ext = name.substringAfterLast('.').lowercase()
        require(sha.matches(digest) && ext in setOf("wav","mp3","ogg","m4a"))
        val file = privateFile(cache.canonicalFile, "$digest.$ext")
        require(file.isFile && file.length() in 1..MAX_ASSET_BYTES.toLong() && hash(file) == digest) {
            "Director soundtrack is missing or damaged"
        }
        return file
    }

    data class Part(val file: File, val continuous: Boolean, val digest: String,
                    val leadingOverlap: Int = if (continuous) 1 else 0) {
        init { require(if (continuous) leadingOverlap in setOf(1,5,22) else leadingOverlap == 0) }
    }

    // Only a local renderer supplies source files. Requests from the tablet
    // select a previously saved revision and never supply filesystem paths.
    private fun slot(root: File, result: JSONObject): File {
        val project = result.get("project_id")
        val shot = result.get("shot_id")
        require(project is String && id.matches(project) && shot is String && id.matches(shot))
        val revision = integer(result.opt("revision"), 1, Int.MAX_VALUE)
        val key = "$project/$shot/$revision".toByteArray(Charsets.US_ASCII)
        val name = MessageDigest.getInstance("SHA-256").digest(key).joinToString("") { "%02x".format(it.toInt() and 255) }
        return privateFile(root.canonicalFile, name)
    }

    /** Publish one immutable output directory before starting the first upload. */
    @Synchronized
    fun retain(root: File, result: JSONObject, frames: List<File>, clip: File, tail: NativeTail? = null): Output {
        val receipt = JSONObject(result.toString())
        require(receipt.opt("type") == "SHOT_COMPLETE" && receipt.opt("version") == 1)
        require((receipt.opt("clip_uri") as? String)?.isNotBlank() == true)
        val names = receipt.getJSONArray("ending_frames")
        require(frames.size in 1..8 && frames.size == names.length())
        val unique = mutableSetOf<String>()
        val files = frames + clip
        frames.forEachIndexed { index, frame ->
            val name = names.get(index)
            require(name is String && name.endsWith(".png") && id.matches(name.dropLast(4)) && unique.add(name))
            require(frame.isFile && frame.length() in 1..6L * 1024 * 1024)
        }
        require(clip.isFile && clip.length() in 12..MAX_ASSET_BYTES.toLong())
        val hashes = files.map(::hash)
        val target = slot(root, receipt)
        val native = tail?.let(::tailInfo)
        val metadata = JSONObject().put("receipt", receipt).put("hashes", org.json.JSONArray(hashes))
            .apply { if (native != null) put("native_tail",native) }.toString()
        require(metadata.toByteArray().size <= 65536)
        if (!target.exists()) {
            require(root.mkdirs() || root.isDirectory)
            val stage = privateFile(root.canonicalFile, target.name + ".partial")
            if (stage.exists()) check(stage.deleteRecursively())
            check(stage.mkdir())
            try {
                files.forEachIndexed { index, source ->
                    val copy = File(stage, if (index == frames.size) "output.mp4" else "$index.png")
                    source.inputStream().use { input ->
                        copy.outputStream().use { output ->
                            input.copyTo(output, CHUNK_BYTES)
                            output.fd.sync()
                        }
                    }
                    check(hash(copy) == hashes[index]) { "Director output changed while saving" }
                }
                if (native != null) {
                    val dest = File(stage,"tail.nmh3")
                    requireNotNull(tail).file.inputStream().use { input ->
                        dest.outputStream().use { output -> input.copyTo(output, CHUNK_BYTES); output.fd.sync() }
                    }
                    check(hash(dest) == native.getString("sha256"))
                }
                File(stage, "result.json").outputStream().use {
                    it.write(metadata.toByteArray())
                    it.fd.sync()
                }
                check(stage.renameTo(target)) { "Could not commit Director output" }
            } finally {
                if (stage.exists()) stage.deleteRecursively()
            }
        }
        val saved = restore(root, receipt)
        require(saved.result.getString("clip_uri") == receipt.getString("clip_uri") &&
            saved.result.getJSONArray("ending_frames").toString() == names.toString() &&
            saved.result.getString("project_id") == receipt.getString("project_id") &&
            saved.result.getString("shot_id") == receipt.getString("shot_id") &&
            saved.result.getInt("revision") == receipt.getInt("revision") &&
            (saved.frames + saved.clip).map(::hash) == hashes) { "Conflicting output for saved Director revision" }
        if (native != null) {
            val committed = JSONObject(File(target,"result.json").readText()).getJSONObject("native_tail")
            require(committed.toString() == native.toString()) { "Conflicting native checkpoint metadata" }
        }
        return saved
    }

    /**
     * Recover from a locally damaged render checkpoint. Only the exact
     * project/shot/revision slot is discarded; other completed shots survive.
     * A valid immutable output is always reused rather than rendered again.
     * The caller must hold the single Director rendering worker lease.
     */
    fun recoverOutput(root: File, key: JSONObject): Output? {
        val target = slot(root, key)
        if (!target.exists()) return null
        try {
            return restore(root, key)
        } catch (error: Exception) {
            // The slot name is derived exclusively from validated identifiers,
            // never a tablet-supplied path. Reject symlinks before cleanup.
            require(target.isDirectory && !java.nio.file.Files.isSymbolicLink(target.toPath())) {
                "Unsafe damaged Director checkpoint"
            }
            check(target.deleteRecursively()) {
                "Could not discard damaged Director checkpoint for regeneration"
            }
            return null
        }
    }

    fun savedOutput(root: File, key: JSONObject): Output? =
        if (slot(root, key).exists()) restore(root, key) else null

    fun restore(root: File, key: JSONObject): Output {
        val target = slot(root, key)
        val file = privateFile(target, "result.json")
        require(file.isFile && file.length() in 1..65536L) { "Missing Director result" }
        val stored = JSONObject(file.readText())
        val receipt = stored.getJSONObject("receipt")
        require(slot(root, receipt) == target && receipt.opt("type") == "SHOT_COMPLETE" && receipt.opt("version") == 1)
        require((receipt.opt("clip_uri") as? String)?.isNotBlank() == true) {
            "Invalid saved Director clip URI"
        }
        val names = receipt.getJSONArray("ending_frames")
        val count = names.length()
        val hashes = stored.getJSONArray("hashes")
        require(count in 1..8 && hashes.length() == count + 1)
        val unique = mutableSetOf<String>()
        for (index in 0 until count) {
            val name = names.get(index)
            require(name is String && name.endsWith(".png") &&
                id.matches(name.dropLast(4)) && unique.add(name)) {
                "Invalid saved Director ending frame name"
            }
        }
        for (index in 0..count) {
            require(sha.matches(hashes.getString(index))) { "Invalid saved Director media hash" }
        }
        fun verified(index: Int): File {
            val item = privateFile(target, if (index == count) "output.mp4" else "$index.png")
            val limit = if (index == count) MAX_ASSET_BYTES.toLong() else 6L * 1024 * 1024
            val minimum = if (index == count) 12L else 1L
            require(item.isFile && item.length() in minimum..limit &&
                hash(item) == hashes.getString(index)) { "Damaged Director output" }
            return item
        }
        val tail = stored.optJSONObject("native_tail")?.let { n ->
            val pair = n.getString("pair")
            val overlap = n.getInt("overlap")
            val predecessor = n.getString("predecessor")
            val width = n.getInt("width"); val height = n.getInt("height")
            val frames = n.getInt("frames"); val fps = n.getInt("fps")
            require(sha.matches(pair) && sha.matches(n.getString("sha256")) &&
                width in 32..1024 && height in 32..1024 && width % 32 == 0 && height % 32 == 0 &&
                frames >= 5 && (frames - 5) % 17 == 0 && fps == 24 &&
                overlap in setOf(0,5,22) && (overlap == 0 && predecessor.isEmpty() ||
                    overlap > 0 && sha.matches(predecessor)))
            NativeTail(privateFile(target,"tail.nmh3"),pair,width,height,frames,fps,overlap,predecessor)
        }
        return Output(receipt, (0 until count).map(::verified), verified(count),tail)
    }

    data class PriorTail(val tail: NativeTail, val clipHash: String)

    /** Match the authenticated predecessor's exact returned PNG, not the most
     * recent directory or arbitrary previous revision. Ambiguity/missing or
     * corrupt latent data falls back to the existing image continuation. */
    fun priorTail(root: File, request: DirectorH3WireRequest.PreparedLiveShot, pair: String): PriorTail? {
        val snapshot = request.snapshot
        val priorId = snapshot.optString("depends_on")
        if (priorId.isEmpty() || snapshot.getJSONObject("shot").optString("transition") != "continuous") return null
        val ending = snapshot.getJSONArray("previous_ending_frames")
        if (ending.length() != 1) return null
        val expected = hash(request.media[ending.getString(0)] ?: return null)
        val candidates = root.listFiles()?.filter { it.isDirectory && sha.matches(it.name) && !java.nio.file.Files.isSymbolicLink(it.toPath()) }
            ?.mapNotNull { dir ->
                runCatching {
                    val meta = privateFile(dir,"result.json")
                    if (!meta.isFile || meta.length() !in 1..65536L) return@runCatching null
                    val stored = JSONObject(meta.readText())
                    val key = stored.getJSONObject("receipt")
                    if (key.optString("project_id") != request.projectId ||
                        key.optString("shot_id") != priorId ||
                        stored.getJSONArray("hashes").optString(0) != expected) return@runCatching null
                    key to stored
                }.getOrNull()
            }.orEmpty()
        val (key, stored) = candidates.singleOrNull() ?: return null
        return runCatching {
            val saved = restore(root,key)
            val tail = saved.tail ?: return@runCatching null
            val native = stored.getJSONObject("native_tail")
            if (tail.pair != pair || !tail.file.isFile || tail.file.length() !in 37..MAX_TAIL_BYTES ||
                hash(tail.file) != native.getString("sha256")) return@runCatching null
            PriorTail(tail,hash(saved.clip))
        }.getOrNull()
    }

    /** Resolve only the ordered revisions that the tablet independently verified. */
    fun assemblyParts(root: File, request: JSONObject): List<Part> {
        require(request.opt("type") == "PROJECT_ASSEMBLE")
        integer(request.opt("version"), 1, 1)
        val clips = request.getJSONArray("clips")
        require(clips.length() in 1..256)
        var previousDigest: String? = null
        return (0 until clips.length()).map { i ->
            val item = clips.getJSONObject(i)
            require(item.opt("shot_id") == "shot_" + (i + 1).toString().padStart(4, '0'))
            val transition = item.get("transition")
            require(transition == "cut" || (i > 0 && transition == "continuous"))
            val key = JSONObject(item.toString()).put("project_id", request.get("project_id"))
            val output = restore(root, key)
            val digest = item.getString("sha256")
            require(output.result.get("clip_uri") == item.get("clip_uri") &&
                sha.matches(digest) && hash(output.clip) == digest) { "Director assembly revision mismatch" }
            val overlap = output.tail?.overlap ?: 0
            if (overlap > 0) require(transition == "continuous" && output.tail?.predecessor == previousDigest) {
                "Director latent continuation does not match the selected predecessor revision"
            }
            previousDigest = digest
            Part(output.clip, transition == "continuous", digest,
                if (overlap > 0) overlap else if (transition == "continuous") 1 else 0)
        }
    }

    /** Slots 0..7 hold ending PNGs. Slot 8 holds the phone-produced MP4. */
    fun sendFrames(result: JSONObject, frames: List<File>, clip: File, request: (JSONObject) -> JSONObject): org.json.JSONArray {
        val project = result.get("project_id")
        val shot = result.get("shot_id")
        require(project is String && id.matches(project) && shot is String && id.matches(shot))
        val revision = integer(result.opt("revision"), 1, Int.MAX_VALUE)
        require(result.opt("type") == "SHOT_COMPLETE" && result.opt("version") == 1 &&
            (result.opt("clip_uri") as? String)?.isNotBlank() == true)
        val names = result.getJSONArray("ending_frames")
        require(frames.size in 1..8 && names.length() == frames.size)
        val unique = mutableSetOf<String>()
        val descriptors = org.json.JSONArray()
        fun upload(index: Int, frame: File): JSONObject {
            val limit = if (index == 8) MAX_ASSET_BYTES else 6 * 1024 * 1024
            require(frame.isFile && frame.length() in 1L..limit.toLong())
            val size = frame.length().toInt()
            val digest = hash(frame)
            val identity = JSONObject().put("project_id", project).put("shot_id", shot).put("revision", revision)
                .put("index", index).put("bytes", size).put("sha256", digest)
            RandomAccessFile(frame, "r").use { file ->
                var offset = 0
                while (offset < size) {
                    file.seek(offset.toLong())
                    val bytes = ByteArray(minOf(CHUNK_BYTES, size - offset))
                    file.readFully(bytes)
                    val reply = request(JSONObject(identity.toString()).put("offset", offset)
                        .put("base64", Base64.getEncoder().encodeToString(bytes)))
                    require(reply.opt("type") == "ACK" && reply.opt("for") == "FRAME_CHUNK" &&
                        reply.opt("project_id") == project && reply.opt("shot_id") == shot &&
                        integer(reply.opt("revision"), 1, Int.MAX_VALUE) == revision &&
                        integer(reply.opt("index"), 0, 8) == index && reply.opt("sha256") == digest) {
                        "Mismatched ending frame acknowledgement"
                    }
                    // The authenticated tablet can already have later chunks
                    // from an interrupted upload. Its ACK may resume at the
                    // next persisted chunk boundary rather than this chunk's
                    // end. The final SHOT_COMPLETE receipt still validates
                    // the complete content-addressed media digest.
                    offset = integer(reply.opt("next_offset"), offset + bytes.size, size)
                    require(offset == size || offset % CHUNK_BYTES == 0)
                }
            }
            return JSONObject().put("bytes", size).put("sha256", digest)
        }
        frames.forEachIndexed { index, frame ->
            val name = names.get(index)
            require(name is String && name.endsWith(".png") && id.matches(name.dropLast(4)) && unique.add(name))
            descriptors.put(upload(index, frame).put("name", name))
        }
        result.put("clip_media", upload(8, clip))
        return descriptors
    }

    @Synchronized
    fun download(payload: JSONObject, directory: File, request: (JSONObject) -> JSONObject): Map<String, File> {
        require(payload.optString("type") == "SHOT_READY")
        val project = payload.get("project_id")
        val shot = payload.get("shot_id")
        require(project is String && id.matches(project) && shot is String && id.matches(shot))
        val revision = integer(payload.opt("revision"), 1, Int.MAX_VALUE)
        val manifest = payload.getJSONObject("media_manifest")
        integer(manifest.opt("version"), 1, 1)
        val entries = manifest.getJSONArray("assets")
        require(entries.length() <= 64)
        val seenHashes = mutableSetOf<String>()
        val seenSources = mutableSetOf<String>()
        var total = 0L
        // Validate the entire manifest before creating or downloading any file.
        val assets = (0 until entries.length()).map { i ->
            val entry = entries.getJSONObject(i)
            val hash = entry.get("sha256")
            val ext = entry.get("extension")
            require(hash is String && sha.matches(hash) && seenHashes.add(hash) && ext is String && ext in extensions)
            val bytes = integer(entry.opt("bytes"), 1, MAX_ASSET_BYTES)
            total += bytes
            require(total <= MAX_TOTAL_BYTES)
            val aliases = entry.getJSONArray("sources")
            require(aliases.length() in 1..256)
            val sources = (0 until aliases.length()).map { j ->
                val source = aliases.get(j)
                require(source is String && source.length <= 512 && !source.contains("..") && !source.contains('\\') &&
                    source.substringAfterLast('.').lowercase(java.util.Locale.ROOT) == ext &&
                    (source.startsWith("user://director_assets_v3/") || source.startsWith("user://shot_exchange_queue/assets/")) &&
                    seenSources.add(source) && seenSources.size <= 256)
                source
            }
            Asset(hash, bytes, ext, sources)
        }
        require(directory.isDirectory || directory.mkdirs()) { "Cannot create private media cache" }
        val root = directory.canonicalFile
        val resolved = linkedMapOf<String, File>()
        for (asset in assets) {
            val final = privateFile(root, "${asset.hash}.${asset.ext}")
            val part = privateFile(root, final.name + ".part")
            // A previously completed cache entry can be damaged by interrupted
            // storage writes or later disk corruption. Never return unverified
            // bytes; discard the bad entry and retrieve the exact manifest hash.
            if (final.exists() && (!final.isFile ||
                    final.length() != asset.bytes.toLong() || hash(final) != asset.hash)) {
                require(final.isFile && final.delete()) { "Cannot discard corrupt media cache" }
            }
            if (!final.exists()) {
                // Resume an interrupted transfer on chunk boundaries. If the
                // resumed bytes fail the manifest hash, retry once from byte
                // zero: an earlier crash may have left a corrupt .part file.
                // Never publish either attempt until the full SHA-256 matches.
                var verified = false
                for (attempt in 0..1) {
                    RandomAccessFile(part, "rw").use { file ->
                        val offset = if (attempt == 0 && file.length() <= asset.bytes)
                            file.length() / CHUNK_BYTES * CHUNK_BYTES else 0L
                        file.setLength(offset)
                        file.seek(offset)
                        while (file.filePointer < asset.bytes) {
                            val start = file.filePointer.toInt()
                            val reply = request(JSONObject().put("project_id", project).put("shot_id", shot)
                                .put("revision", revision).put("sha256", asset.hash).put("offset", start))
                            val count = minOf(CHUNK_BYTES, asset.bytes - start)
                            require(reply.optString("type") == "ASSET_CHUNK" && reply.opt("project_id") == project &&
                                reply.opt("shot_id") == shot && integer(reply.opt("revision"), 1, Int.MAX_VALUE) == revision &&
                                reply.opt("sha256") == asset.hash && integer(reply.opt("bytes"), 1, MAX_ASSET_BYTES) == asset.bytes &&
                                integer(reply.opt("offset"), 0, MAX_ASSET_BYTES) == start &&
                                reply.opt("eof") == (start + count == asset.bytes)) { "Invalid Director media chunk" }
                            val encoded = reply.get("base64")
                            require(encoded is String && encoded.length == ((count + 2) / 3) * 4)
                            val decoded = Base64.getDecoder().decode(encoded)
                            require(decoded.size == count) { "Invalid Director media length" }
                            file.write(decoded)
                        }
                        file.fd.sync()
                    }
                    if (part.length() == asset.bytes.toLong() && hash(part) == asset.hash) {
                        verified = true
                        break
                    }
                }
                if (!verified) {
                    part.delete()
                    throw IllegalArgumentException("Director media SHA-256 mismatch after fresh retry")
                }
                check(!final.exists() && part.renameTo(final)) { "Cannot commit verified media" }
            }
            asset.sources.forEach { resolved[it] = final }
        }
        return resolved
    }
}
