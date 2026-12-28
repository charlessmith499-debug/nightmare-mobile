package com.abrah.nightmare.canvas

import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * Phone-owned durable record of the exact tablet-leased shot revision.
 * Never stores a pairing token, peer-controlled path, or executable payload.
 * The tablet remains authoritative for accepting the completed result.
 */
internal class DirectorPendingLease(private val file: File) {
    private val safeId = Regex("[A-Za-z0-9_-]{1,128}")

    private fun validate(request: JSONObject) {
        val version = request.opt("version")
        // Godot parses and re-serializes JSON numbers as doubles. Accept
        // exactly 1.0, not strings, fractions, or another protocol version.
        require(request.optString("type") == "SHOT_READY" && version is Number &&
            version.toDouble() == 1.0 && request.opt("require_clip") == true)
        val project = request.optString("project_id")
        val shot = request.optString("shot_id")
        val revision = request.opt("revision")
        require(safeId.matches(project) && safeId.matches(shot) &&
            revision is Number && revision.toDouble().isFinite() &&
            revision.toDouble() in 1.0..Int.MAX_VALUE.toDouble() &&
            revision.toDouble() == kotlin.math.floor(revision.toDouble()))
        require(request.optJSONObject("shot") != null &&
            request.optJSONObject("references") != null &&
            request.optJSONObject("media_manifest") != null)
    }

    @Synchronized fun load(): JSONObject? {
        // A process may die after fsync of the new lease but before rename.
        // Never pull a different shot while an orphaned pending journal exists.
        // The operator must reconcile this durable evidence rather than
        // silently treating it as an empty queue.
        val temporary = File(file.parentFile, file.name + ".tmp")
        if (temporary.exists()) {
            require(temporary.isFile && temporary.length() in 1..1_048_576L) {
                "Damaged Director pending lease transaction"
            }
            if (!file.exists()) {
                val interrupted = JSONObject(temporary.readText(Charsets.UTF_8))
                validate(interrupted)
                check(temporary.renameTo(file)) { "Cannot recover interrupted Director lease" }
            } else {
                // The committed journal wins; a leftover transaction cannot
                // replace a revision that may already have been rendered.
                val committed = JSONObject(file.readText(Charsets.UTF_8))
                validate(committed)
                check(temporary.delete()) { "Cannot discard stale Director lease transaction" }
            }
        }
        if (!file.exists()) return null
        require(file.isFile && file.length() in 1..1_048_576L) {
            "Damaged Director pending lease; do not pull another revision"
        }
        val request = JSONObject(file.readText(Charsets.UTF_8))
        validate(request)
        return request
    }

    @Synchronized fun save(request: JSONObject) {
        validate(request)
        val existing = load()
        if (existing != null) {
            require(existing.toString() == request.toString()) {
                "Another Director revision is already leased to this phone"
            }
            return
        }
        val encoded = request.toString().toByteArray(Charsets.UTF_8)
        require(encoded.size in 1..1_048_576) { "Oversized Director lease" }
        check(file.parentFile?.mkdirs() == true || file.parentFile?.isDirectory == true)
        val temporary = File(file.parentFile, file.name + ".tmp")
        try {
            temporary.outputStream().use { output ->
                output.write(encoded)
                output.fd.sync()
            }
            check(temporary.renameTo(file)) { "Cannot commit Director pending lease" }
        } finally {
            if (temporary.exists()) temporary.delete()
        }
    }

    /** Only an acknowledged matching revision may release the lease. */
    @Synchronized fun clear(request: JSONObject) {
        val existing = load() ?: throw IOException("Director lease disappeared before acknowledgment")
        validate(request)
        require(existing.toString() == request.toString()) {
            "Cannot clear a different Director shot revision"
        }
        check(file.delete()) { "Cannot clear acknowledged Director lease" }
    }
}

/** Keep the terminal assembly request until the acknowledged film has been
 * published on the phone. A restart after PROJECT_COMPLETE must not lose it. */
internal class DirectorPendingAssembly(private val file: File) {
    companion object {
        fun inDirectory(root: File) = DirectorPendingAssembly(File(root, "director-pending-assembly-v1.json"))
    }

    private fun key(envelope: JSONObject): String {
        require(envelope.optString("type") == "QUEUED")
        val name = envelope.getString("filename")
        require(Regex("PROJECT_ASSEMBLE_[a-f0-9]{64}[.]json").matches(name))
        val payload = envelope.getJSONObject("payload")
        val version = payload.opt("version")
        require(payload.optString("type") == "PROJECT_ASSEMBLE" &&
            version is Number && version.toDouble() == 1.0 &&
            Regex("[A-Za-z0-9_-]{1,128}").matches(payload.optString("project_id")))
        return name.removePrefix("PROJECT_ASSEMBLE_").removeSuffix(".json")
    }

    private fun read(path: File): JSONObject {
        require(path.isFile && path.length() in 1..1_048_576L) {
            "Damaged Director assembly journal"
        }
        return JSONObject(path.readText(Charsets.UTF_8)).also { key(it) }
    }

    @Synchronized fun load(): JSONObject? {
        val temporary = File(file.parentFile, file.name + ".tmp")
        if (temporary.exists()) {
            read(temporary)
            if (!file.exists()) check(temporary.renameTo(file)) { "Cannot recover Director assembly" }
            else {
                read(file)
                check(temporary.delete()) { "Cannot discard stale Director assembly transaction" }
            }
        }
        return if (file.exists()) read(file) else null
    }

    @Synchronized fun save(envelope: JSONObject) {
        key(envelope)
        val existing = load()
        if (existing != null) {
            require(existing.toString() == envelope.toString()) { "Another Director film is pending publication" }
            return
        }
        val bytes = envelope.toString().toByteArray(Charsets.UTF_8)
        require(bytes.size in 1..1_048_576)
        check(file.parentFile?.mkdirs() == true || file.parentFile?.isDirectory == true)
        val temporary = File(file.parentFile, file.name + ".tmp")
        try {
            temporary.outputStream().use {
                it.write(bytes)
                it.fd.sync()
            }
            check(temporary.renameTo(file)) { "Cannot commit Director assembly journal" }
        } finally {
            if (temporary.exists()) temporary.delete()
        }
    }

    @Synchronized fun clearForFilm(filename: String) {
        val pending = load() ?: throw IOException("Director assembly journal disappeared before publication")
        require(filename == "film-${key(pending)}.mp4") { "Cannot settle a different Director film" }
        check(file.delete()) { "Cannot release published Director assembly" }
    }
}
