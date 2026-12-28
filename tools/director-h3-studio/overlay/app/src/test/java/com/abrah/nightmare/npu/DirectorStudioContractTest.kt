package com.abrah.nightmare.npu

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
