package com.abrah.nightmare.npu

import org.junit.Assert.*
import org.junit.Test

class H3FollowPersonTest {
    @Test fun guidanceStaysInVisualSectionAndPreservesAudio() {
        val prompt = "detailed_description:\n[Shot 1] He removes her hat.\noverall_soundscape:\nSnow.\nnon_diegetic_music:\nTango."
        val out = H3FollowPerson.guide(prompt, true)
        assertTrue(out.contains("Both principal people (S1 and S2)"))
        assertTrue(out.indexOf("Camera framing priority:") < out.indexOf("[Shot 1]"))
        assertTrue(out.endsWith("overall_soundscape:\nSnow.\nnon_diegetic_music:\nTango."))
        assertEquals(out, H3FollowPerson.guide(out, true))
    }
    @Test fun singleSubjectAndOfficialPrompt() {
        val out = H3FollowPerson.guide("integrated_multimodal_description: A dancer.\noverall_soundscape: wind", false)
        assertTrue(out.contains("All principal people"))
        assertTrue(out.endsWith("A dancer.\noverall_soundscape: wind"))
    }
    @Test fun togglePrecedesSmoothMotion() {
        val names = H3Node.widgets.map { it.name }
        assertEquals(names.indexOf(WanVideoNode.SMOOTH) - 1, names.indexOf(WanFun.FOLLOW))
        assertEquals(1, names.count { it == WanFun.FOLLOW })
    }
    @Test fun directedCameraDoesNotDisableRetentionOrForceFixedView() {
        val shot = "detailed_description:\n[Shot 1] Camera orbits both dancers.\noverall_soundscape: snow"
        val guided = H3FollowPerson.guide(shot,true)
        assertTrue(guided.contains("Honor deliberate shot-specific camera direction"))
        assertFalse(guided.contains("Never orbit"))
        assertEquals(H3FollowPerson.Framing.FULL_BODY,H3FollowPerson.framing(guided))
        assertTrue(H3FollowPerson.preserveComposition(guided))
    }

    @Test fun shotFramingRespectsIntentAndNotGlobalGuidance() {
        fun shot(action: String) = H3FollowPerson.guide("detailed_description:\n[Shot 1] " + action + "\nnon_diegetic_music: tango", true)
        assertEquals(H3FollowPerson.Framing.FULL_BODY,H3FollowPerson.framing(shot("They dance. Never zoom in.")))
        assertEquals(H3FollowPerson.Framing.FULL_BODY,H3FollowPerson.framing(shot("Camera tracks the pair.")))
        assertEquals(H3FollowPerson.Framing.CLOSE_UP,H3FollowPerson.framing(shot("The camera zooms in during the kiss.")))
        assertEquals(H3FollowPerson.Framing.FULL_BODY,H3FollowPerson.framing(shot("[Camera framing: full-body] Camera zooms in.")))
        assertEquals(H3FollowPerson.Framing.CLOSE_UP,H3FollowPerson.framing(shot("[Camera framing: close-up] Both faces remain visible.")))
        assertFalse(H3FollowPerson.preserveComposition(shot("They dance.")))
    }
}
