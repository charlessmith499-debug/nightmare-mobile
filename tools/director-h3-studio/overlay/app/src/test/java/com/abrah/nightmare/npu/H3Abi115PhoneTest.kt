package com.abrah.nightmare.npu

import com.abrah.nightmare.canvas.DirectorH3WireRequest
import com.abrah.nightmare.canvas.DirectorMediaTransfer
import com.abrah.nightmare.canvas.DirectorRenderHeartbeat
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class H3Abi115PhoneTest {
    private val pair = "a".repeat(64)
    private fun result(shot: String, revision: Int = 1) = JSONObject()
        .put("type","SHOT_COMPLETE").put("version",1).put("project_id","movie")
        .put("shot_id",shot).put("revision",revision).put("clip_uri","phone://$shot/r$revision")
        .put("ending_frames",JSONArray().put("end.png"))
    private fun shot(ending: File, guide: Int = 25, transition: String = "continuous"): DirectorH3WireRequest.PreparedLiveShot {
        val snapshot = JSONObject().put("depends_on",if (transition == "continuous") "shot_0001" else "")
            .put("shot",JSONObject().put("transition",transition))
            .put("previous_ending_frames",JSONArray().put("prior"))
        val wire = JSONObject().put("frames",56).put("width",640).put("height",384).put("fps",24)
            .put("image","b3Blbg==").put("end_image","ending")
            .put("timed_guides",JSONArray().put(JSONObject().put("frame",guide).put("image","middle")))
        return DirectorH3WireRequest.PreparedLiveShot("movie","shot_0002",1,snapshot,mapOf("prior" to ending),wire)
    }
    @Test fun verifiedPredecessorFeedsActualRequestAndLocalAssembly() {
        val root = kotlin.io.path.createTempDirectory("abi115-phone").toFile()
        try {
            val frame = File(root,"frame.png").apply { writeBytes(ByteArray(64) { 1 }) }
            val clip = File(root,"clip.mp4").apply { writeBytes(ByteArray(64) { 2 }) }
            val tail = File(root,"source.nmh3").apply { writeBytes(ByteArray(64) { 3 }) }
            val old = DirectorMediaTransfer.retain(root,result("shot_0001"),listOf(frame),clip,
                DirectorMediaTransfer.NativeTail(tail,pair,640,384,56,24,0))
            val request = shot(frame)
            // New worker after restart resolves the exact authenticated PNG.
            val prior = requireNotNull(DirectorMediaTransfer.priorTail(root,request,pair))
            val scoped = DirectorStudioShot(request,DirectorRenderHeartbeat(),115,pair,prior)
            assertEquals(5, scoped.overlap)
            assertNull(scoped.openingForRender())
            val body = JSONObject()
            try {
                scoped.appendCheckpoint(body,File(root,"raw.nmv").path,null)
                assertEquals(5,body.getInt("continue_frames"))
                val retained = File(root,body.getString("continue_latents"))
                assertArrayEquals(tail.readBytes(),retained.readBytes())
                val checkpoint = File(root,body.getString("keep_latents")).apply { writeBytes(ByteArray(64) { 4 }) }
                assertThrows(IllegalStateException::class.java) { scoped.confirmCheckpoint(JSONObject()) }
                scoped.confirmCheckpoint(JSONObject().put("kept_latents",checkpoint.name))
                val nextClip = File(root,"next.mp4").apply { writeBytes(ByteArray(64) { 5 }) }
                val next = DirectorMediaTransfer.retain(root,result("shot_0002"),listOf(frame),nextClip,scoped.nativeTail())
                val assembly = JSONObject().put("type","PROJECT_ASSEMBLE").put("version",1).put("project_id","movie")
                    .put("clips",JSONArray().put(JSONObject(old.result.toString()).put("transition","cut").put("sha256",DirectorMediaTransfer.hash(old.clip)))
                        .put(JSONObject(next.result.toString()).put("transition","continuous").put("sha256",DirectorMediaTransfer.hash(next.clip))))
                val parts = DirectorMediaTransfer.assemblyParts(root,assembly)
                assertEquals(listOf(0,5),parts.map { it.leadingOverlap })
                val spans = DirectorMediaTransfer.spans(parts,listOf(56,56),24)
                assertEquals(listOf(51,56),spans.map { it.frames })
                assertEquals(107L * 1000000 / 24,spans.last().endUs)
                assertFalse(next.result.has("native_tail"))
            } finally { scoped.cleanCheckpoint() }
            assertFalse(File(root,body.getString("keep_latents")).exists())
            assertFalse(File(root,body.getString("continue_latents")).exists())
            // Legacy ABI114 must not attach any native checkpoint fields.
            val legacy = DirectorStudioShot(request,DirectorRenderHeartbeat(),114,pair,prior)
            val legacyBody = JSONObject()
            legacy.appendCheckpoint(legacyBody,File(root,"legacy.nmv").path,legacy.openingForRender())
            assertEquals(0,legacyBody.length())
            assertNotNull(legacy.openingForRender())
            // Hard cut, early authored guide, or incompatible native pair use the RGB opening.
            for (fallback in listOf(
                DirectorStudioShot(shot(frame,guide=3),DirectorRenderHeartbeat(),115,pair,prior),
                DirectorStudioShot(shot(frame,transition="cut"),DirectorRenderHeartbeat(),115,pair,prior),
                DirectorStudioShot(request,DirectorRenderHeartbeat(),115,"b".repeat(64),prior))) {
                assertEquals(0,fallback.overlap)
                assertNotNull(fallback.openingForRender())
            }
            // Corrupt latent bytes never invalidate the completed clip or feed the sampler.
            requireNotNull(old.tail).file.appendText("corrupt")
            assertNull(DirectorMediaTransfer.priorTail(root,request,pair))
            assertEquals(old.clip,DirectorMediaTransfer.savedOutput(root,result("shot_0001"))?.clip)
        } finally { root.deleteRecursively() }
    }
}
