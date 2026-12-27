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

    private fun hash(file: File): String {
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
                // Resume only full chunk boundaries. A partial final chunk is redownloaded.
                RandomAccessFile(part, "rw").use { file ->
                    val offset = if (file.length() <= asset.bytes) file.length() / CHUNK_BYTES * CHUNK_BYTES else 0L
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
                if (part.length() != asset.bytes.toLong() || hash(part) != asset.hash) {
                    part.delete()
                    throw IllegalArgumentException("Director media SHA-256 mismatch")
                }
                check(!final.exists() && part.renameTo(final)) { "Cannot commit verified media" }
            }
            asset.sources.forEach { resolved[it] = final }
        }
        return resolved
    }
}
