package com.abrah.nightmare.canvas

import com.abrah.nightmare.npu.H3Node
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Base64

/**
 * Explicit Director -> H3 /video wire representation.
 *
 * IMPORTANT: constructing this payload does not authorize sending it.
 * The current endpoint must reject timed guides until ABI 112 and the native
 * stable-diffusion.cpp guide mapping have been verified together.
 */
object DirectorH3WireRequest {
    data class Settings(val width: Int, val height: Int, val frames: Int, val fps: Int) {
        init {
            require(width >= 256 && height >= 256 && width % 32 == 0 && height % 32 == 0) {
                "H3 dimensions must be >=256 and multiples of 32"
            }
            require(frames in H3Node.LENGTHS) { "H3 selected frame count is unsupported" }
            require(fps == 24) { "H3 selected FPS must match the model's 24 FPS" }
        }
    }

    private fun png(file: File, settings: Settings): String {
        require(file.isFile && file.length() in 8L..16_000_000L) { "Invalid H3 guide image file" }
        val bytes = file.readBytes()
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
        require(dimension(16) == settings.width.toLong() &&
            dimension(20) == settings.height.toLong()) {
            "H3 guide dimensions must match selected output dimensions"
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
        val guides = JSONArray()
        request.interiorFrames.zip(request.interiorImages).forEach { (frame, file) ->
            guides.put(JSONObject().put("frame", frame).put("image", png(file, settings)))
        }
        return JSONObject()
            .put("prompt", request.prompt)
            .put("out", outputPath)
            .put("width", settings.width)
            .put("height", settings.height)
            .put("frames", settings.frames)
            .put("fps", settings.fps)
            .put("image", png(request.startImage, settings))
            .put("end_image", png(request.endImage, settings))
            .put("timed_guides", guides)
    }
}
