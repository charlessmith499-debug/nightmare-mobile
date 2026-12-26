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
        require(dimension(16) == settings.width.toLong() &&
            dimension(20) == settings.height.toLong()) {
            "H3 guide dimensions must match selected output dimensions"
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
