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
    /** Multi-shot AAC packets cannot represent a gap-free shared dialogue clock. */
    internal fun requiresContinuousMix(
        shotCount: Int, hasShotAudio: Boolean, hasSoundtrack: Boolean,
        compatibleAac: Boolean, everyShotHasAudio: Boolean
    ): Boolean = hasSoundtrack || (hasShotAudio &&
        (shotCount > 1 || !compatibleAac || !everyShotHasAudio))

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

    /** Reject MP4s whose actual AAC sample stream ends before the video. */
    private fun requireAudioCoversFilm(file: File, expectedEndUs: Long) {
        val sound = requireNotNull(track(file, "audio/")) { "Director film lost its audio track" }
        read(sound.file) { ex ->
            ex.selectTrack(sound.index)
            var last = -1L
            var count = 0
            while (ex.sampleTime >= 0) {
                require(ex.sampleTime >= last) { "Director film audio timestamps are out of order" }
                last = ex.sampleTime
                count++
                ex.advance()
            }
            require(count > 0 && last + 250_000L >= expectedEndUs) {
                "Director film audio ends before the final shot"
            }
        }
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

    /** Finalization can resume without a loaded H3 graph. Derive the frame rate
     * from the immutable retained clip instead of the current model settings. */
    fun retainedFps(root: File, request: JSONObject): Int {
        val parts = DirectorMediaTransfer.assemblyParts(root, request)
        val video = requireNotNull(track(parts.first().file, "video/"))
        val fps = video.format.getInteger(MediaFormat.KEY_FRAME_RATE)
        require(fps in 1..120) { "Invalid retained Director clip frame rate" }
        require(parts.all { part ->
            val format = requireNotNull(track(part.file, "video/")).format
            format.containsKey(MediaFormat.KEY_FRAME_RATE) &&
                format.getInteger(MediaFormat.KEY_FRAME_RATE) == fps
        }) { "Retained Director clips have inconsistent frame rates" }
        return fps
    }

    @Synchronized
    fun assemble(root: File, cache: File, request: JSONObject, key: String, fps: Int, cancelled: () -> Boolean): File {
        require(fps > 0 && fps <= 120)
        val parts = DirectorMediaTransfer.assemblyParts(root, request)
        require(Regex("[a-f0-9]{64}").matches(key))
        val final = File(root, "film-$key.mp4")
        val checksum = File(root, "film-$key.sha256")
        if (final.exists()) {
            if (cancelled()) throw java.util.concurrent.CancellationException("Director assembly cancelled")
            // The final MP4 may have been atomically renamed just before a
            // process crash, leaving its sidecar unwritten. Recover the sidecar
            // from the verified finalized media rather than rerendering shots.
            // A missing sidecar is recoverable only if the published MP4
            // contains every frame from the immutable retained shot clips.
            val sourceCounts = parts.map { part ->
                countFrames(requireNotNull(track(part.file, "video/")), fps)
            }
            // Continuous shot boundaries intentionally discard one duplicate
            // frame. The recovered film must match the assembled timeline,
            // not the untrimmed sum of its source clips.
            val expectedFrames = DirectorMediaTransfer.spans(parts, sourceCounts, fps).sumOf { it.frames }
            require(countFrames(requireNotNull(track(final, "video/")), fps) == expectedFrames) {
                "Recovered Director film is incomplete"
            }
            // A completed movie must be self-consistent with the current
            // immutable shot formats, not merely have the expected length.
            val recoveredVideo = requireNotNull(track(final, "video/"))
            require(recoveredVideo.matches(requireNotNull(track(parts.first().file, "video/")))) {
                "Recovered Director film has an incompatible video track"
            }
            // A film recovered after an interrupted sidecar write must still
            // contain its audio track when the original rendered shots carry
            // audio. Frame count and video codec alone cannot establish that
            // the final MP4 preserved the project's sound.
            val sourceHasAudio = parts.any { track(it.file, "audio/") != null }
            val soundtrackRequested = DirectorMediaTransfer.soundtrack(cache, request) != null
            if (sourceHasAudio || soundtrackRequested) {
                requireAudioCoversFilm(final, expectedFrames * 1_000_000L / fps)
            }
            val actual = DirectorMediaTransfer.hash(final)
            if (!checksum.isFile) {
                val recovered = File(root, "film-$key.sha256.tmp")
                recovered.outputStream().use { out ->
                    out.write(actual.toByteArray(Charsets.US_ASCII))
                    out.fd.sync()
                }
                check(recovered.renameTo(checksum)) { "Cannot recover film checksum" }
            }
            require(checksum.readText().trim() == actual) { "Damaged Director film" }
            return final
        }
        val videos = parts.map { requireNotNull(track(it.file, "video/")) }
        require(videos.all { it.matches(videos.first()) }) { "Shot formats require re-encoding" }
        val spans = DirectorMediaTransfer.spans(parts, videos.map { countFrames(it, fps) }, fps)
        val audio = parts.map { track(it.file, "audio/") }
        val selectedSoundtrack = DirectorMediaTransfer.soundtrack(cache, request)
        val firstAudio = audio.filterNotNull().firstOrNull()
        // A multi-shot film needs one sample-clock audio timeline, even when
        // every source happens to use compatible AAC. Independently remuxing
        // AAC packets at shot boundaries can preserve encoder delay, leave
        // audible gaps, and lose short dialogue at continuous-frame trims.
        // The streaming mixer trims/pads each shot to its exact retained
        // video span, inserts silence where a shot has no audio, and loops
        // the selected soundtrack across the entire film.
        // Single-shot compatible AAC without external music can still be
        // remuxed losslessly.
        val needsMix = requiresContinuousMix(
            parts.size, firstAudio != null, selectedSoundtrack != null,
            firstAudio != null && firstAudio.format.getString(MediaFormat.KEY_MIME) == "audio/mp4a-latm" &&
                audio.filterNotNull().all { it.matches(firstAudio) },
            audio.all { it != null }
        )
        val total = spans.last().endUs
        val temp = File.createTempFile("assembly-", ".part", root)
        var mixed: File? = null
        try {
            if (needsMix) mixed = DirectorAudioMix.render(root, selectedSoundtrack,
                audio.map { it?.file }, spans, fps, cancelled)
            val sound = mixed?.let { requireNotNull(track(it, "audio/")) } ?: firstAudio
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
                    if (mixed == null) audio[i]?.let {
                        copy(it, checkNotNull(audioTrack), span.startUs, span.endUs)
                    }
                }
                if (mixed != null) {
                    copy(checkNotNull(sound), checkNotNull(audioTrack), 0L, total)
                }
                muxer.stop()
            } finally { muxer.release() }
            if (cancelled()) throw java.util.concurrent.CancellationException("Director assembly cancelled")
            check(countFrames(checkNotNull(track(temp, "video/")), fps) == spans.sumOf { it.frames })
            if (sound != null) requireAudioCoversFilm(temp, total)
            // Publish the complete movie first. If interrupted before the
            // checksum is durable, the next attempt repairs the sidecar.
            val digest = DirectorMediaTransfer.hash(temp)
            check(!final.exists() && temp.renameTo(final))
            val sidecar = File(root, "film-$key.sha256.tmp")
            sidecar.outputStream().use { out ->
                out.write(digest.toByteArray(Charsets.US_ASCII))
                out.fd.sync()
            }
            check(sidecar.renameTo(checksum)) { "Cannot publish film checksum" }
            return final
        } finally {
            temp.delete()
            mixed?.delete()
        }
    }
}
