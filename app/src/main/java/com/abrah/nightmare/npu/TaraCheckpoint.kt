package com.abrah.nightmare.npu

import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest

internal class TaraCheckpoint(private val marker: File, private val frameBytes: Int) {
    data class Boundary(
        val frames: Int, val videoHash: String, val audioBytes: Long, val audioHash: String, val audioFormat: String,
    )

    fun read(raw: File, audio: File, sections: List<TaraParts.Section>): List<Boundary> {
        if (!marker.isFile || marker.length() > (sections.size + 1L) * 192L || !raw.isFile) return emptyList()
        val valid = mutableListOf<Boundary>()
        runCatching {
            RandomAccessFile(raw, "r").use { data ->
                var first = 0
                var audioAt = 0L
                for ((i, row) in marker.readLines().withIndex()) {
                    val tokens = row.split(' ', limit = 5)
                    val frames = tokens[0].toInt()
                    val audioBytes = tokens[2].toLong()
                    if (i >= sections.size || frames != sections[i].let { it.first + it.visible } ||
                        audioBytes < audioAt || audio.length() < audioBytes) break
                    val start = 20L + first.toLong() * frameBytes
                    val count = (frames - first).toLong() * frameBytes
                    if (data.length() < start + count || digest(data, start, count) != tokens[1]) break
                    val audioHash = if (audioBytes == audioAt) "-" else
                        RandomAccessFile(audio, "r").use { digest(it, audioAt, audioBytes - audioAt) }
                    if (audioHash != tokens[3]) break
                    val format = tokens[4]
                    if (audioBytes > 0 && !validAudio(format, audioBytes)) break
                    valid += Boundary(frames, tokens[1], audioBytes, audioHash, format)
                    first = frames
                    audioAt = audioBytes
                }
            }
        }
        return valid
    }

    fun commit(boundaries: List<Boundary>) = writeAtomically(marker, boundaries.joinToString("\n") {
        "${it.frames} ${it.videoHash} ${it.audioBytes} ${it.audioHash} ${it.audioFormat}"
    })

    fun clear() { marker.delete() }

    companion object {
        private fun validAudio(format: String, bytes: Long): Boolean {
            val (rate, channels, samples) = format.split(' ').mapNotNull { it.toLongOrNull() }
                .takeIf { it.size == 3 } ?: return false
            return rate in 1..384000 && channels in 1..8 && samples == bytes / (channels * 4) &&
                bytes % (channels * 4) == 0L
        }

        fun writeAtomically(file: File, text: String) {
            val temp = File.createTempFile(file.name, ".new", file.parentFile)
            try {
                FileOutputStream(temp).use {
                    it.write(text.toByteArray(Charsets.UTF_8))
                    it.fd.sync()
                }
                check(temp.renameTo(file)) { "Could not save the TARA checkpoint." }
            } finally {
                temp.delete()
            }
        }

        fun digest(file: File): String = RandomAccessFile(file, "r").use { digest(it, 0, it.length()) }

        fun digest(file: RandomAccessFile, start: Long, length: Long): String {
            val sha = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 shl 10)
            file.seek(start)
            var remaining = length
            while (remaining > 0) {
                val size = minOf(remaining, buffer.size.toLong()).toInt()
                file.readFully(buffer, 0, size)
                sha.update(buffer, 0, size)
                remaining -= size
            }
            return sha.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        }
    }
}
