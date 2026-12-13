package com.abrah.nightmare.npu

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.SystemClock
import java.io.File
import java.nio.ByteBuffer

/**
 * Export the selected source WAV instead of the model's generated soundtrack.
 * Stream PCM and AAC packets, never hold a whole song or encoded packet list.
 * The video track is copied without another video encode.
 */
object H3SoundtrackMux {
    fun replace(clip: File, soundtrack: H3Soundtrack, frames: Int, fps: Int,
                cancelled: () -> Boolean = { false }) {
        require(frames > 0 && fps > 0)
        val samples = H3Soundtrack.sampleAt(frames.toLong(), fps, soundtrack.rate)
        require(samples in 1..soundtrack.sampleFrames)
        val durationUs = samples * 1_000_000L / soundtrack.rate
        val temp = File(clip.parentFile, clip.name + ".original-audio.tmp")
        val video = MediaExtractor()
        var encoder: MediaCodec? = null
        var mux: MediaMuxer? = null
        var started = false
        var success = false
        try {
            video.setDataSource(clip.absolutePath)
            val track = (0 until video.trackCount).first {
                video.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            }
            video.selectTrack(track)
            val videoFormat = video.getTrackFormat(track)
            val audioFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC,
                soundtrack.rate, soundtrack.channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 65536)
            }
            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            encoder = codec
            codec.configure(audioFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val pcm = ByteArray(65536)
            val stride = soundtrack.channels * 2
            val info = MediaCodec.BufferInfo()
            var fed = 0L
            var inputDone = false
            var audioTrack = -1
            var packets = 0
            var lastProgress = SystemClock.elapsedRealtime()
            while (true) {
                check(!cancelled()) { "Soundtrack export cancelled" }
                check(SystemClock.elapsedRealtime() - lastProgress < 30000) { "AAC encoder stopped responding" }
                if (!inputDone) {
                    val index = codec.dequeueInputBuffer(10000)
                    if (index >= 0) {
                        val buffer = checkNotNull(codec.getInputBuffer(index))
                        buffer.clear()
                        val count = minOf((minOf(buffer.remaining(), pcm.size) / stride).toLong(), samples - fed).toInt()
                        val pts = fed * 1_000_000L / soundtrack.rate
                        if (fed == samples) {
                            codec.queueInputBuffer(index, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            check(count > 0) { "AAC input buffer cannot fit a PCM frame" }
                            val bytes = soundtrack.readFrames(fed, count, pcm)
                            buffer.put(pcm, 0, bytes)
                            codec.queueInputBuffer(index, 0, bytes, pts, 0)
                            fed += count
                        }
                        lastProgress = SystemClock.elapsedRealtime()
                    }
                }
                var done = false
                while (true) {
                    val index = codec.dequeueOutputBuffer(info, if (inputDone) 10000 else 0)
                    if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        check(!started)
                        val writer = MediaMuxer(temp.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                        mux = writer
                        val videoTrack = writer.addTrack(videoFormat)
                        audioTrack = writer.addTrack(codec.outputFormat)
                        writer.start()
                        started = true
                        val data = ByteBuffer.allocate(4 shl 20)
                        val vi = MediaCodec.BufferInfo()
                        while (true) {
                            check(!cancelled()) { "Soundtrack export cancelled" }
                            data.clear()
                            val size = video.readSampleData(data, 0)
                            if (size < 0) break
                            val flags = if (video.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0)
                                MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                            vi.set(0, size, video.sampleTime, flags)
                            writer.writeSampleData(videoTrack, data, vi)
                            video.advance()
                        }
                        lastProgress = SystemClock.elapsedRealtime()
                        continue
                    }
                    if (index < 0) break
                    try {
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 &&
                            info.presentationTimeUs < durationUs) {
                            check(started && audioTrack >= 0)
                            val data = checkNotNull(codec.getOutputBuffer(index))
                            data.position(info.offset)
                            data.limit(info.offset + info.size)
                            checkNotNull(mux).writeSampleData(audioTrack, data, info)
                            packets++
                        }
                        done = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    } finally { codec.releaseOutputBuffer(index, false) }
                    lastProgress = SystemClock.elapsedRealtime()
                    if (done) break
                }
                if (done) break
            }
            check(started && packets > 0 && fed == samples)
            checkNotNull(mux).stop()
            started = false
            checkNotNull(mux).release()
            mux = null
            check(temp.renameTo(clip)) { "Could not replace the video with original soundtrack" }
            success = true
        } finally {
            if (started) runCatching { mux?.stop() }
            runCatching { mux?.release() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            video.release()
            if (!success) temp.delete()
        }
    }
}
