package com.abrah.nightmare.canvas

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/** An explicit user-selected current workflow export, not a generation job.
 * Keep the native graph verbatim; transport photos, not phone-local paths.
 * The tablet never tries to resolve those original paths. */
object DirectorWorkflowTransfer {
    fun prepare(context: Context, name: String, json: String): JSONObject {
        require(json.toByteArray(Charsets.UTF_8).size <= 2 * 1024 * 1024) { "Workflow is too large" }
        val graph = JSONObject(json)
        val nodes = graph.getJSONArray("nodes")
        require(nodes.length() <= 256 && graph.optInt("format") in 1..2)
        require((0 until nodes.length()).count { nodes.getJSONObject(it).optString("type") == "h3.sample" } == 1) {
            "Open a saved MiniMax H3 workflow with exactly one H3 node"
        }
        val images = JSONArray()
        val missing = JSONArray()
        var total = 0
        for (i in 0 until nodes.length()) {
            val node = nodes.getJSONObject(i)
            if (node.optString("type") != "core.image") continue
            val path = node.optJSONObject("params")?.optString("uri").orEmpty()
            if (path.isBlank()) continue
            val id = node.getString("id")
            val bytes = if (images.length() < 8) runCatching { photo(context, path) }.getOrNull() else null
            if (bytes == null || bytes.isEmpty() || bytes.size > 4 * 1024 * 1024 || total + bytes.size > 12 * 1024 * 1024) {
                missing.put(id)
                continue
            }
            total += bytes.size
            images.put(JSONObject().put("node", id)
                .put("sha256", MessageDigest.getInstance("SHA-256").digest(bytes)
                    .joinToString("") { "%02x".format(it.toInt() and 255) })
                .put("base64", Base64.encodeToString(bytes, Base64.NO_WRAP)))
        }
        return JSONObject().put("version", 1).put("id", UUID.randomUUID().toString().replace("-", ""))
            .put("name", name.take(256)).put("graph", graph).put("images", images).put("missing", missing)
            .also { require(it.toString().toByteArray(Charsets.UTF_8).size <= 24 * 1024 * 1024) }
    }

    private fun photo(context: Context, value: String): ByteArray {
        val uri = Uri.parse(value)
        val source = when (uri.scheme) {
            "content" -> ImageDecoder.createSource(context.contentResolver, uri)
            "file" -> ImageDecoder.createSource(File(requireNotNull(uri.path)))
            null -> ImageDecoder.createSource(File(value).also { require(it.isAbsolute) })
            else -> error("Unsupported local photo URI")
        }
        // Bound decoding memory and honor orientation. These are appearance
        // references; the original image on the phone is never modified.
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val w = info.size.width
            val h = info.size.height
            val ratio = minOf(1.0, 1280.0 / maxOf(w, h))
            decoder.setTargetSize(maxOf(1, (w * ratio).toInt()), maxOf(1, (h * ratio).toInt()))
        }
        try {
            val out = ByteArrayOutputStream()
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
            return out.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }
}
