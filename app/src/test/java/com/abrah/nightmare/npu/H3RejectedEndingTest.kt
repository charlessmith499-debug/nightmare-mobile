package com.abrah.nightmare.npu

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import java.util.zip.ZipFile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class H3RejectedEndingTest {
    @get:Rule val folder = TemporaryFolder()
    private val home get() = folder.root
    private fun pixels(i: Int) = ByteArray(8 * 6 * 3) { (i * 7 + it).toByte() }
    private fun source(count: Int = 56): File = folder.newFile().apply {
        outputStream().use { out ->
            out.write(ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
                .put("NMV1".toByteArray()).putInt(8).putInt(6).putInt(count).putInt(24).array())
            repeat(count) { out.write(pixels(it)) }
        }
    }
    private fun save(raw: File, attempt: Int = 1, count: Int = 56, space: Long = Long.MAX_VALUE,
                     cancelled: () -> Boolean = { false }) =
        H3RejectedEnding.capture(home, raw, 8, 6, count, 3, attempt,
            mapOf(42 to H3FramingCheck.Evidence.VERIFIED, 55 to H3FramingCheck.Evidence.UNCERTAIN),
            cancelled) { space }

    @Test fun exactEndingAndSampleLabels() {
        val raw = source()
        val before = raw.readBytes()
        ZipFile(save(raw)).use { zip ->
            assertEquals(15, zip.size())
            val manifest = zip.getInputStream(zip.getEntry("manifest.txt")).reader().readText()
            assertTrue(manifest.contains("shot=3 attempt=1"))
            assertTrue(manifest.contains("fps=24"))
            assertTrue(manifest.contains("source_frames=56 first=42 endpoint=55"))
            assertTrue(manifest.contains("frame-42.ppm VERIFIED"))
            assertTrue(manifest.contains("frame-54.ppm unsampled"))
            assertTrue(manifest.contains("frame-55.ppm UNCERTAIN"))
            for (i in 42..55) {
                val actual = zip.getInputStream(zip.getEntry("frame-$i.ppm")).readBytes()
                assertArrayEquals("P6\n8 6\n255\n".toByteArray() + pixels(i), actual)
            }
        }
        assertArrayEquals(before, raw.readBytes())
    }

    @Test fun oneFrameRetainsOnlyActualEndpoint() {
        ZipFile(save(source(1), count = 1)).use { zip ->
            assertEquals(2, zip.size())
            assertNotNull(zip.getEntry("frame-0.ppm"))
        }
    }

    @Test fun cancellationAndLowSpacePreservePreviousAndHidePartials() {
        val raw = source()
        val first = save(raw)
        val before = first.readBytes()
        var checks = 0
        assertThrows(CancellationException::class.java) { save(raw, 2) { ++checks == 5 } }
        assertThrows(IllegalStateException::class.java) { save(raw, 2, space = 256L * 1024 * 1024) }
        assertArrayEquals(before, first.readBytes())
        assertEquals(listOf(first), first.parentFile!!.listFiles()!!.toList())
    }

    @Test fun malformedOrTruncatedSourceCannotSubstituteAnEarlierFrame() {
        val raw = source()
        assertThrows(IllegalStateException::class.java) { save(raw, count = 55) }
        RandomAccessFile(raw, "rw").use { it.setLength(raw.length() - 1) }
        assertThrows(IllegalStateException::class.java) { save(raw) }
        RandomAccessFile(raw, "rw").use { it.writeInt(0) }
        assertThrows(IllegalStateException::class.java) { save(raw) }
        assertTrue(H3RejectedEnding.available(home).isEmpty())
    }

    @Test fun rotationIsRestrictedToCompletedEndingArchives() {
        val raw = source()
        val checkpoint = folder.newFile("accepted.nmv").apply { writeText("keep") }
        val first = save(raw)
        assertTrue(first.setLastModified(1000))
        val dir = first.parentFile!!
        val stray = File(dir, "other.zip").apply { writeText("keep") }
        File(dir, "writing.tmp").writeText("interrupted")
        assertEquals(listOf(first), H3RejectedEnding.available(home))
        val retry = save(raw, 2)
        assertEquals(setOf(first, retry), H3RejectedEnding.available(home).toSet())
        val next = save(source(1), count = 1)
        assertEquals(setOf(retry, next), H3RejectedEnding.available(home).toSet())
        assertFalse(first.exists())
        assertEquals("keep", checkpoint.readText())
        assertEquals("keep", stray.readText())
    }

    @Test fun largeFramesShortenTheWindowAndRetainTheLastFrame() {
        val raw = folder.newFile()
        RandomAccessFile(raw, "rw").use { file ->
            file.write(ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
                .put("NMV1".toByteArray()).putInt(1920).putInt(1080).putInt(56).putInt(24).array())
            file.setLength(20L + 1920L * 1080 * 3 * 56)
            file.seek(file.length() - 1)
            file.write(123)
        }
        val saved = H3RejectedEnding.capture(home, raw, 1920, 1080, 56, 1, 1, emptyMap(), { false }) { Long.MAX_VALUE }
        assertTrue(saved.length() <= 16L * 1024 * 1024)
        ZipFile(saved).use { zip ->
            assertEquals(3, zip.size())
            assertNotNull(zip.getEntry("frame-54.ppm"))
            assertEquals(123, zip.getInputStream(zip.getEntry("frame-55.ppm")).readBytes().last().toInt())
        }
    }
}
