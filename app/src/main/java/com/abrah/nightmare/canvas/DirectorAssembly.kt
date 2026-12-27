package com.abrah.nightmare.canvas

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer

/** Remux compatible H3 clips without another encode. Never modify the source clips. */
internal object DirectorAssembly {
    private data class Track(val file: File, val index: Int, val format: MediaFormat) {
        fun matches(other: Track): Boolean {
            fun MediaFormat.int(key: String) = if (containsKey(key)) getInteger(key) else null
            fun MediaFormat.csd(key: String) = if (containsKey(key)) getByteBuffer(key) else null
            return format.getString(MediaFormat.KEY_MIME) == other.format.getString(MediaFormat.KEY_MIME) &&
                listOf(MediaFormat.KEY_WIDTH, MediaFormat.KEY_HEIGHT, MediaFormat.KEY_CHANNEL_COUNT,
                    MediaFormat.KEY_SAMPLE_RATE).all { format.int(it) == other.format.int(it) } &&
                (0..2).all { format.csd("csd-$it") == other.format.csd("csd-$it") }
        }
    }

    private inline fun <T> read(file: File, block: (MediaExtractor) -> T): T {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(file.absolutePath)
            return block(ex)
        } finally { ex.release() }
    }

    private fun track(file: File, prefix: String): Track? = read(file) { ex ->
        val tracks = (0 until ex.trackCount).filter {
            ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith(prefix) == true
        }
        require(tracks.size <= 1) { "Ambiguous Director $prefix tracks" }
        tracks.singleOrNull()?.let { Track(file, it, ex.getTrackFormat(it)) }
    }

    private fun countFrames(track: Track, fps: Int): Int = read(track.file) { ex ->
        ex.selectTrack(track.index)
        require(ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) { "Clip does not start at a keyframe" }
        val first = ex.sampleTime
        var count = 0
        while (ex.sampleTime >= 0) {
            // Reject reordered samples, variable-rate video or a mismatched phone setting.
            require(kotlin.math.abs(ex.sampleTime - first - count * 1_000_000L / fps) <= 2000L) {
                "Incompatible Director frame timing"
            }
            count++
            ex.advance()
        }
        require(count > 0)
        count
    }

    @Synchronized
    fun assemble(root: File, cache: File, request: JSONObject, key: String, fps: Int, cancelled: () -> Boolean): File {
        require(fps > 0 && fps <= 120)
        val parts = DirectorMediaTransfer.assemblyParts(root, request)
        require(Regex("[a-f0-9]{64}").matches(key))
        val final = File(root, "film-$key.mp4")
        val checksum = File(root, "film-$key.sha256")
        if (final.exists()) {
            require(checksum.isFile && checksum.readText() == DirectorMediaTransfer.hash(final)) {
                "Damaged Director film"
            }
            return final
        }
        val videos = parts.map { requireNotNull(track(it.file, "video/")) }
        require(videos.all { it.matches(videos.first()) }) { "Shot formats require re-encoding" }
        val spans = DirectorMediaTransfer.spans(parts, videos.map { countFrames(it, fps) }, fps)
        val audio = parts.map { track(it.file, "audio/") }
        val music = DirectorMediaTransfer.soundtrack(cache, request)?.let { requireNotNull(track(it, "audio/")) }
        require(music == null || audio.all { it == null }) { "Music and shot audio require mixing" }
        val sound = music ?: audio.filterNotNull().firstOrNull()
        if (sound != null) {
            require(sound.format.getString(MediaFormat.KEY_MIME) == "audio/mp4a-latm") { "Audio requires AAC encoding" }
            require(audio.filterNotNull().all { it.matches(sound) }) { "Audio formats require resampling" }
        }
        val total = spans.last().endUs
        if (music != null) require(music.format.getLong(MediaFormat.KEY_DURATION) >= total) {
            "Soundtrack is shorter than the project"
        }
        val temp = File.createTempFile("assembly-", ".part", root)
        try {
            val muxer = MediaMuxer(temp.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val buffer = ByteBuffer.allocateDirect(8 shl 20)
            val info = MediaCodec.BufferInfo()
            fun copy(input: Track, output: Int, start: Long, end: Long, frame: Int? = null): Int =
                read(input.file) { ex ->
                    ex.selectTrack(input.index)
                    val first = ex.sampleTime
                    var n = 0
                    var last = -1L
                    while (ex.sampleTime >= 0) {
                        if (cancelled()) throw java.util.concurrent.CancellationException("Director assembly cancelled")
                        val pts = if (frame == null) start + ex.sampleTime - first
                            else (frame + n) * 1_000_000L / fps
                        if (pts >= end) break
                        require(pts > last && ex.sampleSize in 1..buffer.capacity().toLong())
                        buffer.clear()
                        val bytes = ex.readSampleData(buffer, 0)
                        check(bytes.toLong() == ex.sampleSize)
                        val sync = ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
                        info.set(0, bytes, pts, if (sync) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                        muxer.writeSampleData(output, buffer, info)
                        n++
                        last = pts
                        ex.advance()
                    }
                    check(n > 0)
                    n
                }
            try {
                val videoTrack = muxer.addTrack(videos.first().format)
                val audioTrack = sound?.let { muxer.addTrack(it.format) }
                muxer.start()
                spans.forEachIndexed { i, span ->
                    check(copy(videos[i], videoTrack, span.startUs, span.endUs, span.first) == span.frames)
                    audio[i]?.let { copy(it, checkNotNull(audioTrack), span.startUs, span.endUs) }
                }
                if (music != null) copy(music, checkNotNull(audioTrack), 0, total)
                muxer.stop()
            } finally { muxer.release() }
            if (cancelled()) throw java.util.concurrent.CancellationException("Director assembly cancelled")
            check(countFrames(checkNotNull(track(temp, "video/")), fps) == spans.sumOf { it.frames })
            if (sound != null) check(track(temp, "audio/") != null)
            checksum.outputStream().use {
                it.write(DirectorMediaTransfer.hash(temp).toByteArray())
                it.fd.sync()
            }
            check(!final.exists() && temp.renameTo(final))
            return final
        } finally { temp.delete() }
    }
}
