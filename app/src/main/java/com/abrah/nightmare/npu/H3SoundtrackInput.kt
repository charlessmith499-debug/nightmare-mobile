package com.abrah.nightmare.npu

import android.content.Context
import android.net.Uri
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Import a soundtrack once, before inference. PCM16 WAV is read directly.
 * Compressed audio is decoded sequentially into a private, seekable temporary
 * PCM WAV containing only the planned video span. No whole-song RAM buffer,
 * repeated MP3 seeks, or user-visible conversion step.
 */
object H3SoundtrackInput {
    class Prepared internal constructor(val file: File, private val temporary: Boolean) : Closeable {
        override fun close() {
            if (temporary) file.delete()
        }
    }

    fun prepare(source: File, cacheDir: File, parts: Int, frames: Int, fps: Int,
                cancelled: () -> Boolean = { false }): Prepared {
        require(source.isFile && source.canRead()) { "Soundtrack file is not readable" }
        require(parts in 1..120 && frames > 0 && fps in 1..120)
        val targetFrames = (parts - 1L) * (frames - 1L) + frames
        // Validate existing PCM WAV first; otherwise let Android inspect the container.
        val direct = runCatching { H3Soundtrack(source).use { it.requireCoverage(parts, frames, fps) } }
        if (direct.isSuccess) return Prepared(source, false)
        return prepareDecoded(cacheDir, targetFrames, fps, cancelled) { it.setDataSource(source.absolutePath) }
    }

    /** A document-picker URI is opened through its persisted read grant, not converted to a filesystem path. */
    fun prepare(context: Context, source: String, cacheDir: File, parts: Int, frames: Int, fps: Int,
                cancelled: () -> Boolean = { false }): Prepared {
        val uri = Uri.parse(source)
        if (uri.scheme != "content") {
            require(uri.scheme == null || uri.scheme == "file") { "Unsupported soundtrack URI" }
            return prepare(File(if (uri.scheme == "file") requireNotNull(uri.path) else source), cacheDir, parts, frames, fps, cancelled)
        }
        require(parts in 1..120 && frames > 0 && fps in 1..120)
        val targetFrames = (parts - 1L) * (frames - 1L) + frames
        return prepareDecoded(cacheDir, targetFrames, fps, cancelled) {
            it.setDataSource(context, uri, null)
        }
    }

    private fun prepareDecoded(cacheDir: File, targetFrames: Long, fps: Int,
                                cancelled: () -> Boolean, open: (MediaExtractor) -> Unit): Prepared {
        check(!cancelled()) { "Soundtrack import cancelled" }
        require(cacheDir.isDirectory || cacheDir.mkdirs()) { "Cannot create soundtrack cache" }
        val temp = File.createTempFile("h3-source-", ".wav", cacheDir)
        try {
            decode(temp, targetFrames, fps, cancelled, open)
            return Prepared(temp, true)
        } catch (e: Throwable) {
            temp.delete()
            throw e
        }
    }

    private fun decode(dest: File, targetFrames: Long, fps: Int,
                       cancelled: () -> Boolean, open: (MediaExtractor) -> Unit) {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        try {
            open(extractor)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: error("No audio track found")
            val format = extractor.getTrackFormat(track)
            val mime = checkNotNull(format.getString(MediaFormat.KEY_MIME))
            extractor.selectTrack(track)
            format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            val codec = MediaCodec.createDecoderByType(mime)
            decoder = codec
            codec.configure(format, null, null, 0)
            codec.start()
            RandomAccessFile(dest, "rw").use { out ->
                out.setLength(0)
                out.write(ByteArray(44))
                val scratch = ByteArray(65536)
                val info = MediaCodec.BufferInfo()
                var rate = 0
                var channels = 0
                var targetSamples = 0L
                var written = 0L
                var inputDone = false
                var lastProgress = SystemClock.elapsedRealtime()
                fun configurePcm(decoded: MediaFormat) {
                    val r = decoded.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    val c = decoded.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    val encoding = if (decoded.containsKey(MediaFormat.KEY_PCM_ENCODING))
                        decoded.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
                    require(r in 8000..96000 && c in 1..2 && encoding == AudioFormat.ENCODING_PCM_16BIT) {
                        "Decoder must provide mono or stereo PCM16 at 8-96 kHz"
                    }
                    if (rate != 0) {
                        require(rate == r && channels == c) { "Soundtrack format changed during decoding" }
                        return
                    }
                    rate = r
                    channels = c
                    targetSamples = H3Soundtrack.sampleAt(targetFrames, fps, rate)
                    val bytes = Math.multiplyExact(targetSamples, channels * 2L)
                    require(bytes in 1..MAX_PCM_BYTES) { "Soundtrack span exceeds the temporary PCM storage limit" }
                    require(dest.parentFile!!.usableSpace >= bytes + (16L shl 20)) {
                        "Not enough storage for temporary soundtrack samples"
                    }
                }
                while (rate == 0 || written < targetSamples) {
                    check(!cancelled()) { "Soundtrack import cancelled" }
                    check(SystemClock.elapsedRealtime() - lastProgress < 30000) { "Audio decoder stopped responding" }
                    if (!inputDone) {
                        val index = codec.dequeueInputBuffer(10000)
                        if (index >= 0) {
                            val buffer = checkNotNull(codec.getInputBuffer(index))
                            buffer.clear()
                            val size = extractor.readSampleData(buffer, 0)
                            if (size < 0) {
                                codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(index, 0, size, extractor.sampleTime.coerceAtLeast(0L), 0)
                                extractor.advance()
                            }
                            lastProgress = SystemClock.elapsedRealtime()
                        }
                    }
                    val index = codec.dequeueOutputBuffer(info, 10000)
                    if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        configurePcm(codec.outputFormat)
                        lastProgress = SystemClock.elapsedRealtime()
                        continue
                    }
                    if (index < 0) continue
                    val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    try {
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            if (rate == 0) configurePcm(codec.outputFormat)
                            val stride = channels * 2
                            require(info.size % stride == 0) { "Incomplete PCM sample frame" }
                            val count = minOf((info.size / stride).toLong(), targetSamples - written)
                            val buffer = checkNotNull(codec.getOutputBuffer(index))
                            buffer.position(info.offset)
                            buffer.limit(info.offset + (count * stride).toInt())
                            while (buffer.hasRemaining()) {
                                val n = minOf(scratch.size, buffer.remaining())
                                buffer.get(scratch, 0, n)
                                out.write(scratch, 0, n)
                            }
                            written += count
                        }
                    } finally {
                        codec.releaseOutputBuffer(index, false)
                    }
                    lastProgress = SystemClock.elapsedRealtime()
                    if (eos) break
                }
                require(rate > 0 && written == targetSamples && written > 0) {
                    "Soundtrack is shorter than the planned video"
                }
                out.seek(0)
                out.write(wavHeader(rate, channels, written))
                out.fd.sync()
            }
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            extractor.release()
        }
    }

    internal fun wavHeader(rate: Int, channels: Int, frames: Long): ByteArray {
        require(rate in 8000..96000 && channels in 1..2 && frames > 0)
        val bytes = Math.multiplyExact(frames, channels * 2L)
        require(bytes <= MAX_PCM_BYTES)
        return ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray(Charsets.US_ASCII)).putInt((36 + bytes).toInt())
            .put("WAVEfmt ".toByteArray(Charsets.US_ASCII)).putInt(16)
            .putShort(1).putShort(channels.toShort()).putInt(rate).putInt(rate * channels * 2)
            .putShort((channels * 2).toShort()).putShort(16)
            .put("data".toByteArray(Charsets.US_ASCII)).putInt(bytes.toInt()).array()
    }

    private const val MAX_PCM_BYTES = 512L * 1024 * 1024
}
