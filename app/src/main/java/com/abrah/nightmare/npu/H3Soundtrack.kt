package com.abrah.nightmare.npu

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/**
 * Bounded, seekable PCM WAV soundtrack for H3 AV development.
 * Keep only the requested shot's samples in RAM. No resampling or looping:
 * an undersized soundtrack fails before rendering. Adjacent parts share the
 * same one-frame overlap as the video assembler.
 */
class H3Soundtrack(file: File) : Closeable {
    private val input = RandomAccessFile(file, "r")
    data class Window(val rate: Int, val channels: Int, val pcmS16le: ByteArray)
    val rate: Int
    val channels: Int
    private val dataOffset: Long
    val sampleFrames: Long
    val fingerprint: String

    init {
        try {
            val header = ByteArray(12)
            input.readFully(header)
            require(String(header, 0, 4, Charsets.US_ASCII) == "RIFF" &&
                String(header, 8, 4, Charsets.US_ASCII) == "WAVE") { "Use a PCM16 WAV soundtrack" }
            val end = u32(header, 4) + 8
            require(end in 12..input.length()) { "Truncated WAV container" }
            var foundRate = 0
            var foundChannels = 0
            var offset = -1L
            var size = 0L
            val chunk = ByteArray(8)
            while (input.filePointer + 8 <= end) {
                input.readFully(chunk)
                val id = String(chunk, 0, 4, Charsets.US_ASCII)
                val bytes = u32(chunk, 4)
                val start = input.filePointer
                require(bytes <= end - start) { "Truncated WAV chunk" }
                when (id) {
                    "fmt " -> {
                        require(foundRate == 0 && bytes >= 16)
                        val fmt = ByteArray(16)
                        input.readFully(fmt)
                        require(u16(fmt, 0) == 1 && u16(fmt, 14) == 16) { "WAV must be signed PCM16" }
                        foundChannels = u16(fmt, 2)
                        val r = u32(fmt, 4)
                        require(foundChannels in 1..2 && r in 8000..96000)
                        foundRate = r.toInt()
                        require(u16(fmt, 12) == foundChannels * 2 && u32(fmt, 8) == r * foundChannels * 2)
                    }
                    "data" -> {
                        require(offset < 0) { "Multiple WAV data chunks are not supported" }
                        offset = start
                        size = bytes
                    }
                }
                val next = start + bytes + (bytes and 1L)
                require(next <= end) { "Invalid WAV padding" }
                input.seek(next)
            }
            require(foundRate > 0 && foundChannels > 0 && offset >= 0 && size > 0)
            require(size % (foundChannels * 2) == 0L) { "Incomplete PCM sample frame" }
            rate = foundRate
            channels = foundChannels
            dataOffset = offset
            sampleFrames = size / (channels * 2)
            // Hash sample content and format, rather than trusting a filename.
            val md = MessageDigest.getInstance("SHA-256")
            md.update("$rate/$channels/$sampleFrames:".toByteArray())
            input.seek(dataOffset)
            val buffer = ByteArray(65536)
            var remaining = size
            while (remaining > 0) {
                val n = minOf(remaining, buffer.size.toLong()).toInt()
                input.readFully(buffer, 0, n)
                md.update(buffer, 0, n)
                remaining -= n
            }
            fingerprint = md.digest().joinToString("") { "%02x".format(it) }
        } catch (e: Throwable) {
            input.close()
            throw e
        }
    }

    /** Integer timeline: calculate both boundaries independently, never accumulate rounded clip lengths. */
    fun requireCoverage(parts: Int, frames: Int, fps: Int) {
        require(parts in 1..120 && frames > 0 && fps in 1..120)
        val finalFrame = (parts - 1L) * (frames - 1L) + frames
        require(sampleAt(finalFrame, fps, rate) <= sampleFrames) { "Soundtrack is shorter than the planned video" }
    }

    fun window(part: Int, frames: Int, fps: Int): Window {
        require(part in 0..119 && frames > 0 && fps in 1..120)
        val firstFrame = part.toLong() * (frames - 1L)
        val start = sampleAt(firstFrame, fps, rate)
        val end = sampleAt(firstFrame + frames, fps, rate)
        val count = end - start
        require(count in 1..rate * 10L) { "Reference audio window exceeds 10 seconds" }
        require(end <= sampleFrames) { "Soundtrack is shorter than this shot" }
        val bytes = ByteArray((count * channels * 2).toInt())
        input.seek(dataOffset + start * channels * 2)
        input.readFully(bytes)
        return Window(rate, channels, bytes)
    }

    /** Read into a caller-owned, frame-aligned buffer for final AAC encoding. */
    fun readFrames(first: Long, count: Int, into: ByteArray): Int {
        require(first >= 0 && count >= 0 && first <= sampleFrames)
        require(count.toLong() <= sampleFrames - first)
        val bytes = Math.multiplyExact(count, channels * 2)
        require(bytes <= into.size)
        input.seek(dataOffset + first * channels * 2)
        input.readFully(into, 0, bytes)
        return bytes
    }

    override fun close() = input.close()

    companion object {
        fun sampleAt(frame: Long, fps: Int, rate: Int): Long {
            require(frame >= 0 && fps > 0 && rate > 0)
            return Math.multiplyExact(frame, rate.toLong()) / fps
        }

        private fun u16(b: ByteArray, i: Int): Int =
            (b[i].toInt() and 255) or ((b[i + 1].toInt() and 255) shl 8)
        private fun u32(b: ByteArray, i: Int): Long =
            u16(b, i).toLong() or (u16(b, i + 2).toLong() shl 16)
    }
}
