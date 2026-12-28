package com.abrah.nightmare.canvas

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject
import org.json.JSONArray
import java.io.File
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import java.util.Base64

// These archive/PNG/JSON tests use the real org.json test dependency and
// Java core APIs only; no Android runtime or dynamic SDK download is needed.
class DirectorShotArchiveTest {
    @Test fun runtimeProbeDoesNotAuthorizeUnverifiedEngines() {
        val report = JSONObject().put("version",1).put("engine_abi",111).put("h3",true).put("timed_guides",true)
        fun status(code: Int = 200) = DirectorH3WireRequest.runtimeStatus(code,report.toString())
        org.junit.Assert.assertTrue(status().contains("blocks Director guides"))
        report.put("engine_abi",112)
        org.junit.Assert.assertTrue(status().contains("does not provide the complete Director"))
        report.put("h3",false)
        org.junit.Assert.assertTrue(status().contains("not H3"))
        report.put("h3","true")
        org.junit.Assert.assertTrue(status().contains("No compatible"))
        org.junit.Assert.assertTrue(status(404).contains("No compatible"))
    }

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

    @Test fun onlyMatchingNativeAbi113AuthorizesDirectorRendering() {
        for (abi in listOf(111,112,114,999)) {
            val report = JSONObject().put("version",1).put("engine_abi",abi).put("h3",true)
                .put("timed_guides",true).put("director_identities",true)
            assertThrows(IllegalStateException::class.java) {
                DirectorH3WireRequest.requireExecution(200,report.toString())
            }
        }
        val ready = JSONObject().put("version",1).put("engine_abi",113).put("h3",true)
            .put("timed_guides",true).put("director_identities",true)
        DirectorH3WireRequest.requireExecution(200, ready.toString())
        ready.put("director_identities",false)
        assertThrows(IllegalStateException::class.java) {
            DirectorH3WireRequest.requireExecution(200,ready.toString())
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
            val first = shot.copy(keyframes=emptyList())
            val next = shot.copy(index=2, startGuide=end, transition="continuous")
            assertThrows(IllegalArgumentException::class.java) { DirectorShotArchive.renderPlan(listOf(first,next)) }
            val cut = first.copy(index=2, action="Director guide frame 27 of 55: grasp", keyframes=listOf(27 to end))
            val plan = DirectorShotArchive.renderPlanForH3(listOf(first,cut),73)
            assertEquals(73,plan[1].firstGlobalFrame)
            assertEquals(145,plan[1].lastGlobalFrame)
            assertTrue(plan[1].prompt.contains("Director guide frame 35 of 72: grasp"))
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
    private fun completePng(width: Int, height: Int, color: Int = 0, filter: Int = 0, rows: Int = height): ByteArray {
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
                val scanline = ByteArray(1 + width * 3) { if (it == 0) filter.toByte() else color.toByte() }
                repeat(rows) { zlib.write(scanline) }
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
                completePng(settings.width, settings.height, filter = 5),
                completePng(settings.width, settings.height, rows = settings.height - 1),
                completePng(settings.width, settings.height, rows = settings.height + 1),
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

    @Test fun directorAudioClockAndMixKeepVoiceAndMusic() {
        // Exactly 2,000 stereo samples per 24fps video frame: the global
        // clock does not drift at continuous cuts or short phone durations.
        assertEquals(112000L, DirectorAudioMix.sampleFrames(56,24))
        assertEquals(78000L, DirectorAudioMix.sampleFrames(39,24))
        assertEquals(190000L, DirectorAudioMix.sampleFrames(95,24))
        assertEquals(10500.toShort(), DirectorAudioMix.mixSample(10000,10000,true,true))
        assertEquals(2500.toShort(), DirectorAudioMix.mixSample(0,10000,true,true))
        assertEquals(10000.toShort(), DirectorAudioMix.mixSample(10000,0,true,false))
        assertEquals(10000.toShort(), DirectorAudioMix.mixSample(0,10000,false,true))
        assertEquals(Short.MAX_VALUE, DirectorAudioMix.mixSample(32767,32767,true,true))
        assertEquals(Short.MIN_VALUE, DirectorAudioMix.mixSample(-32768,-32768,true,true))
    }

    @Test fun directorPcmResamplingAndLoopPreserveSamplesAcrossBuffers() {
        val bytes = java.io.ByteArrayOutputStream()
        val out = java.io.BufferedOutputStream(bytes)
        val resample = DirectorAudioMix.Normalizer(out,24000,1,
            android.media.AudioFormat.ENCODING_PCM_16BIT,100L)
        // Two mono input samples supplied in different codec buffers.
        fun sample(n: Short) = java.nio.ByteBuffer.allocate(2)
            .order(java.nio.ByteOrder.nativeOrder()).putShort(n).apply { flip() }
        resample.append(sample(1000))
        resample.append(sample(3000))
        resample.finish()
        out.flush()
        assertEquals(4L, resample.written)
        val pcm = java.nio.ByteBuffer.wrap(bytes.toByteArray()).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        for (value in listOf(1000,2000,3000,3000)) {
            assertEquals(value.toShort(),pcm.short)
            assertEquals(value.toShort(),pcm.short)
        }
        val f = File.createTempFile("director-pcm-test-", ".pcm")
        try {
            f.writeBytes(bytes.toByteArray())
            DirectorAudioMix.StereoReader(f,true).use { reader ->
                assertEquals(listOf(1000,2000,3000,3000,1000,2000),
                    List(6) { reader.next().toShort().toInt() })
            }
            DirectorAudioMix.StereoReader(f,false).use { reader ->
                assertEquals(listOf(1000,2000,3000,3000,0,0),
                    List(6) { reader.next().toShort().toInt() })
            }
        } finally { f.delete() }
    }

    @Test fun preparesExactLiveRevisionWithVerifiedContinuationAndPhoneDuration() {
        val dir = kotlin.io.path.createTempDirectory("director-live-").toFile()
        try {
            val files = mutableMapOf<String, File>()
            val entries = JSONArray()
            fun asset(alias: String, color: Int): String {
                val bytes = completePng(384, 384, color)
                val digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
                files[alias] = File(dir, "$digest.png").apply { writeBytes(bytes) }
                entries.put(JSONObject().put("sha256",digest).put("bytes",bytes.size)
                    .put("extension","png").put("sources",JSONArray().put(alias)))
                return alias
            }
            val start = asset("user://director_assets_v3/start.png", 1)
            val middle = asset("user://director_assets_v3/turn.png", 2)
            val end = asset("user://director_assets_v3/end.png", 3)
            val previous = asset("user://shot_exchange_queue/assets/p/shot_0001/r1/frame_000.png", 4)
            val identity = asset("user://director_assets_v3/person.png", 5)
            val actor = JSONObject().put("reference",identity).put("id","actor_2").put("kind","actor")
            val absent = JSONObject().put("reference",start).put("id","actor_1").put("kind","actor")
            val scene = JSONObject().put("items",JSONArray().put(actor))
            val key = JSONObject().put("scene",scene).put("frame",27).put("note","Hold").put("guide",middle)
            val shot = JSONObject().put("start",scene).put("end",scene).put("start_guide",start).put("end_guide",end)
                .put("transition","continuous").put("keyframes",JSONArray().put(key))
                .put("action","Turn").put("dialogue","S1 says hello").put("camera","Pan left").put("sound","Steps")
            val queued = JSONObject().put("type","SHOT_READY").put("version",1).put("index",1)
                .put("shot_id","shot_0002").put("project_id","p").put("revision",3).put("depends_on","shot_0001")
                .put("previous_ending_frames",JSONArray().put(previous)).put("shot",shot)
                .put("prompt_sections",JSONObject().put("summary","Dance").put("detailed_description","Stale shot"))
                .put("references",JSONObject().put("characters",JSONArray().put(absent).put(actor)))
                .put("media_manifest",JSONObject().put("version",1).put("assets",entries))
            fun prepare(frames: Int = 124) = DirectorH3WireRequest.prepareLive(queued, files,
                DirectorH3WireRequest.Settings(384,384,frames,24), "/tmp/target.nmv1")
            val staged = prepare()
            assertEquals(3, staged.revision)
            assertEquals("shot_0002",staged.shotId)
            assertEquals(files[identity],staged.media[identity])
            val wire = staged.wire
            val identities = wire.getJSONArray("director_identities")
            assertEquals(1, identities.length())
            assertEquals(2, identities.getJSONObject(0).getInt("subject"))
            assertTrue(wire.getString("prompt").contains("S2 uses <Picture 1>"))
            assertArrayEquals(files.getValue(identity).readBytes(),
                Base64.getDecoder().decode(identities.getJSONObject(0).getString("image")))
            absent.put("id","actor_2")
            assertThrows(IllegalArgumentException::class.java) { prepare() }
            absent.put("id","actor_1")
            assertEquals(124,wire.getInt("frames"))
            assertArrayEquals(files.getValue(previous).readBytes(),Base64.getDecoder().decode(wire.getString("image")))
            assertArrayEquals(files.getValue(end).readBytes(),Base64.getDecoder().decode(wire.getString("end_image")))
            val mapped = wire.getJSONArray("timed_guides").getJSONObject(0)
            assertEquals(60,mapped.getInt("frame"))
            assertArrayEquals(files.getValue(middle).readBytes(),Base64.getDecoder().decode(mapped.getString("image")))
            val prompt = wire.getString("prompt")
            for (phrase in listOf("Dance", "[Shot 2]", "Turn", "Pan left", "S1 says hello", "Steps", "At local frame 60: Hold"))
                assertTrue(prompt.contains(phrase))
            assertFalse(prompt.contains("Stale shot"))
            assertTrue(prompt.contains("The target video lasts 5.17 seconds."))
            // A 54/55 authored pose is valid on a 39-frame phone shot.
            // Rejecting that authoring index against 39 before mapping used
            // to prevent short shots from rendering at all.
            key.put("frame",54)
            val shorter = prepare(39).wire
            assertEquals(39, shorter.getInt("frames"))
            assertEquals(37, shorter.getJSONArray("timed_guides").getJSONObject(0).getInt("frame"))
            assertTrue(shorter.getString("prompt").contains("At local frame 37: Hold"))
            assertThrows(IllegalArgumentException::class.java) { prepare(22) } // collapses onto end
            key.put("frame",50)
            val shortest = prepare(22).wire
            assertEquals(19, shortest.getJSONArray("timed_guides").getJSONObject(0).getInt("frame"))
            val pinned = JSONObject().put("width",384).put("height",384).put("frames",39).put("fps",24.0)
            queued.put("h3_settings",pinned)
            assertEquals(39,prepare(39).wire.getInt("frames"))
            assertThrows(IllegalArgumentException::class.java) { prepare(56) }
            pinned.put("frames",39.5)
            assertThrows(IllegalArgumentException::class.java) { prepare(39) }
            queued.remove("h3_settings")
            key.put("frame",27)
            // The transport-only fixture stands in for selected music bytes.
            // Native sound decoding is independently exercised on Android.
            val musicAlias = "user://director_assets_v3/music.mp3"
            val musicBytes = "test-selected-audio".toByteArray()
            val musicHash = java.security.MessageDigest.getInstance("SHA-256")
                .digest(musicBytes).joinToString("") { "%02x".format(it.toInt() and 255) }
            files[musicAlias] = File(dir,"$musicHash.mp3").apply { writeBytes(musicBytes) }
            entries.put(JSONObject().put("sha256",musicHash).put("bytes",musicBytes.size)
                .put("extension","mp3").put("sources",JSONArray().put(musicAlias)))
            queued.getJSONObject("references").put("soundtrack",musicAlias)
            val soundPrompt = prepare().wire.getString("prompt")
            assertTrue(soundPrompt.contains("Do not generate background music"))
            assertTrue(soundPrompt.contains("S1 says hello"))
            assertTrue(soundPrompt.contains("Steps"))
            queued.put("depends_on","shot_0003")
            assertThrows(IllegalArgumentException::class.java) { prepare() }
            queued.put("depends_on","").put("previous_ending_frames",JSONArray())
            shot.put("transition","cut")
            assertArrayEquals(files.getValue(start).readBytes(),Base64.getDecoder().decode(prepare().wire.getString("image")))
            assertEquals("continuous",staged.snapshot.getJSONObject("shot").getString("transition"))
            for (bad in listOf(0,27.5,"27",55)) {
                key.put("frame",bad)
                assertThrows(IllegalArgumentException::class.java) { prepare() }
            }
            key.put("frame",27)
            actor.put("reference","user://director_assets_v3/missing.png")
            assertThrows(IllegalArgumentException::class.java) { prepare() }
            actor.put("reference",identity)
            files.getValue(end).writeBytes(files.getValue(start).readBytes())
            assertThrows(IllegalArgumentException::class.java) { prepare() }
        } finally { dir.deleteRecursively() }
    }
}
