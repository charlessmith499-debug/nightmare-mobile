package com.abrah.nightmare.bridge

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.PowerManager
import android.util.Base64
import com.abrah.nightmare.DeviceProbe
import com.abrah.nightmare.npu.H3ReferenceSheet
import org.json.JSONObject

/** First heterogeneous adapter: ordinary Android bitmap work, no Qualcomm runtime.
 * Requests are accepted only for the active paired job on the non-inference peer.
 * Keep the request and decoded pixels bounded even on a malicious or broken peer.
 */
internal object StudioAssist {
    const val VERSION = 1
    const val MAX_INPUT = 4 * 1024 * 1024
    const val MAX_PIXELS = 8L * 1024 * 1024

    fun ready(context: Context): Boolean {
        val memory = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(memory)
        return !DeviceProbe.caps().qualcomm && !memory.lowMemory &&
            memory.availMem >= 768L * 1024 * 1024 &&
            context.getSystemService(PowerManager::class.java).currentThermalStatus < 3
    }

    fun validateShape(width: Int, height: Int, roles: Set<String>) {
        require(width in 1..2048 && height in 1..2048)
        require(roles.size in 2..4 && roles.all { it in H3ReferenceSheet.ports })
    }

    fun request(job: String, width: Int, height: Int, images: Map<String, ByteArray>): JSONObject {
        validateShape(width, height, images.keys)
        require(images.values.sumOf { it.size.toLong() } in 1..MAX_INPUT.toLong())
        val data = JSONObject()
        for ((role, bytes) in images) {
            require(bytes.isNotEmpty())
            data.put(role, Base64.encodeToString(bytes, Base64.NO_WRAP))
        }
        return JSONObject().put("op", "assist_board").put("version", VERSION)
            .put("job", job).put("width", width).put("height", height).put("images", data)
    }

    fun board(context: Context, request: JSONObject, authorizedJob: String): ByteArray {
        require(authorizedJob.isNotBlank() && request.getString("job") == authorizedJob)
        require(request.getInt("version") == VERSION && ready(context))
        val width = request.getInt("width")
        val height = request.getInt("height")
        val data = request.getJSONObject("images")
        val roles = data.keys().asSequence().toSet()
        validateShape(width, height, roles)
        require(roles.sumOf { data.getString(it).length.toLong() } <= 4L * MAX_INPUT / 3 + 16)
        val bitmaps = mutableMapOf<String, Bitmap>()
        var bytesTotal = 0L
        var pixels = 0L
        try {
            for (role in roles) {
                val bytes = Base64.decode(data.getString(role), Base64.NO_WRAP)
                bytesTotal += bytes.size
                require(bytesTotal <= MAX_INPUT)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                require(bounds.outWidth > 0 && bounds.outHeight > 0)
                pixels += bounds.outWidth.toLong() * bounds.outHeight
                require(pixels <= MAX_PIXELS)
                val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
                bitmaps[role] = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts))
            }
            return H3ReferenceSheet.encode(width, height, roles) { bitmaps.getValue(it) }
        } finally {
            bitmaps.values.forEach { it.recycle() }
        }
    }

    fun validBoard(bytes: ByteArray, width: Int, height: Int): Boolean {
        if (bytes.isEmpty() || bytes.size > MAX_INPUT) return false
        val scale = minOf(1.0, 1024.0 / maxOf(width, height))
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        return bounds.outWidth == (width * scale).toInt().coerceAtLeast(1) &&
            bounds.outHeight == (height * scale).toInt().coerceAtLeast(1) &&
            bounds.outMimeType == "image/png"
    }
}
