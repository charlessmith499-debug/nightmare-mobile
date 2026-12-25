package com.abrah.nightmare.canvas

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import java.util.Base64
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// The Android SDK's plain JVM org.json classes throw “Method ... not mocked”.
// Use the project's existing Robolectric runtime for the actual wire JSON test.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, application = android.app.Application::class)
class DirectorShotArchiveTest {
    @Test fun mapsDirectorGuidesToSelectedH3Duration() {
        val dir = createTempDir(prefix = "director-h3-mapped-")
        try {
            fun image(name: String) = File(dir, name).apply { writeBytes(byteArrayOf(1)) }
            val start = image("start.png")
            val middle = image("middle.png")
            val boundary = image("boundary.png")
            val end = image("end.png")
            val shots = listOf(
                DirectorShotArchive.MaterializedShot(1, "Out", start, boundary,
                    listOf(27 to middle), "cut", "", "", ""),
                DirectorShotArchive.MaterializedShot(2, "Back", boundary, end,
                    emptyList(), "continuous", "", "", "")
            )
            val plan = DirectorShotArchive.renderPlanForH3(shots, 124)
            assertEquals(listOf(0, 60, 123), plan[0].guides.map { it.frame })
            assertEquals(listOf(0, 123), plan[1].guides.map { it.frame })
            assertEquals(123, plan[1].firstGlobalFrame)
            assertEquals(246, plan[1].lastGlobalFrame)
            try {
                DirectorShotArchive.renderPlanForH3(shots, 57)
                fail("Unsupported H3 duration must fail")
            } catch (expected: IllegalArgumentException) {
                assertTrue(expected.message!!.contains("Unsupported selected H3"))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun rejectsCollapsedTimedGuidesAtShortH3Duration() {
        val dir = createTempDir(prefix = "director-h3-collision-")
        try {
            fun image(name: String) = File(dir, name).apply { writeBytes(byteArrayOf(1)) }
            val shot = DirectorShotArchive.MaterializedShot(
                1, "Precise movement", image("start.png"), image("end.png"),
                listOf(26 to image("a.png"), 27 to image("b.png")),
                "cut", "", "", ""
            )
            try {
                DirectorShotArchive.renderPlanForH3(listOf(shot), 22)
                fail("Colliding guide frames must be rejected")
            } catch (expected: IllegalArgumentException) {
                assertTrue(expected.message!!.contains("collide"))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun timedGuideWireSettingsRequireActualH3Selection() {
        val valid = DirectorH3WireRequest.Settings(832, 480, 56, 24)
        assertEquals(56, valid.frames)
        try {
            DirectorH3WireRequest.Settings(832, 480, 57, 24)
            fail("Unsupported H3 frame count must fail")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("unsupported"))
        }
        try {
            DirectorH3WireRequest.Settings(832, 480, 56, 30)
            fail("Untrained FPS must fail")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("24 FPS"))
        }
    }

    @Test fun nativeHandoffPreservesEveryTimedGuide() {
        val dir = createTempDir(prefix = "director-native-handoff-")
        try {
            fun image(name: String) = File(dir, name).apply { writeBytes(byteArrayOf(1)) }
            val start = image("start.png")
            val mid = image("mid.png")
            val end = image("end.png")
            val shot = DirectorShotArchive.MaterializedShot(
                1, "Spin", start, end, listOf(27 to mid), "cut", "", "", ""
            )
            val plan = DirectorShotArchive.renderPlanForH3(listOf(shot), 124)
            val requests = DirectorShotArchive.nativeGuideRequests(plan)
            assertEquals(1, requests.size)
            assertEquals(124, requests[0].frames)
            assertEquals(start, requests[0].startImage)
            assertEquals(listOf(mid), requests[0].interiorImages)
            assertEquals(listOf(60), requests[0].interiorFrames)
            assertEquals(end, requests[0].endImage)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun orderedTimedGuidesAndContinuity() {
        val dir = createTempDir(prefix = "director-plan-")
        try {
            fun image(name: String) = File(dir, name).apply { writeBytes(byteArrayOf(1)) }
            val start = image("start.png")
            val middle = image("middle.png")
            val boundary = image("boundary.png")
            val end = image("end.png")
            val shots = listOf(
                DirectorShotArchive.MaterializedShot(
                    1, "Spin out", start, boundary, listOf(27 to middle),
                    "cut", "Follow both dancers", "", "Footsteps"
                ),
                DirectorShotArchive.MaterializedShot(
                    2, "Spin back", boundary, end, emptyList(),
                    "continuous", "Hold distance", "", ""
                )
            )
            val plan = DirectorShotArchive.renderPlan(shots)
            assertEquals(listOf(0, 27, 55), plan[0].guides.map { it.frame })
            assertEquals(listOf(0, 55), plan[1].guides.map { it.frame })
            assertEquals(0, plan[0].firstGlobalFrame)
            assertEquals(55, plan[0].lastGlobalFrame)
            assertEquals(55, plan[1].firstGlobalFrame)
            assertEquals(110, plan[1].lastGlobalFrame)
            assertTrue(plan[0].prompt.contains("\nCamera: Follow both dancers"))
            assertTrue(plan[0].prompt.contains("\nSound: Footsteps"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun selectedH3FrameCountControlsGuidesAndBoundaries() {
        val dir = createTempDir(prefix = "director-h3-duration-")
        try {
            fun image(name: String) = File(dir, name).apply { writeBytes(byteArrayOf(1)) }
            val start = image("start.png")
            val middle = image("middle.png")
            val boundary = image("boundary.png")
            val end = image("end.png")
            val shots = listOf(
                DirectorShotArchive.MaterializedShot(1, "Spin out", start, boundary,
                    listOf(72 to middle), "cut", "", "", ""),
                DirectorShotArchive.MaterializedShot(2, "Spin back", boundary, end,
                    emptyList(), "continuous", "", "", "")
            )
            val plan = DirectorShotArchive.renderPlan(shots, framesPerShot = 124)
            assertEquals(listOf(0, 72, 123), plan[0].guides.map { it.frame })
            assertEquals(listOf(0, 123), plan[1].guides.map { it.frame })
            assertEquals(123, plan[0].lastGlobalFrame)
            assertEquals(123, plan[1].firstGlobalFrame)
            assertEquals(246, plan[1].lastGlobalFrame)
            try {
                DirectorShotArchive.renderPlan(shots, framesPerShot = 56)
                fail("Guide beyond selected H3 duration must fail")
            } catch (expected: IllegalArgumentException) {
                assertTrue(expected.message!!.contains("selected shot duration"))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun rejectsInvalidH3FrameCounts() {
        for (frames in listOf(0, 1, 10001)) {
            try {
                DirectorShotArchive.renderPlan(emptyList(), framesPerShot = frames)
                fail("Invalid H3 frame count $frames must fail")
            } catch (expected: IllegalArgumentException) {
                assertTrue(expected.message!!.contains("frames per shot"))
            }
        }
    }

    @Test fun rejectsBrokenContinuousBoundary() {
        val dir = createTempDir(prefix = "director-boundary-")
        try {
            fun image(name: String) = File(dir, name).apply { writeBytes(byteArrayOf(1)) }
            val a = image("a.png")
            val b = image("b.png")
            val c = image("c.png")
            val shots = listOf(
                DirectorShotArchive.MaterializedShot(1, "One", a, b, emptyList(), "cut", "", "", ""),
                DirectorShotArchive.MaterializedShot(2, "Two", c, a, emptyList(), "continuous", "", "", "")
            )
            try {
                DirectorShotArchive.renderPlan(shots)
                fail("Mismatched continuous boundary must fail")
            } catch (expected: IllegalArgumentException) {
                assertTrue(expected.message!!.contains("boundary"))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun rejectsMoreThanFourConditionedGuides() {
        val dir = createTempDir(prefix = "director-budget-")
        try {
            fun image(name: String) = File(dir, name).apply { writeBytes(byteArrayOf(1)) }
            val start = image("start.png")
            val end = image("end.png")
            val mids = (1..3).map { it * 12 to image("key$it.png") }
            val shot = DirectorShotArchive.MaterializedShot(
                1, "Motion", start, end, mids, "cut", "", "", ""
            )
            try {
                DirectorShotArchive.renderPlan(listOf(shot))
                fail("Five conditioned guides must fail")
            } catch (expected: IllegalArgumentException) {
                assertTrue(expected.message!!.contains("four-guide"))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun rejectsGuideOutsideShotFrameRange() {
        val dir = createTempDir(prefix = "director-frame-")
        try {
            val start = File(dir, "start.png").apply { writeBytes(byteArrayOf(1)) }
            val end = File(dir, "end.png").apply { writeBytes(byteArrayOf(2)) }
            for (invalidFrame in listOf(-1, 56)) {
                val shot = DirectorShotArchive.MaterializedShot(
                    1, "Motion", start, end, listOf(invalidFrame to start),
                    "cut", "", "", ""
                )
                try {
                    DirectorShotArchive.renderPlan(listOf(shot))
                    fail("Out-of-range guide frame $invalidFrame must fail")
                } catch (expected: IllegalArgumentException) {
                    assertTrue(expected.message!!.contains("selected shot duration"))
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }
    // This fixture uses Android-compatible Java core APIs, not java.desktop.
    // Each RGB scanline has filter type 0; the zlib stream and every chunk CRC
    // are real, so a native PNG decoder can also read the generated image.
    private fun completePng(width: Int, height: Int): ByteArray {
        val output = ByteArrayOutputStream()
        DataOutputStream(output).use { png ->
            png.write(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 13, 10, 26, 10))
            fun chunk(type: String, data: ByteArray) {
                val name = type.toByteArray(Charsets.US_ASCII)
                val crc = CRC32().apply {
                    update(name)
                    update(data)
                }
                png.writeInt(data.size)
                png.write(name)
                png.write(data)
                png.writeInt(crc.value.toInt())
            }
            val header = ByteArrayOutputStream()
            DataOutputStream(header).use { ihdr ->
                ihdr.writeInt(width)
                ihdr.writeInt(height)
                ihdr.write(byteArrayOf(8, 2, 0, 0, 0)) // 8-bit RGB, no interlace
            }
            chunk("IHDR", header.toByteArray())
            val compressed = ByteArrayOutputStream()
            DeflaterOutputStream(compressed).use { zlib ->
                val scanline = ByteArray(1 + width * 3)
                repeat(height) { zlib.write(scanline) }
            }
            chunk("IDAT", compressed.toByteArray())
            chunk("IEND", byteArrayOf())
        }
        return output.toByteArray()
    }

    @Test fun rejectsMalformedNativeGuidePngHeadersBeforeWireEncoding() {
        val dir = kotlin.io.path.createTempDirectory("director-h3-png-").toFile()
        try {
            val settings = DirectorH3WireRequest.Settings(832, 480, 56, 24)
            // Generate a complete PNG, not a 33-byte IHDR pretending to be an image.
            val valid = completePng(settings.width, settings.height)
            val start = File(dir, "start.png").apply { writeBytes(valid) }
            val end = File(dir, "end.png").apply { writeBytes(valid) }
            val middle = File(dir, "middle.png").apply { writeBytes(valid) }
            val request = DirectorShotArchive.NativeTimedGuideRequest(
                1, 56, start, listOf(middle), listOf(27), end, "cut", "Pose"
            )
            val encoded = DirectorH3WireRequest.encode(request, settings, "/tmp/h3.nmv1")
            assertEquals(56, encoded.getInt("frames"))
            assertEquals(1, encoded.getJSONArray("timed_guides").length())
            assertEquals(27, encoded.getJSONArray("timed_guides").getJSONObject(0).getInt("frame"))
            assertArrayEquals(valid, Base64.getDecoder().decode(encoded.getString("image")))
            assertArrayEquals(valid, Base64.getDecoder().decode(encoded.getString("end_image")))
            assertArrayEquals(valid, Base64.getDecoder().decode(
                encoded.getJSONArray("timed_guides").getJSONObject(0).getString("image")))
            val malformed = listOf(
                valid.copyOf(24),                       // truncated IHDR
                valid.copyOf(33),                       // IHDR without IDAT/IEND
                valid.copyOf().apply { this[11] = 12 }, // invalid IHDR length
                valid.copyOf().apply { this[12] = 'X'.code.toByte() },
                valid.copyOf().apply { this[18] = 2 },  // wrong width
                valid.copyOf().apply { this[23] = 0 },  // wrong height
                valid.copyOf().apply { this[24] = 0 },  // invalid bit depth
                valid.copyOf().apply { this[32] = (this[32].toInt() xor 1).toByte() }, // bad CRC
                valid.copyOf(valid.size - 1),           // truncated IEND
                valid + byteArrayOf(0)                  // bytes after IEND
            )
            // Identical admission rules apply to start, interior, and end guides.
            for (file in listOf(start, middle, end)) {
                for ((index, bytes) in malformed.withIndex()) {
                    file.writeBytes(bytes)
                    try {
                        DirectorH3WireRequest.encode(request, settings, "/tmp/h3.nmv1")
                        fail("Malformed PNG variant $index in " + file.name + " must be rejected")
                    } catch (expected: IllegalArgumentException) {
                        assertTrue(expected.message!!.contains("PNG") ||
                            expected.message!!.contains("dimensions"))
                    } finally {
                        file.writeBytes(valid)
                    }
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
