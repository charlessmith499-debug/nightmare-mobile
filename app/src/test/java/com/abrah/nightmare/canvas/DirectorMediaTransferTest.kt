package com.abrah.nightmare.canvas

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.security.MessageDigest
import java.util.Base64

class DirectorMediaTransferTest {
    @Test fun multiShotDialogueUsesContinuousAudioClock() {
        // Even matching AAC codecs must be decoded into one sample timeline:
        // concatenating their encoded packets preserves per-clip priming and
        // can create gaps or lose dialogue across a continuous cut.
        assertTrue(DirectorAssembly.requiresContinuousMix(2, true, false, true, true))
        assertTrue(DirectorAssembly.requiresContinuousMix(3, true, false, true, false))
        assertTrue(DirectorAssembly.requiresContinuousMix(2, true, true, true, true))
        assertTrue(DirectorAssembly.requiresContinuousMix(2, false, true, false, false))
        assertFalse(DirectorAssembly.requiresContinuousMix(2, false, false, false, false))
        assertFalse(DirectorAssembly.requiresContinuousMix(1, true, false, true, true))
        assertTrue(DirectorAssembly.requiresContinuousMix(1, true, false, false, true))
    }

    @Test fun authenticatedAssemblyAudioResumesAndRejectsMismatchedChunks() {
        val root = kotlin.io.path.createTempDirectory("director-audio").toFile()
        try {
            val content = ByteArray(90017) { (it % 239).toByte() }
            val digest = MessageDigest.getInstance("SHA-256").digest(content)
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            val key = "a".repeat(64)
            val request = JSONObject().put("type", "PROJECT_ASSEMBLE").put("project_id", "project")
                .put("soundtrack_uri", "user://music/score.wav").put("soundtrack_sha256", digest)
            var calls = 0
            val fetch: (JSONObject) -> JSONObject = { query ->
                calls++
                val offset = query.getInt("offset")
                assertEquals(key, query.getString("assembly_id"))
                assertEquals(digest, query.getString("sha256"))
                val part = content.copyOfRange(offset, minOf(content.size, offset + 32768))
                JSONObject().put("type", "ASSEMBLY_AUDIO_CHUNK").put("project_id", "project")
                    .put("assembly_id", key).put("sha256", digest).put("offset", offset)
                    .put("bytes", content.size).put("eof", offset + part.size == content.size)
                    .put("base64", Base64.getEncoder().encodeToString(part))
            }
            val partial = File(root, digest + ".wav.part")
            partial.writeBytes(content.copyOfRange(0, 32768))
            val file = requireNotNull(DirectorMediaTransfer.downloadAssemblySoundtrack(root, request, key, fetch))
            assertArrayEquals(content, file.readBytes())
            assertEquals(3, calls) // boundary chunk is revalidated after restart
            assertEquals(file, DirectorMediaTransfer.downloadAssemblySoundtrack(root, request, key) {
                throw AssertionError("verified soundtrack must not download twice")
            })
            file.delete()
            partial.writeBytes(content)
            val recovered = requireNotNull(DirectorMediaTransfer.downloadAssemblySoundtrack(root, request, key) {
                throw AssertionError("complete fsynced soundtrack must recover without requesting offset == length")
            })
            assertArrayEquals(content, recovered.readBytes())
            assertFalse(partial.exists())
            recovered.delete()
            partial.delete()
            // A corrupted complete-size partial must restart inside the
            // source rather than asking for the forbidden offset == EOF.
            val exact = ByteArray(32768) { (it % 191).toByte() }
            val exactHash = MessageDigest.getInstance("SHA-256").digest(exact)
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            val exactRequest = JSONObject(request.toString()).put("soundtrack_sha256", exactHash)
            val exactPart = File(root, exactHash + ".wav.part")
            exactPart.writeBytes(ByteArray(32768) { 0 })
            var exactCalls = 0
            val repaired = DirectorMediaTransfer.downloadAssemblySoundtrack(root, exactRequest, key) { query ->
                exactCalls++
                assertEquals(0, query.getInt("offset"))
                JSONObject().put("type", "ASSEMBLY_AUDIO_CHUNK").put("project_id", "project")
                    .put("assembly_id", key).put("sha256", exactHash).put("offset", 0)
                    .put("bytes", exact.size).put("eof", true)
                    .put("base64", Base64.getEncoder().encodeToString(exact))
            }
            assertEquals(1, exactCalls)
            assertArrayEquals(exact, requireNotNull(repaired).readBytes())
            assertThrows(IllegalArgumentException::class.java) {
                DirectorMediaTransfer.downloadAssemblySoundtrack(root, request, key) { query ->
                    fetch(query).put("assembly_id", "wrong")
                }
            }
        } finally { root.deleteRecursively() }
    }

    private val bytes = ByteArray(80011) { (it % 251).toByte() }
    private val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
    private val source = "user://director_assets_v3/reference.png"
    @Test fun preservesExactRevisionForRestartAndAssembly() {
        val root = kotlin.io.path.createTempDirectory("outputs").toFile()
        try {
            val frame = File(root, "original.png").apply { writeBytes(bytes) }
            val clip = File(root, "original.mp4").apply { writeBytes(bytes) }
            fun result(id: String) = JSONObject().put("type","SHOT_COMPLETE").put("version",1)
                .put("project_id","test").put("shot_id",id).put("revision",3)
                .put("clip_uri","phone://$id").put("ending_frames",JSONArray().put("frame.png"))
            val shots = JSONArray()
            for (id in listOf("shot_0001","shot_0002")) {
                val key = result(id)
                val saved = DirectorMediaTransfer.retain(root, key, listOf(frame), clip)
                assertNotEquals(clip,saved.clip)
                assertEquals(saved.clip,DirectorMediaTransfer.retain(root,key,listOf(frame),clip).clip)
                shots.put(key.put("sha256",hash).put("transition", if (shots.length()==0) "cut" else "continuous"))
            }
            clip.appendText("changed")
            assertThrows(IllegalArgumentException::class.java) {
                DirectorMediaTransfer.retain(root,result("shot_0001"),listOf(frame),clip)
            }
            assertTrue(clip.delete() && frame.delete())
            val request = JSONObject().put("version",1).put("type","PROJECT_ASSEMBLE")
                .put("project_id","test").put("clips",shots)
            fun assemble() = DirectorMediaTransfer.assemblyParts(root,JSONObject(request.toString()))
            val parts = assemble()
            assertEquals(listOf(false,true),parts.map { it.continuous })
            // Godot queue JSON can serialize its integral protocol version
            // as 1.0, including on the final assembly request.
            request.put("version", 1.0)
            assertEquals(parts, DirectorMediaTransfer.assemblyParts(root,request))
            for (bad in listOf("1",1.5,2,true)) {
                request.put("version",bad)
                assertThrows(IllegalArgumentException::class.java) { DirectorMediaTransfer.assemblyParts(root,request) }
            }
            request.put("version",1)
            val spans = DirectorMediaTransfer.spans(parts + parts.first(),listOf(56,73,39),24)
            assertEquals(listOf(55,73,39),spans.map { it.frames })
            assertEquals(listOf(0,55,128),spans.map { it.first })
            assertEquals(167L * 1000000 / 24, spans.last().endUs)
            assertEquals(spans.first().endUs,spans[1].startUs)
            val song = File(root,"$hash.m4a").apply { writeBytes(bytes) }
            request.put("soundtrack_uri","user://song.m4a").put("soundtrack_sha256",hash)
            assertEquals(song,DirectorMediaTransfer.soundtrack(root,request))
            song.appendText("corrupt")
            assertThrows(IllegalArgumentException::class.java) { DirectorMediaTransfer.soundtrack(root,request) }
            assertArrayEquals(bytes, parts.first().file.readBytes())
            val second = shots.getJSONObject(1)
            for ((field,value) in listOf("revision" to 2, "clip_uri" to "../oops", "sha256" to "0".repeat(64),
                "shot_id" to "shot_0001", "transition" to "invalid")) {
                val before = second.get(field)
                second.put(field,value)
                assertThrows(IllegalArgumentException::class.java) { assemble() }
                second.put(field,before)
            }
            request.put("project_id","other")
            assertThrows(IllegalArgumentException::class.java) { assemble() }
            request.put("project_id","test")
            parts.last().file.appendText("damage")
            assertThrows(IllegalArgumentException::class.java) { assemble() }
            assertArrayEquals(bytes,DirectorMediaTransfer.restore(root,result("shot_0001")).frames.single().readBytes())
        } finally { root.deleteRecursively() }
    }

    @Test fun rejectsTamperedSavedOutputMetadataBeforeReplay() {
        val root = kotlin.io.path.createTempDirectory("director-restore-tamper").toFile()
        try {
            val frame = File(root, "frame.png").apply { writeBytes(bytes) }
            val clip = File(root, "clip.mp4").apply { writeBytes(bytes) }
            val receipt = JSONObject().put("type", "SHOT_COMPLETE").put("version", 1)
                .put("project_id", "p").put("shot_id", "shot_0001").put("revision", 1)
                .put("clip_uri", "phone://p/shot_0001/r1")
                .put("ending_frames", JSONArray().put("end.png"))
            val output = DirectorMediaTransfer.retain(root, receipt, listOf(frame), clip)
            val metadata = File(output.clip.parentFile, "result.json")
            val original = metadata.readText()
            fun reject(change: (JSONObject) -> Unit) {
                val altered = JSONObject(original)
                change(altered)
                metadata.writeText(altered.toString())
                try {
                    assertThrows(IllegalArgumentException::class.java) {
                        DirectorMediaTransfer.restore(root, receipt)
                    }
                } finally {
                    metadata.writeText(original)
                }
            }
            reject { it.getJSONObject("receipt").put("clip_uri", "") }
            reject { it.getJSONObject("receipt").put("project_id", "different") }
            reject { it.getJSONObject("receipt").put("shot_id", "shot_0002") }
            reject { it.getJSONObject("receipt").put("revision", 2) }
            reject { it.getJSONObject("receipt").put("ending_frames", JSONArray().put("../end.png")) }
            reject { it.getJSONObject("receipt").put("ending_frames", JSONArray().put("bad.jpg")) }
            reject { it.getJSONArray("hashes").put(0, "not-a-sha256") }
            reject { it.getJSONArray("hashes").put(1, "0".repeat(64)) }
            assertArrayEquals(bytes, DirectorMediaTransfer.restore(root, receipt).clip.readBytes())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun resultUploadResumesAtPreviouslyPersistedRemoteChunkBoundary() {
        val root = kotlin.io.path.createTempDirectory("director-upload-resume").toFile()
        try {
            val frame = File(root, "end.png").apply { writeBytes(bytes) }
            val clip = File(root, "clip.mp4").apply { writeBytes(bytes) }
            val receipt = JSONObject().put("type", "SHOT_COMPLETE").put("version", 1)
                .put("project_id", "p").put("shot_id", "shot_0001").put("revision", 2)
                .put("clip_uri", "phone://p/shot_0001/r2")
                .put("ending_frames", JSONArray().put("end.png"))
            val offsets = mutableMapOf<Int, MutableList<Int>>()
            DirectorMediaTransfer.sendFrames(receipt, listOf(frame), clip) { chunk ->
                val index = chunk.getInt("index")
                val offset = chunk.getInt("offset")
                offsets.getOrPut(index) { mutableListOf() }.add(offset)
                val length = Base64.getDecoder().decode(chunk.getString("base64")).size
                JSONObject().put("type", "ACK").put("for", "FRAME_CHUNK")
                    .put("project_id", chunk.getString("project_id"))
                    .put("shot_id", chunk.getString("shot_id"))
                    .put("revision", chunk.getInt("revision"))
                    .put("index", index).put("sha256", chunk.getString("sha256"))
                    .put("next_offset", if (offset == 0) 65536 else offset + length)
            }
            assertEquals(listOf(0, 65536), offsets[0])
            assertEquals(listOf(0, 65536), offsets[8])
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun resultUploadAcceptsOnlyContiguousAcknowledgedChunks() {
        val root = kotlin.io.path.createTempDirectory("director-upload-contiguous").toFile()
        try {
            val frame = File(root, "end.png").apply { writeBytes(bytes) }
            val clip = File(root, "clip.mp4").apply { writeBytes(bytes) }
            val receipt = JSONObject().put("type", "SHOT_COMPLETE").put("version", 1)
                .put("project_id", "p").put("shot_id", "shot_0001").put("revision", 2)
                .put("clip_uri", "phone://p/shot_0001/r2")
                .put("ending_frames", JSONArray().put("end.png"))
            val offsets = mutableMapOf<Int, MutableList<Int>>()
            val descriptors = DirectorMediaTransfer.sendFrames(receipt, listOf(frame), clip) { chunk ->
                val index = chunk.getInt("index")
                val offset = chunk.getInt("offset")
                offsets.getOrPut(index) { mutableListOf() }.add(offset)
                val length = Base64.getDecoder().decode(chunk.getString("base64")).size
                JSONObject().put("type", "ACK").put("for", "FRAME_CHUNK")
                    .put("project_id", chunk.getString("project_id"))
                    .put("shot_id", chunk.getString("shot_id"))
                    .put("revision", chunk.getInt("revision"))
                    .put("index", index).put("sha256", chunk.getString("sha256"))
                    .put("next_offset", offset + length)
            }
            assertEquals(listOf(0, 32768, 65536), offsets[0])
            assertEquals(listOf(0, 32768, 65536), offsets[8])
            assertEquals(1, descriptors.length())
            assertEquals(hash, descriptors.getJSONObject(0).getString("sha256"))
            assertEquals(hash, receipt.getJSONObject("clip_media").getString("sha256"))
        } finally {
            root.deleteRecursively()
        }
    }

    private fun payload(): JSONObject = JSONObject().put("type", "SHOT_READY").put("project_id", "p")
        .put("shot_id", "s").put("revision", 2).put("media_manifest", JSONObject().put("version", 1)
            .put("assets", JSONArray().put(JSONObject().put("sha256", hash).put("bytes", bytes.size)
                .put("extension", "png").put("sources", JSONArray().put(source)))))
    private fun reply(request: JSONObject): JSONObject {
        assertEquals(hash, request.getString("sha256"))
        assertEquals("p", request.getString("project_id"))
        assertEquals("s", request.getString("shot_id"))
        assertEquals(2, request.getInt("revision"))
        val offset = request.getInt("offset")
        val end = minOf(offset + DirectorMediaTransfer.CHUNK_BYTES, bytes.size)
        return JSONObject(request.toString()).put("type", "ASSET_CHUNK").put("bytes", bytes.size)
            .put("base64", Base64.getEncoder().encodeToString(bytes.copyOfRange(offset, end))).put("eof", end == bytes.size)
    }

    @Test fun packageRetainsExactAuthoredSceneAndRefusesMixedRevisions() {
        val directory = java.nio.file.Files.createTempDirectory("director-package").toFile()
        try {
            val request = payload()
            val item = JSONObject().put("id", "actor1").put("kind", "actor")
                .put("reference", source).put("photo_views", JSONObject().put("face", source))
            val scene = JSONObject().put("items", JSONArray().put(item))
            val wire = JSONObject().put("start", scene).put("end", scene).put("keyframes", JSONArray())
                .put("action", "Authored pose")
            request.put("shot", wire).put("references", JSONObject().put("characters", JSONArray().put(item)))
                .put("previous_ending_frames", JSONArray())
            val raw = JSONObject(wire.toString())
            raw.getJSONObject("start").getJSONArray("items").getJSONObject(0).put("appearance_mode", "reference")
            val document = JSONObject().put("version", 1).put("request", request)
                .put("authored_shot", raw).put("actor_order", JSONArray().put("actor1"))
            val packed = document.toString().toByteArray(Charsets.UTF_8)
            val packageHash = MessageDigest.getInstance("SHA-256").digest(packed)
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            val alias = "user://shot_exchange_queue/assets/packages/$packageHash.json"
            val envelope = JSONObject(request.toString()).put("scene_package", JSONObject().put("version", 1)
                .put("sha256", packageHash).put("source", alias))
            envelope.getJSONObject("media_manifest").getJSONArray("assets").put(JSONObject()
                .put("sha256", packageHash).put("bytes", packed.size).put("extension", "json")
                .put("sources", JSONArray().put(alias)))
            val serve: (JSONObject) -> JSONObject = { chunk ->
                if (chunk.getString("sha256") == hash) reply(chunk)
                else {
                    assertEquals(packageHash, chunk.getString("sha256"))
                    val offset = chunk.getInt("offset")
                    val end = minOf(offset + DirectorMediaTransfer.CHUNK_BYTES, packed.size)
                    JSONObject(chunk.toString()).put("type", "ASSET_CHUNK").put("bytes", packed.size)
                        .put("base64", Base64.getEncoder().encodeToString(packed.copyOfRange(offset, end)))
                        .put("eof", end == packed.size)
                }
            }
            val mixed = JSONObject(envelope.toString())
            mixed.getJSONObject("shot").put("action", "Uncommitted edit")
            assertThrows(IllegalArgumentException::class.java) { DirectorMediaTransfer.download(mixed, directory, serve) }
            val ledger = File(directory, "scene-packages/p/s/r2/package.json")
            assertFalse(ledger.exists())
            val resolved = DirectorMediaTransfer.download(envelope, directory, serve)
            assertArrayEquals(packed, ledger.readBytes())
            assertThrows(IllegalArgumentException::class.java) {
                DirectorMediaTransfer.requirePackageAcknowledged(envelope, directory)
            }
            assertEquals(packageHash, DirectorMediaTransfer.hash(resolved.getValue(alias)))
            assertArrayEquals(bytes, resolved.getValue(source).readBytes())
            assertEquals(resolved, DirectorMediaTransfer.download(envelope, directory) { error("Unexpected retransmit") })
            assertThrows(IllegalArgumentException::class.java) { DirectorMediaTransfer.download(mixed, directory, serve) }
            assertArrayEquals(packed, ledger.readBytes())
        } finally { directory.deleteRecursively() }
    }

    @Test fun resumesInterruptedChunkStreamAndReusesVerifiedCache() {
        val directory = java.nio.file.Files.createTempDirectory("director-media").toFile()
        try {
            var calls=0
            assertThrows(java.io.EOFException::class.java) {
                DirectorMediaTransfer.download(payload(), directory) {
                    if (++calls == 2) throw java.io.EOFException()
                    reply(it)
                }
            }
            assertFalse(File(directory, "$hash.png").exists())
            assertEquals(32768L, File(directory, "$hash.png.part").length())
            val offsets = mutableListOf<Int>()
            val result = DirectorMediaTransfer.download(payload(), directory) {
                offsets.add(it.getInt("offset")); reply(it)
            }
            assertEquals(listOf(32768, 65536), offsets)
            assertArrayEquals(bytes, result.getValue(source).readBytes())
            assertEquals(result, DirectorMediaTransfer.download(payload(), directory) { error("Unexpected network read") })
        } finally { directory.deleteRecursively() }
    }


    @Test fun resumedMediaTransferRejectsCrossRevisionChunkAndPreservesVerifiedPrefix() {
        val directory = java.nio.file.Files.createTempDirectory("director-cross-revision").toFile()
        try {
            var reads = 0
            assertThrows(java.io.EOFException::class.java) {
                DirectorMediaTransfer.download(payload(), directory) { request ->
                    if (++reads == 2) throw java.io.EOFException("connection interrupted")
                    reply(request)
                }
            }
            val partial = File(directory, "$hash.png.part")
            assertEquals(DirectorMediaTransfer.CHUNK_BYTES.toLong(), partial.length())
            val prefix = partial.readBytes()
            assertThrows(IllegalArgumentException::class.java) {
                DirectorMediaTransfer.download(payload(), directory) { request ->
                    reply(request).put("revision", 3)
                }
            }
            assertArrayEquals(prefix, partial.readBytes())
            val offsets = mutableListOf<Int>()
            val recovered = DirectorMediaTransfer.download(payload(), directory) { request ->
                offsets.add(request.getInt("offset"))
                reply(request)
            }
            assertEquals(listOf(32768,65536), offsets)
            assertArrayEquals(bytes, recovered.getValue(source).readBytes())
            assertEquals(hash, DirectorMediaTransfer.hash(recovered.getValue(source)))
        } finally { directory.deleteRecursively() }
    }

    @Test fun damagedCompletedMediaCacheIsDownloadedAgain() {
        val directory = java.nio.file.Files.createTempDirectory("director-media-repair").toFile()
        try {
            val original = DirectorMediaTransfer.download(payload(), directory, ::reply).getValue(source)
            assertArrayEquals(bytes, original.readBytes())
            val corrupted = original.readBytes()
            corrupted[0] = (corrupted[0].toInt() xor 1).toByte()
            original.writeBytes(corrupted)
            var requests = 0
            val repaired = DirectorMediaTransfer.download(payload(), directory) {
                requests++
                reply(it)
            }.getValue(source)
            assertTrue("Corrupt cache must trigger a fresh download", requests > 0)
            assertArrayEquals(bytes, repaired.readBytes())
            assertEquals(hash, DirectorMediaTransfer.hash(repaired))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun rejectsCorruptWrongRevisionAndUnsafeManifest() {
        val directory = java.nio.file.Files.createTempDirectory("director-media-invalid").toFile()
        try {
            assertThrows(IllegalArgumentException::class.java) {
                DirectorMediaTransfer.download(payload(), directory) { reply(it).put("revision", 1) }
            }
            assertFalse(File(directory, "$hash.png").exists())
            assertThrows(IllegalArgumentException::class.java) {
                DirectorMediaTransfer.download(payload(), directory) {
                    val r=reply(it)
                    val decoded=Base64.getDecoder().decode(r.getString("base64"))
                    decoded[0]=(decoded[0].toInt() xor 1).toByte()
                    r.put("base64", Base64.getEncoder().encodeToString(decoded))
                }
            }
            assertFalse(File(directory, "$hash.png").exists())
            assertFalse(File(directory, "$hash.png.part").exists())
            val invalid=payload()
            invalid.getJSONObject("media_manifest").getJSONArray("assets").getJSONObject(0)
                .put("sources", JSONArray().put("user://director_assets_v3/../secret.png"))
            assertThrows(IllegalArgumentException::class.java) {
                DirectorMediaTransfer.download(invalid, directory) { error("Manifest should be rejected before requesting bytes") }
            }
        } finally { directory.deleteRecursively() }
    }

    @Test(timeout = 60000) fun liveGodotRoundTripWithInterruptedFrameAndDuplicateReceipt() {
        val binary = System.getenv("DIRECTOR_GODOT")
        org.junit.Assume.assumeTrue(binary != null)
        val directory = java.nio.file.Files.createTempDirectory("director-roundtrip").toFile()
        val clip = File(System.getenv("DIRECTOR_CLIP"))
        val process = ProcessBuilder(binary, "--headless", "--path", System.getenv("DIRECTOR_PROJECT"),
            "--script", "res://tests/phone_loopback.gd").redirectErrorStream(true).apply {
            environment()["XDG_DATA_HOME"] = directory.absolutePath
        }.start()
        try {
            val reader = process.inputStream.bufferedReader()
            while (true) {
                val line = reader.readLine() ?: error("Godot did not start")
                if (line.contains("SCRIPT ERROR")) error(line)
                if (line.contains("DIRECTOR_LOOPBACK_READY")) break
            }
            val pairing = """{"bridge_version":1,"transport":"wifi_direct","host":"127.0.0.1","port":47651,"token":"loopback-fixture-123"}"""
            // Interrupted actual phone-to-tablet workflow upload. Resume
            // through the production client without pulling/rendering a shot.
            val graph = JSONObject("""{"format":2,"nodes":[{"id":"p","type":"core.prompt","params":{"prompt":""},"inputs":{}},{"id":"h3","type":"h3.sample","params":{},"inputs":{"prompt":"p:prompt"}}]}""")
            graph.getJSONArray("nodes").getJSONObject(0).getJSONObject("params")
                .put("prompt", "Walk forward. ".repeat(7000))
            val workflow = JSONObject().put("version", 1).put("id", "ab".repeat(16))
                .put("name", "Interrupted workflow").put("graph", graph)
                .put("images", JSONArray()).put("missing", JSONArray())
            val content = workflow.toString().toByteArray(Charsets.UTF_8)
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(content)
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            val descriptor = JSONObject().put("id", workflow.getString("id"))
                .put("sha256", digest).put("bytes", content.size)
            val chunkSize = DirectorMediaTransfer.CHUNK_BYTES
            DirectorBridgeClient.connect(pairing).use { client ->
                assertEquals(0, client.exchange("WORKFLOW_BEGIN", descriptor).getInt("next_offset"))
                val first = JSONObject(descriptor.toString()).put("offset", 0)
                    .put("base64", Base64.getEncoder().encodeToString(content.copyOfRange(0, chunkSize)))
                assertEquals(chunkSize, client.exchange("WORKFLOW_CHUNK", first).getInt("next_offset"))
            }
            DirectorBridgeClient.connect(pairing).use { client ->
                val progress = mutableListOf<Int>()
                assertTrue(client.uploadWorkflow(workflow) { progress.add(it) }.getBoolean("complete"))
                assertTrue(progress.first() > 0)
                assertEquals(100, progress.last())
                assertTrue(client.uploadWorkflow(workflow).getBoolean("complete"))
            }
            val filename = "PHONE_WORKFLOW_" + workflow.getString("id") + ".json"
            assertArrayEquals(content, directory.walk().single { it.name == filename }.readBytes())
            val result = JSONObject().put("type","SHOT_COMPLETE").put("version",1).put("project_id","p")
                .put("shot_id","shot_0001").put("revision",2).put("clip_uri","phone://clip")
                .put("ending_frames", JSONArray().put("end.png"))
            val outputRoot = File(directory, "outputs")
            val frames = DirectorBridgeClient.connect(pairing).use { client ->
                val receiving = DirectorPendingLease(File(directory, "receive-lease.json"))
                val assembly = DirectorPendingAssembly.inDirectory(directory)
                val accepted = DirectorQueuePreflight.acquire(receiving, assembly, client::pull)!!
                val shot = accepted.getJSONObject("payload")
                assertEquals(shot.toString(), receiving.load()!!.toString())
                assertEquals(1, DirectorQueuePreflight.stageReceive(client, receiving, directory))
                assertEquals(accepted.getJSONObject("payload").toString(),
                    DirectorQueuePreflight.acquire(receiving, assembly) { error("Repeated Receive must not PULL another shot") }!!
                        .getJSONObject("payload").toString())
                // Automatic inference uses precisely the already verified media.
                val media = client.downloadQueuedMedia(shot, directory)
                val files = media.values.toList()
                val prepared = DirectorH3WireRequest.prepareLive(shot, media,
                    DirectorH3WireRequest.Settings(256,256,73,24), "/tmp/fixture.nmv1")
                val wire = prepared.wire
                assertTrue(wire.getString("prompt").contains("Loopback staging"))
                assertTrue(wire.getString("prompt").contains("Track left"))
                assertEquals(73,wire.getInt("frames"))
                val guide = wire.getJSONArray("timed_guides").getJSONObject(0)
                assertEquals(35,guide.getInt("frame"))
                assertArrayEquals(files.single().readBytes(),Base64.getDecoder().decode(guide.getString("image")))
                assertTrue(files.single().length() > 3 * DirectorMediaTransfer.CHUNK_BYTES)
                val saved = DirectorMediaTransfer.retain(outputRoot, result, files, clip)
                assertThrows(java.io.EOFException::class.java) {
                    DirectorMediaTransfer.sendFrames(saved.result, saved.frames, saved.clip) { chunk ->
                        if (chunk.getInt("offset") >= 65536) throw java.io.EOFException()
                        val bad = JSONObject(chunk.toString()).put("revision",1)
                        assertEquals("ERROR",client.exchange("FRAME_CHUNK",bad).getString("type"))
                        client.exchange("FRAME_CHUNK",chunk)
                    }
                }
                files
            }
            DirectorBridgeClient.connect(pairing).use { client ->
                val offsets = mutableListOf<Int>()
                val recovered = DirectorMediaTransfer.restore(outputRoot, result)
                val descriptors = DirectorMediaTransfer.sendFrames(result, recovered.frames, recovered.clip) {
                    offsets.add(it.getInt("offset"))
                    client.exchange("FRAME_CHUNK", it)
                }
                assertEquals(listOf(0,65536), offsets.take(2))
                val wrong = JSONArray(descriptors.toString())
                wrong.getJSONObject(0).put("bytes",1)
                assertEquals("ERROR",client.submitShotResult(result, wrong).getString("type"))
                wrong.getJSONObject(0).put("sha256","0".repeat(64))
                assertEquals("ERROR",client.submitShotResult(result, wrong).getString("type"))
                val noClip = JSONObject(result.toString()).apply { remove("clip_media") }
                assertEquals("ERROR",client.submitShotResult(noClip, descriptors).getString("type"))
                val badClip = JSONObject(result.toString())
                badClip.getJSONObject("clip_media").put("sha256","0".repeat(64))
                assertEquals("ERROR",client.submitShotResult(badClip,descriptors).getString("type"))
                assertEquals("RECEIVED",client.submitShotResult(result, descriptors).getString("type"))
                assertTrue(client.submitRenderedShot(result,frames,clip).getBoolean("duplicate"))
                assertEquals("EMPTY",client.pull().getString("type"))
                val stored = directory.walk().single { it.name == "p_shot_0001_r2_000.png" }
                assertArrayEquals(frames.single().readBytes(),stored.readBytes())
                assertArrayEquals(clip.readBytes(),directory.walk().single { it.name=="clip.mp4" }.readBytes())
                // Exercise the actual Kotlin -> Godot stop handshake after a
                // phone process restart. The previous clip remains intact.
                val outgoing = directory.walk().single { it.isDirectory && it.name == "outgoing" }
                val journal = File(directory, "stop-lease.json")
                val lease = DirectorPendingLease(journal)
                val active = JSONObject().put("type", "SHOT_READY").put("version", 1)
                    .put("require_clip", true).put("project_id", "p").put("shot_id", "shot_0002")
                    .put("revision", 1).put("shot", JSONObject()).put("references", JSONObject())
                    .put("media_manifest", JSONObject())
                val queue = File(outgoing, "next-shot.json")
                queue.writeText(active.toString())
                val pulled = client.pull().getJSONObject("payload")
                lease.save(pulled)
                val marker = JSONObject().put("type", "SHOT_CANCEL_REQUEST").put("version", 1)
                    .put("project_id", "p").put("shot_id", "shot_0002").put("revision", 1)
                // Simulate a silent native render: no progress callback, only
                // the production heartbeat. The real tablet sends the stop in
                // its authenticated status ACK; it must interrupt the owner.
                val heartbeat = DirectorRenderHeartbeat().apply { phase("generating"); cooling(true) }
                val reports = java.util.concurrent.atomic.AtomicInteger()
                val aborts = java.util.concurrent.atomic.AtomicInteger()
                assertThrows(kotlinx.coroutines.CancellationException::class.java) {
                    runBlocking {
                        heartbeat.watch(intervalMs = 25, report = { status ->
                            assertEquals("cooling", status.status)
                            assertEquals(0, status.percent)
                            val ack = client.sendRenderStatus("p", status.status, "shot_0002", status.percent, 1)
                            reports.incrementAndGet()
                            ack.optBoolean("cancel_requested")
                        }, abort = { aborts.incrementAndGet(); Unit }) {
                            withTimeout(4_000) {
                                while (reports.get() < 2) delay(10)
                                File(outgoing, "CANCEL_REQUEST_p_shot_0002_r1.json").writeText(marker.toString())
                                awaitCancellation()
                            }
                        }
                    }
                }
                assertTrue(reports.get() >= 3)
                assertEquals(1, aborts.get())
                assertEquals(1, lease.load()!!.getInt("revision"))
                assertEquals("cancel_requested", client.leaseState(pulled))
                assertTrue(DirectorQueuePreflight.reconcileCancellation(client, DirectorPendingLease(journal)))
                assertNull(lease.load())
                assertFalse(queue.exists())
                assertEquals("cancelled", client.leaseState(pulled))
                assertEquals("cancelled", client.acknowledgeCancellation(pulled))
                assertArrayEquals(clip.readBytes(),directory.walk().single { it.name=="clip.mp4" }.readBytes())
                // Cancellation requested before the phone obtained any lease.
                active.put("revision", 2)
                marker.put("revision", 2)
                queue.writeText(active.toString())
                File(outgoing, "CANCEL_REQUEST_p_shot_0002_r2.json").writeText(marker.toString())
                assertTrue(DirectorQueuePreflight.reconcileCancellation(client, lease))
                assertNull(lease.load())
                assertFalse(queue.exists())
                assertEquals("cancelled", client.leaseState(active))
            }
        } finally {
            process.destroyForcibly().waitFor()
            directory.deleteRecursively()
        }
    }
    @Test(timeout = 75000) fun liveEditorRunsContinuousCalendarToFilmAcknowledgement() {
        val binary = System.getenv("DIRECTOR_GODOT")
        org.junit.Assume.assumeTrue(binary != null)
        val directory = java.nio.file.Files.createTempDirectory("director-calendar").toFile()
        val fixture = File(System.getenv("DIRECTOR_CLIP"))
        val process = ProcessBuilder(binary, "--headless", "--path", System.getenv("DIRECTOR_PROJECT"),
            "--script", "res://tests/phone_calendar_loopback.gd").redirectErrorStream(true).apply {
            environment()["XDG_DATA_HOME"] = directory.absolutePath
        }.start()
        val transcript = File(directory,"godot.log")
        // Drain Godot output concurrently, including any later editor errors.
        val logger = Thread {
            process.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { transcript.appendText(it + "\n") }
            }
        }.apply { isDaemon = true; start() }
        fun waitFor(message: String) {
            val deadline = System.nanoTime() + 25_000_000_000L
            while (System.nanoTime() < deadline) {
                val log = if (transcript.exists()) transcript.readText() else ""
                check(!log.contains("SCRIPT ERROR")) { log }
                if (log.contains(message)) return
                if (!process.isAlive) {
                    logger.join(1000)
                    val last = transcript.readText()
                    check(last.contains(message) && !last.contains("SCRIPT ERROR")) { last }
                    return
                }
                Thread.sleep(50)
            }
            error("Godot did not reach $message: " + transcript.takeIf { it.exists() }?.readText())
        }
        try {
            waitFor("DIRECTOR_CALENDAR_READY")
            val pairing = """{"bridge_version":1,"transport":"wifi_direct","host":"127.0.0.1","port":47651,"token":"calendar-loopback-123"}"""
            val outputs = File(directory,"retained")
            val lease = DirectorPendingLease(File(directory,"lease.json"))
            val states = mutableListOf<String>()
            val settings = DirectorH3WireRequest.Settings(256,256,56,24)
            DirectorBridgeSession { states.add(it) }.use { session ->
                session.setPairing(pairing)
                session.onGroupOwner("127.0.0.1")
                assertEquals("connected", states.last())
                session.sendSettings(256,256,56,24.0)
                val continuation = DirectorQueueContinuation()
                fun next(followingReceipt: Boolean = false): JSONObject {
                    val deadline = System.nanoTime() + 15_000_000_000L
                    while (System.nanoTime() < deadline) {
                        DirectorQueuePreflight.accept(session.pull(),lease)?.let {
                            continuation.requestReceived()
                            return it
                        }
                        if (followingReceipt) {
                            check(continuation.waitAfterEmpty()) { "Production calendar handoff grace exhausted" }
                            Thread.sleep(DirectorQueueContinuation.POLL_MS)
                        } else Thread.sleep(50)
                    }
                    error("Tablet did not advance its real calendar: " + transcript.readText())
                }
                var previousFrame: ByteArray? = null
                for (index in 0..1) {
                    val shot = next(followingReceipt = index > 0).getJSONObject("payload")
                    assertEquals("shot_000" + (index+1), shot.getString("shot_id"))
                    assertEquals(1,shot.getInt("revision"))
                    assertNotNull(lease.load())
                    val descriptor = shot.getJSONObject("scene_package")
                    val cache = File(directory,"downloads")
                    val media = session.downloadQueuedMedia(shot, cache)
                    val ledger = File(cache, "scene-packages/" + shot.getString("project_id") + "/" +
                        shot.getString("shot_id") + "/r1/package.json")
                    assertEquals(descriptor.getString("sha256"), DirectorMediaTransfer.hash(ledger))
                    val authoring = JSONObject(ledger.readText()).getJSONObject("authored_shot")
                    val originalActor = authoring.getJSONObject("start").getJSONArray("items").getJSONObject(0)
                    val secondary = originalActor.getJSONObject("photo_views").getString("face")
                    assertTrue(media.getValue(secondary).isFile)
                    val prepared = DirectorH3WireRequest.prepareLive(shot, media, settings,
                        File(directory,"native-output.nmv1").absolutePath)
                    val prompt = prepared.wire.getString("prompt")
                    assertTrue(prompt.contains("Two-shot calendar fixture"))
                    assertEquals(2,prepared.wire.getJSONArray("director_identities").length())
                    assertEquals(listOf("environment", "prop"),prepared.studioReferences.map { it.role })
                    assertArrayEquals(media.getValue(authoring.getJSONObject("start").getString("background")).readBytes(),
                        Base64.getDecoder().decode(prepared.studioReferences[0].image))
                    val prop = authoring.getJSONObject("start").getJSONArray("items").getJSONObject(2)
                    assertArrayEquals(media.getValue(prop.getString("reference")).readBytes(),
                        Base64.getDecoder().decode(prepared.studioReferences[1].image))
                    assertTrue(prepared.guidanceWarnings.any { it.contains("S1 face view") && it.contains("guide/text only") })
                    assertTrue(prepared.guidanceWarnings.any { it.contains("left view of the same object") && it.contains("guide/text only") })
                    assertTrue(media.getValue(prop.getJSONObject("photo_views").getString("left")).isFile)
                    assertTrue(prompt.contains("Authored visual continuity"))
                    assertTrue(prompt.contains("S1 moves"))
                    if (index == 0) assertTrue(prompt.contains("move the camera smoothly"))
                    assertEquals(if (index == 0) 1 else 0, prepared.wire.getJSONArray("timed_guides").length())
                    if (index == 0) {
                        assertTrue(prompt.contains("Ready to begin."))
                        assertTrue(prompt.contains("Track left"))
                        assertEquals(27,prepared.wire.getJSONArray("timed_guides").getJSONObject(0).getInt("frame"))
                    } else {
                        assertTrue(prompt.contains("Revised: continue past the chair"))
                        assertTrue(prompt.contains("Keep going."))
                        assertArrayEquals(requireNotNull(previousFrame),Base64.getDecoder().decode(prepared.wire.getString("image")))
                    }
                    val actor = shot.getJSONObject("references").getJSONArray("characters").getJSONObject(index)
                    val returned = requireNotNull(media[actor.getString("reference")])
                    val returnedBytes = returned.readBytes()
                    previousFrame = returnedBytes
                    assertFalse(returnedBytes.contentEquals(Base64.getDecoder().decode(prepared.wire.getString("end_image"))))
                    val result = JSONObject().put("type","SHOT_COMPLETE").put("version",1)
                        .put("project_id",shot.getString("project_id")).put("shot_id",shot.getString("shot_id"))
                        .put("revision",1).put("clip_uri","phone://calendar/" + shot.getString("shot_id"))
                        .put("ending_frames",JSONArray().put("end.png"))
                    session.sendRenderStatus(shot.getString("project_id"),"rendering",shot.getString("shot_id"),50,1)
                    assertEquals("RECEIVED",session.submitRenderedShot(result,listOf(returned),fixture,outputs).getString("type"))
                    lease.clear(shot)
                    assertNull(lease.load())
                    continuation.receiptCommitted()
                }
                val assembly = next(followingReceipt = true)
                assertEquals("PROJECT_ASSEMBLE",assembly.getJSONObject("payload").getString("type"))
                val final = session.finishAssembly(assembly,session.workerClient()) { request, _ ->
                    val parts = DirectorMediaTransfer.assemblyParts(outputs,request)
                    assertEquals(listOf(false,true),parts.map { it.continuous })
                    assertEquals(listOf(55,56),DirectorMediaTransfer.spans(parts,listOf(56,56),24).map { it.frames })
                    // The actual Android MediaCodec/MediaMuxer requires a device.
                    // Generate a real fixture film with ffmpeg to exercise the
                    // live completion handshake, not certify Android encoding.
                    val film = File(directory,"calendar.mp4")
                    val ff = ProcessBuilder("ffmpeg","-v","error","-y","-i",parts[0].file.absolutePath,
                        "-i",parts[1].file.absolutePath,"-filter_complex",
                        "[0:v]trim=end_frame=55,setpts=PTS-STARTPTS[a];[1:v]setpts=PTS-STARTPTS[b];[a][b]concat=n=2:v=1:a=0[v]",
                        "-map","[v]","-c:v","mpeg4",film.absolutePath).redirectErrorStream(true).start()
                    val report = ff.inputStream.bufferedReader().readText()
                    assertEquals(report,0,ff.waitFor())
                    film
                }
                waitFor("DIRECTOR_CALENDAR_COMPLETE " + DirectorMediaTransfer.hash(final))
                assertTrue(final.length() > 0)
            }
            assertEquals(0,process.waitFor())
        } finally {
            process.destroyForcibly().waitFor()
            logger.join(1000)
            directory.deleteRecursively()
        }
    }

}
