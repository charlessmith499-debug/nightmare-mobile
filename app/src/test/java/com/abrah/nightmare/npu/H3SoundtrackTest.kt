package com.abrah.nightmare.npu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class H3SoundtrackTest {
    private fun wav(frames: Int, change: Boolean = false): File {
        val b = ByteBuffer.allocate(44 + frames * 2).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + frames * 2).put("WAVEfmt ".toByteArray())
        b.putInt(16).putShort(1).putShort(1).putInt(8000).putInt(16000).putShort(2).putShort(16)
        b.put("data".toByteArray()).putInt(frames * 2)
        repeat(frames) { b.putShort((it + if (change) 1 else 0).toShort()) }
        return File.createTempFile("h3-audio", ".wav").apply { writeBytes(b.array()) }
    }

    @Test fun overlappingShotsUseAbsoluteSampleBoundaries() {
        val file = wav(20000)
        try {
            H3Soundtrack(file).use { s ->
                val fps = 24
                val frames = 22
                s.requireCoverage(2, frames, fps)
                val a = s.window(0, frames, fps).pcmS16le
                val b = s.window(1, frames, fps).pcmS16le
                val boundary = H3Soundtrack.sampleAt(21, fps, 8000).toInt() * 2
                assertEquals(8000, s.rate)
                assertEquals(1, s.channels)
                assertArrayEquals(a.copyOfRange(boundary, a.size), b.copyOfRange(0, a.size - boundary))
                assertEquals((H3Soundtrack.sampleAt(43, fps, 8000) - H3Soundtrack.sampleAt(21, fps, 8000)).toInt() * 2, b.size)
            }
        } finally { file.delete() }
    }

    @Test(expected = IllegalArgumentException::class)
    fun shortSoundtrackFailsBeforeRendering() {
        val file = wav(1000)
        try { H3Soundtrack(file).use { it.requireCoverage(2, 22, 24) } }
        finally { file.delete() }
    }

    @Test fun decodedWavHeaderIsReadableBySoundtrackReader() {
        val file = File.createTempFile("h3-decoded", ".wav")
        try {
            val samples = ByteArray(8000 * 2 * 2)
            file.writeBytes(H3SoundtrackInput.wavHeader(8000, 2, 8000) + samples)
            H3Soundtrack(file).use { sound ->
                assertEquals(8000, sound.rate)
                assertEquals(2, sound.channels)
                assertEquals(8000L, sound.sampleFrames)
                assertEquals(8000, sound.window(0, 6, 24).pcmS16le.size)
            }
        } finally { file.delete() }
    }

    @Test fun validPcmWavDoesNotNeedTemporaryConversion() {
        val source = wav(16000)
        val cache = java.nio.file.Files.createTempDirectory("h3-audio-cache").toFile()
        try {
            H3SoundtrackInput.prepare(source, cache, 1, 22, 24).use { prepared ->
                assertEquals(source, prepared.file)
                assertEquals(0, cache.listFiles()!!.size)
            }
            assertEquals(true, source.exists())
        } finally { source.delete(); cache.deleteRecursively() }
    }

    @Test fun differentPcmChangesFingerprint() {
        val a = wav(1000)
        val b = wav(1000, true)
        try {
            H3Soundtrack(a).use { x -> H3Soundtrack(b).use { y -> assertNotEquals(x.fingerprint, y.fingerprint) } }
        } finally { a.delete(); b.delete() }
    }

    @Test fun thirteenStereoShotsKeepExactContinuousSampleTimeline() {
        val parts = 13
        val frames = 56
        val fps = 24
        val rate = 44100
        val totalFrames = (parts - 1) * (frames - 1) + frames
        val samples = (totalFrames.toLong() * rate / fps).toInt()
        val pcm = ByteArray(samples * 4) { i -> ((i * 31L + i / 257) % 251).toByte() }
        fun fixture(count: Int): File {
            val bytes = count * 4
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            header.put("RIFF".toByteArray()).putInt(36 + bytes).put("WAVEfmt ".toByteArray())
            header.putInt(16).putShort(1).putShort(2).putInt(rate).putInt(rate * 4).putShort(4).putShort(16)
            header.put("data".toByteArray()).putInt(bytes)
            return File.createTempFile("h3-timeline", ".wav").apply {
                outputStream().use { it.write(header.array()); it.write(pcm, 0, bytes) }
            }
        }
        val exact = fixture(samples)
        val short = fixture(samples - 1)
        try {
            H3Soundtrack(exact).use { audio ->
                audio.requireCoverage(parts, frames, fps)
                var previous = ByteArray(0)
                var previousEnd = 0
                var assembledBytes = 0
                for (part in 0 until parts) {
                    val start = (part.toLong() * (frames - 1) * rate / fps).toInt() * 4
                    val end = ((part.toLong() * (frames - 1) + frames) * rate / fps).toInt() * 4
                    val window = audio.window(part, frames, fps)
                    assertEquals(rate, window.rate)
                    assertEquals(2, window.channels)
                    assertArrayEquals(pcm.copyOfRange(start, end), window.pcmS16le)
                    val overlap = if (part == 0) 0 else previousEnd - start
                    if (part > 0) {
                        check(overlap > 0)
                        assertArrayEquals(previous.copyOfRange(previous.size - overlap, previous.size),
                            window.pcmS16le.copyOfRange(0, overlap))
                    }
                    assembledBytes += window.pcmS16le.size - overlap
                    previous = window.pcmS16le
                    previousEnd = end
                }
                assertEquals(pcm.size, assembledBytes)
                assertEquals(pcm.size, previousEnd)
            }
            H3Soundtrack(short).use { audio ->
                check(runCatching { audio.requireCoverage(parts, frames, fps) }.exceptionOrNull() is IllegalArgumentException)
            }
        } finally { exact.delete(); short.delete() }
    }
}
