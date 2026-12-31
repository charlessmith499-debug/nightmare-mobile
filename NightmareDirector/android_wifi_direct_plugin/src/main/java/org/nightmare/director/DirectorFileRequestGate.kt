package org.nightmare.director

import java.io.InputStream
import java.io.OutputStream
import java.util.Locale

/** Android-independent file selection contract, shared by the real picker and JVM tests. */
internal enum class DirectorFileRole(val gallery: Boolean, val mime: String, val filters: List<String> = emptyList()) {
    CHARACTER(true, "image/*"),
    BACKGROUND(true, "image/*"),
    OBJECT_IMAGE(true, "image/*"),
    OBJECT_3D(true, "image/*"),
    PROJECT(false, "*/*", listOf("application/json", "text/plain", "application/zip", "application/x-zip-compressed", "application/octet-stream")),
    RESULT(false, "*/*", listOf("application/json", "text/plain", "application/octet-stream")),
    OBJECT(false, "*/*", listOf("model/gltf-binary", "application/octet-stream")),
    SOUNDTRACK(false, "audio/*");

    companion object {
        fun fromRole(role: String): DirectorFileRole? = values().firstOrNull { it.name.lowercase(Locale.ROOT) == role }
    }

    val maxPhotos: Int get() = when(this) {
        CHARACTER -> 5
        OBJECT_IMAGE, OBJECT_3D -> 4
        else -> 1
    }

    fun extension(displayName: String, contentType: String): String? {
        val mimeType = contentType.substringBefore(';').trim().lowercase(Locale.ROOT)
        val extension = displayName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val allowed = when (this) {
            CHARACTER, BACKGROUND, OBJECT_IMAGE, OBJECT_3D -> setOf("png", "jpg", "jpeg", "webp", "heic", "heif")
            PROJECT -> setOf("json", "zip")
            RESULT -> setOf("json")
            OBJECT -> setOf("glb")
            SOUNDTRACK -> setOf("mp3", "wav")
        }
        if (extension in allowed) return extension
        val byMime = when (mimeType) {
            "image/png" -> "png"
            "image/jpeg" -> "jpg"
            "image/webp" -> "webp"
            "image/heic" -> "heic"
            "image/heif" -> "heif"
            "application/json" -> "json"
            "application/zip", "application/x-zip-compressed" -> "zip"
            "model/gltf-binary" -> "glb"
            "audio/mpeg", "audio/mp3" -> "mp3"
            "audio/wav", "audio/x-wav", "audio/wave", "audio/vnd.wave" -> "wav"
            else -> null
        }
        return byMime?.takeIf { it in allowed }
    }

    fun byteLimit(extension: String): Long = when {
        this == PROJECT && extension == "zip" -> 603_979_776L
        this == SOUNDTRACK -> 200_000_000L
        else -> 33_554_432L
    }
}

/** One native request at a time. Claim the matching Android result once, keep it
 * active while a stream is being copied, and release it before signaling Godot.
 * Call only on the Android main looper. */
internal class DirectorFileRequestGate {
    sealed class Operation {
        data class Import(val role: DirectorFileRole) : Operation()
        data class Save(val source: java.io.File, val name: String) : Operation()
    }
    class Ticket(val code: Int, val operation: Operation)
    private var nextCode = 47921
    private var active: Ticket? = null
    private var claimed = false
    val busy: Boolean get() = active != null

    fun begin(operation: Operation): Ticket? {
        if (busy) return null
        val ticket = Ticket(nextCode, operation)
        nextCode = if (nextCode == 48920) 47921 else nextCode + 1
        active = ticket
        claimed = false
        return ticket
    }

    fun claim(code: Int): Ticket? {
        val ticket = active ?: return null
        if (ticket.code != code || claimed) return null
        claimed = true
        return ticket
    }

    fun finish(ticket: Ticket): Boolean {
        if (active !== ticket) return false
        active = null
        claimed = false
        return true
    }

    fun clear() { active = null; claimed = false }
}

internal fun copyDirectorFile(input: InputStream, output: OutputStream, limit: Long): Long {
    val buffer = ByteArray(65536)
    var total = 0L
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        if (count == 0) continue
        require(count.toLong() <= limit - total) { "Selected file is too large" }
        output.write(buffer, 0, count)
        total += count
    }
    require(total > 0L) { "Selected file is empty" }
    return total
}
