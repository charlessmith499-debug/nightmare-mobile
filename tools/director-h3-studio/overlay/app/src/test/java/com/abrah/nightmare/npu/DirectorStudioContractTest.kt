package com.abrah.nightmare.npu

import com.abrah.nightmare.canvas.DirectorH3WireRequest
import com.abrah.nightmare.canvas.DirectorRenderHeartbeat
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DirectorStudioContractTest {
    private fun wire() = JSONObject().put("frames",56).put("image","opening")
        .put("end_image","ending").put("timed_guides",JSONArray().put(JSONObject().put("frame",25).put("image","middle")))

    @Test fun distinctIdentityAndTimedPosesInExactOrder() {
        val photos=JSONArray().put(JSONObject().put("subject",1).put("image","a"))
            .put(JSONObject().put("subject",3).put("image","c"))
        val p=DirectorStudioContract.plan(wire().put("director_identities",photos))
        assertEquals(listOf(1,3),p.references.map { it.subject })
        assertEquals(listOf("a","c"),p.references.map { it.image })
        assertEquals(listOf(25,55),p.guides.map { it.frame })
        assertEquals(listOf("middle","ending"),p.guides.map { it.image })
        assertFalse(p.compositionOnly)
    }

    @Test fun noIdentityUsesExplicitCompositionReference() {
        val p=DirectorStudioContract.plan(wire())
        assertTrue(p.compositionOnly)
        assertNull(p.references.single().subject)
        assertEquals("opening",p.references.single().image)
        assertEquals(55,p.guides.last().frame)
    }

    @Test fun contextPicturesFollowPrimariesAndNeverConsumeTimedGuidePositions() {
        val photos=JSONArray().put(JSONObject().put("subject",1).put("image","person1"))
            .put(JSONObject().put("subject",3).put("image","person3"))
        val extra=listOf(DirectorH3WireRequest.StudioReference("prop","O1 (candle)","prop"),
            DirectorH3WireRequest.StudioReference("environment","setting at frame 0","park"))
        val plan=DirectorStudioContract.plan(wire().put("director_identities",photos),extra)
        assertEquals(listOf(1,3,null,null),plan.references.map { it.subject })
        assertEquals(listOf("person1","person3","prop","park"),plan.references.map { it.image })
        assertEquals(listOf(25,55),plan.guides.map { it.frame })
        val original="retention_analysis:\nKeep faces\n\ndetailed_description:\nTurn\n\nnon_diegetic_music:\nTango"
        val prompt=DirectorStudioContract.prompt(original,plan)
        assertTrue(prompt.contains("Picture 3 is an object appearance reference for O1 (candle)"))
        assertTrue(prompt.contains("Picture 4 is an environment reference"))
        assertTrue(prompt.indexOf("Picture 4") < prompt.indexOf("detailed_description:"))
        assertTrue(prompt.endsWith("non_diegetic_music:\nTango"))
        assertThrows(IllegalArgumentException::class.java) {
            DirectorStudioContract.plan(wire().put("director_identities",photos),
                extra + DirectorH3WireRequest.StudioReference("actor_view","S1 face view","face"))
        }
        val noIdentity=DirectorStudioContract.plan(wire(),extra)
        assertEquals(listOf("composition","prop","environment"),noIdentity.references.map { it.role })
        assertTrue(DirectorStudioContract.prompt(original,noIdentity).contains("Picture 1 is only a composition/pose reference"))
    }

    @Test fun rejectsDuplicateOrOutOfOrderTimingsAndIdentity() {
        for(frame in listOf(0,55,56)) {
            val p=wire().put("timed_guides",JSONArray().put(JSONObject().put("frame",frame).put("image","bad")))
            assertThrows(IllegalArgumentException::class.java) { DirectorStudioContract.plan(p) }
        }
        val photos=JSONArray().put(JSONObject().put("subject",3).put("image","a"))
            .put(JSONObject().put("subject",1).put("image","b"))
        assertThrows(IllegalArgumentException::class.java) { DirectorStudioContract.plan(wire().put("director_identities",photos)) }
    }
    @Test fun rejectsOverBudgetIdentityRosterAndEmptyAssets() {
        val five = JSONArray()
        for (subject in 1..5) five.put(JSONObject().put("subject",subject).put("image","photo$subject"))
        assertThrows(IllegalArgumentException::class.java) {
            DirectorStudioContract.plan(wire().put("director_identities",five))
        }
        val emptyIdentity = JSONArray().put(JSONObject().put("subject",1).put("image",""))
        assertThrows(IllegalArgumentException::class.java) {
            DirectorStudioContract.plan(wire().put("director_identities",emptyIdentity))
        }
        assertThrows(IllegalArgumentException::class.java) {
            DirectorStudioContract.plan(wire().put("end_image",""))
        }
    }

    @Test fun rejectsTooManyInteriorGuidesAndNonIncreasingTimeline() {
        val three = JSONArray()
        for (frame in listOf(10,20,30)) {
            three.put(JSONObject().put("frame",frame).put("image","pose$frame"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            DirectorStudioContract.plan(wire().put("timed_guides",three))
        }
        val reversed = JSONArray()
            .put(JSONObject().put("frame",30).put("image","later"))
            .put(JSONObject().put("frame",20).put("image","earlier"))
        assertThrows(IllegalArgumentException::class.java) {
            DirectorStudioContract.plan(wire().put("timed_guides",reversed))
        }
        val duplicate = JSONArray()
            .put(JSONObject().put("frame",20).put("image","first"))
            .put(JSONObject().put("frame",20).put("image","second"))
        assertThrows(IllegalArgumentException::class.java) {
            DirectorStudioContract.plan(wire().put("timed_guides",duplicate))
        }
    }

}


// Production Android adapter test, using real bitmap scaling/guide packing
// rather than replacing the native-bound Ops.AvReference records with mocks.
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
// Match the signed source's targetSdk 35 (minSdk 31) and use its merged
// resources, as the existing native-graphics Robolectric tests do.
@org.robolectric.annotation.Config(sdk = [35])
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class H3DirectorStudioPixelsTest {
    private fun png(rgb: Int): String {
        val bitmap=android.graphics.Bitmap.createBitmap(256,256,android.graphics.Bitmap.Config.ARGB_8888)
        val out=java.io.ByteArrayOutputStream()
        try {
            bitmap.eraseColor(rgb or 0xff000000.toInt())
            check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out))
        } finally {
            bitmap.recycle()
        }
        return java.util.Base64.getEncoder().encodeToString(out.toByteArray())
    }

    @Test fun verifiedAbi114And115ReceiveRoleSeparatedRgbAndExactGuideOffsets() {
        val red=png(0xff0000);val green=png(0x00ff00);val blue=png(0x0000ff)
        val yellow=png(0xffff00);val magenta=png(0xff00ff);val cyan=png(0x00ffff)
        val identities=JSONArray().put(JSONObject().put("subject",1).put("image",red))
            .put(JSONObject().put("subject",2).put("image",green))
        val wire=JSONObject().put("frames",56).put("fps",24).put("width",256).put("height",256)
            .put("prompt","retention_analysis:\nKeep identities\n\ndetailed_description:\nPose")
            .put("image",red).put("end_image",cyan).put("director_identities",identities)
            .put("timed_guides",JSONArray().put(JSONObject().put("frame",25).put("image",magenta)))
        val snapshot=JSONObject().put("shot",JSONObject().put("transition","cut"))
        val extras=listOf(DirectorH3WireRequest.StudioReference("prop","O1",blue),
            DirectorH3WireRequest.StudioReference("environment","setting",yellow))
        val prepared=DirectorH3WireRequest.PreparedLiveShot("p","shot_0001",1,snapshot,emptyMap(),wire,extras)
        for (abi in listOf(114,115)) {
            val studio=DirectorStudioShot(prepared,DirectorRenderHeartbeat(),abi)
            studio.validate(256,256,56,24)
            val nativeBound=studio.guidePlan(256,256).request(studio.references(256,256),1,emptyList())
            assertEquals(listOf(-1000,-1000,-1000,-1000,25,55),nativeBound.map { it.frameIndex })
            assertEquals(2,studio.identityCount)
            assertArrayEquals(java.util.Base64.getDecoder().decode(red),studio.openingForRender())
            for ((reference,expected) in nativeBound.zip(listOf(0xff0000,0x00ff00,0x0000ff,0xffff00,0xff00ff,0x00ffff))) {
                assertEquals(reference.width*reference.height*3,reference.rgb.size)
                val offset=((reference.height/2)*reference.width+reference.width/2)*3
                val actual=((reference.rgb[offset].toInt() and 255) shl 16) or
                    ((reference.rgb[offset+1].toInt() and 255) shl 8) or (reference.rgb[offset+2].toInt() and 255)
                assertEquals(expected,actual)
            }
            assertTrue(studio.prompt().contains("Picture 3 is an object appearance reference"))
            val changed=DirectorStudioShot(prepared.copy(studioReferences=listOf(extras[0].copy(image=cyan),extras[1])),
                DirectorRenderHeartbeat(),abi)
            assertNotEquals(studio.address,changed.address)
        }
    }
}
