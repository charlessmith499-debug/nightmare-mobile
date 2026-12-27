package com.abrah.nightmare.canvas

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.util.Base64

class DirectorMediaTransferTest {
    private val bytes = ByteArray(80011) { (it % 251).toByte() }
    private val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
    private val source = "user://director_assets_v3/reference.png"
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
            val result = JSONObject().put("type","SHOT_COMPLETE").put("version",1).put("project_id","p")
                .put("shot_id","shot_0001").put("revision",2).put("clip_uri","phone://clip")
                .put("ending_frames", JSONArray().put("end.png"))
            val frames = DirectorBridgeClient.connect(pairing).use { client ->
                val shot = client.pull().getJSONObject("payload")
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
                assertThrows(java.io.EOFException::class.java) {
                    DirectorMediaTransfer.sendFrames(result, files, clip) { chunk ->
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
                val descriptors = DirectorMediaTransfer.sendFrames(result, frames, clip) {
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
            }
        } finally {
            process.destroyForcibly().waitFor()
            directory.deleteRecursively()
        }
    }
}
