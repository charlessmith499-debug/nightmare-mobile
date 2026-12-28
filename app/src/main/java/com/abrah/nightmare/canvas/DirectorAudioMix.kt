package com.abrah.nightmare.canvas

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException

/**
 * Offline final-film audio mixer. Decode one shot at a time; no whole-film
 * PCM array or second video encode. A selected soundtrack loops on the global
 * sample clock, while shot audio is trimmed/padded to its exact video span.
 */
internal object DirectorAudioMix {
    private const val RATE = 48_000
    private const val CHANNELS = 2
    private const val TIMEOUT = 10_000L

    internal fun sampleFrames(videoFrame: Int, fps: Int): Long =
        videoFrame.toLong() * RATE / fps

    // Keep the soundtrack level constant across dialogue and silent shots.
    // Reserve headroom for voice/sound + music; never overflow a PCM sample.
    internal fun mixSample(voice: Int, music: Int, hasShotAudio: Boolean, hasMusic: Boolean): Short {
        val speechGain = if (hasMusic) 0.80 else 1.0
        val musicGain = if (hasShotAudio) 0.25 else 1.0
        return (voice * speechGain + music * musicGain).toInt()
            .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
    }

    private fun checkCancelled(cancelled: () -> Boolean) {
        if (cancelled()) throw CancellationException("Director audio assembly cancelled")
    }

    /** Streaming linear resampling preserves phase between codec buffers. */
    internal class Normalizer(
        private val out: BufferedOutputStream,
        private val sourceRate: Int,
        private val channels: Int,
        private val encoding: Int,
        private val limit: Long
    ) {
        init {
            require(sourceRate in 8_000..192_000 && channels in 1..2) { "Unsupported Director audio layout" }
            require(encoding in setOf(AudioFormat.ENCODING_PCM_16BIT,
                AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_8BIT)) { "Unsupported Director PCM format" }
        }
        private var consumed = 0L
        var written = 0L
            private set
        private var left = 0
        private var right = 0
        private val bytes = when (encoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> 4
            AudioFormat.ENCODING_PCM_8BIT -> 1
            else -> 2
        }

        private fun emit(l: Int, r: Int) {
            if (written >= limit) return
            out.write(l and 255); out.write((l shr 8) and 255)
            out.write(r and 255); out.write((r shr 8) and 255)
            written++
        }

        fun append(input: ByteBuffer) {
            input.order(ByteOrder.nativeOrder())
            require(input.remaining() % (bytes * channels) == 0) { "Partial Director PCM frame" }
            fun readSample(): Int = when (encoding) {
                AudioFormat.ENCODING_PCM_FLOAT -> {
                    val n = input.float
                    require(n.isFinite())
                    (n.coerceIn(-1f,1f) * 32767f).toInt()
                }
                AudioFormat.ENCODING_PCM_8BIT -> ((input.get().toInt() and 255) - 128) * 256
                else -> input.short.toInt()
            }
            while (input.hasRemaining() && written < limit) {
                val l = readSample()
                val r = if (channels == 1) l else readSample()
                while (written < limit && written * sourceRate <= consumed * RATE) {
                    val fraction = if (consumed == 0L) 1.0 else
                        (written * sourceRate - (consumed - 1) * RATE).toDouble() / RATE
                    emit((left + (l - left) * fraction).toInt(),
                        (right + (r - right) * fraction).toInt())
                }
                left = l; right = r; consumed++
            }
        }

        fun finish() {
            while (consumed > 0 && written < limit && written * sourceRate < consumed * RATE)
                emit(left, right)
        }
    }

    private fun normalize(source: File, dest: File, limit: Long, cancelled: () -> Boolean) {
        require(limit > 0)
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        try {
            extractor.setDataSource(source.absolutePath)
            val tracks = (0 until extractor.trackCount).filter {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            }
            require(tracks.size == 1) { "Expected one Director audio track" }
            val index = tracks.single()
            extractor.selectTrack(index)
            val format = extractor.getTrackFormat(index)
            val mime = requireNotNull(format.getString(MediaFormat.KEY_MIME))
            BufferedOutputStream(FileOutputStream(dest)).use { output ->
                var normalizer: Normalizer? = null
                fun writer(fmt: MediaFormat): Normalizer {
                    return normalizer ?: Normalizer(output, fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                        fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT),
                        if (fmt.containsKey(MediaFormat.KEY_PCM_ENCODING))
                            fmt.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT,
                        limit).also { normalizer = it }
                }
                if (mime == MediaFormat.MIMETYPE_AUDIO_RAW) {
                    val target = writer(format)
                    val buffer = ByteBuffer.allocateDirect(1 shl 20)
                    while (extractor.sampleTime >= 0 && target.written < limit) {
                        checkCancelled(cancelled)
                        require(extractor.sampleSize in 1..buffer.capacity().toLong()) { "Oversized raw audio packet" }
                        buffer.clear()
                        val size = extractor.readSampleData(buffer, 0)
                        require(size > 0)
                        buffer.position(0); buffer.limit(size)
                        target.append(buffer)
                        extractor.advance()
                    }
                } else {
                    val codec = MediaCodec.createDecoderByType(mime).also { decoder = it }
                    codec.configure(format, null, null, 0)
                    codec.start()
                    val info = MediaCodec.BufferInfo()
                    var inputDone = false
                    var outputDone = false
                    var lastProgress = android.os.SystemClock.elapsedRealtime()
                    while (!outputDone && (normalizer?.written ?: 0L) < limit) {
                        checkCancelled(cancelled)
                        var progress = false
                        if (!inputDone) {
                            val id = codec.dequeueInputBuffer(TIMEOUT)
                            if (id >= 0) {
                                val buffer = checkNotNull(codec.getInputBuffer(id))
                                buffer.clear()
                                val size = extractor.readSampleData(buffer, 0)
                                if (size < 0) {
                                    codec.queueInputBuffer(id, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    inputDone = true
                                } else {
                                    require(size <= buffer.capacity())
                                    codec.queueInputBuffer(id, 0, size, extractor.sampleTime.coerceAtLeast(0), 0)
                                    extractor.advance()
                                }
                                progress = true
                            }
                        }
                        val id = codec.dequeueOutputBuffer(info, TIMEOUT)
                        when {
                            id == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                require(normalizer == null) { "Director audio format changed during decoding" }
                                progress = true
                            }
                            id >= 0 -> {
                                try {
                                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                                        val buffer = checkNotNull(codec.getOutputBuffer(id))
                                        buffer.position(info.offset); buffer.limit(info.offset + info.size)
                                        writer(codec.outputFormat).append(buffer)
                                    }
                                    outputDone = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                                } finally { codec.releaseOutputBuffer(id, false) }
                                progress = true
                            }
                        }
                        if (progress) lastProgress = android.os.SystemClock.elapsedRealtime()
                        check(android.os.SystemClock.elapsedRealtime() - lastProgress < 30_000) { "Director audio decoder stopped responding" }
                    }
                }
                val completed = checkNotNull(normalizer) { "No decoded Director audio" }
                completed.finish()
                require(completed.written > 0) { "Empty Director audio" }
            }
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            extractor.release()
        }
    }

    /** Read a stereo PCM frame without allocating a pair for every sample. */
    internal class StereoReader(private val file: File, private val loop: Boolean) : AutoCloseable {
        private var input = BufferedInputStream(FileInputStream(file))
        fun next(): Int {
            var l = input.read()
            if (l < 0) {
                if (!loop) return 0
                input.close()
                input = BufferedInputStream(FileInputStream(file))
                l = input.read()
                check(l >= 0)
            }
            val lh = input.read(); val r = input.read(); val rh = input.read()
            check(lh >= 0 && r >= 0 && rh >= 0)
            return l or (lh shl 8) or (r shl 16) or (rh shl 24)
        }
        override fun close() = input.close()
    }

    /** Return a temporary, single-track AAC MP4. Caller deletes after video remux. */
    fun render(
        root: File,
        soundtrack: File?,
        shots: List<File?>,
        spans: List<DirectorMediaTransfer.Span>,
        fps: Int,
        cancelled: () -> Boolean
    ): File {
        require(shots.size == spans.size && spans.isNotEmpty() && (soundtrack != null || shots.any { it != null }))
        val totalFrames = sampleFrames(spans.last().first + spans.last().frames, fps)
        val work = File.createTempFile("director-pcm-", ".work", root)
        check(work.delete() && work.mkdir())
        val out = File.createTempFile("director-audio-", ".m4a", root)
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var music: StereoReader? = null
        var voice: StereoReader? = null
        var success = false
        try {
            val musicPcm = File(work, "music.pcm")
            if (soundtrack != null) {
                normalize(soundtrack, musicPcm, totalFrames, cancelled)
                music = StereoReader(musicPcm, true)
            }
            val voicePcm = File(work, "shot.pcm")
            // Duck music only during a shot with an actual audio track.
            // A project-wide flag incorrectly reduced soundtrack volume
            // throughout silent shots whenever any other shot had dialogue.
            var currentShotHasAudio = false
            var spanIndex = -1
            var nextBoundary = 0L
            var fed = 0L
            fun enterSpan() {
                voice?.close(); voice = null
                voicePcm.delete()
                spanIndex++
                val span = spans[spanIndex]
                nextBoundary = sampleFrames(span.first + span.frames, fps)
                currentShotHasAudio = shots[spanIndex] != null
                shots[spanIndex]?.let {
                    normalize(it, voicePcm, nextBoundary - fed, cancelled)
                    voice = StereoReader(voicePcm, false)
                }
            }
            val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, CHANNELS).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 shl 10)
            }
            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).also { encoder = it }
            val container = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).also { muxer = it }
            codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            var track = -1
            var inputDone = false
            var outputDone = false
            val info = MediaCodec.BufferInfo()
            var packets = 0
            var firstPts: Long? = null
            var lastPts = -1L
            var lastProgress = android.os.SystemClock.elapsedRealtime()
            while (!outputDone) {
                checkCancelled(cancelled)
                var progress = false
                if (!inputDone) {
                    val id = codec.dequeueInputBuffer(TIMEOUT)
                    if (id >= 0) {
                        val buffer = checkNotNull(codec.getInputBuffer(id))
                        buffer.clear(); buffer.order(ByteOrder.nativeOrder())
                        val first = fed
                        val count = minOf(buffer.capacity().toLong() / 4, totalFrames - fed).toInt()
                        repeat(count) {
                            if (fed == nextBoundary) enterSpan()
                            val v = voice?.next() ?: 0
                            val m = music?.next() ?: 0
                            buffer.putShort(mixSample(v.toShort().toInt(), m.toShort().toInt(), currentShotHasAudio, soundtrack != null))
                            buffer.putShort(mixSample((v shr 16).toShort().toInt(), (m shr 16).toShort().toInt(), currentShotHasAudio, soundtrack != null))
                            fed++
                        }
                        inputDone = count == 0
                        codec.queueInputBuffer(id, 0, count * 4, first * 1_000_000L / RATE,
                            if (inputDone) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                        progress = true
                    }
                }
                while (true) {
                    val id = codec.dequeueOutputBuffer(info, if (inputDone) TIMEOUT else 0)
                    if (id == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        check(track < 0)
                        track = container.addTrack(codec.outputFormat)
                        container.start()
                        progress = true
                        continue
                    }
                    if (id < 0) break
                    try {
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            check(track >= 0)
                            val startPts = firstPts ?: info.presentationTimeUs.also { firstPts = it }
                            info.presentationTimeUs -= startPts
                            check(info.presentationTimeUs > lastPts)
                            val buffer = checkNotNull(codec.getOutputBuffer(id))
                            buffer.position(info.offset); buffer.limit(info.offset + info.size)
                            container.writeSampleData(track, buffer, info)
                            lastPts = info.presentationTimeUs
                            packets++
                        }
                        outputDone = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    } finally { codec.releaseOutputBuffer(id, false) }
                    progress = true
                    if (outputDone) break
                }
                if (progress) lastProgress = android.os.SystemClock.elapsedRealtime()
                check(android.os.SystemClock.elapsedRealtime() - lastProgress < 30_000) { "Director AAC encoder stopped responding" }
            }
            check(packets > 0 && fed == totalFrames)
            container.stop()
            success = true
            return out
        } finally {
            runCatching { voice?.close() }
            runCatching { music?.close() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { muxer?.release() }
            work.deleteRecursively()
            if (!success) out.delete()
        }
    }
}
