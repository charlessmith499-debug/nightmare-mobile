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

    @Test fun removedPropsDoNotBecomeCameraTargets() {
        val action = "[Shot 1] He removes her hat and throws it down. Camera tracks both dancers."
        val original = "detailed_description:\n" + action + "\nnon_diegetic_music: tango"
        val guided = H3FollowPerson.guide(original, true)
        assertTrue(guided.contains("let it leave the frame while the camera stays with the people"))
        assertTrue(guided.contains("combined bounding area"))
        assertTrue(guided.contains(action))
        assertTrue(guided.endsWith("non_diegetic_music: tango"))
        assertEquals(H3FollowPerson.Framing.FULL_BODY, H3FollowPerson.framing(guided))
        assertTrue(H3FollowPerson.preserveComposition(guided))
        assertEquals(guided, H3FollowPerson.guide(guided, true))
    }

    @Test fun retryReplacesRuleAndRetainsActionAndAudio() {
        val action = "[Shot 1] He removes her hat. Camera tracks the pair."
        val prompt = "detailed_description:\n" + action + "\nnon_diegetic_music: tango"
        val retry = H3FollowPerson.retryGuide(H3FollowPerson.guide(prompt,true),2,3)
        assertTrue(retry.contains("including during their overlap and movement near the edges"))
        assertEquals(1,Regex("Camera framing priority:").findAll(retry).count())
        assertTrue(retry.contains(action))
        assertTrue(retry.endsWith("non_diegetic_music: tango"))
        assertEquals(retry,H3FollowPerson.retryGuide(retry,2,3))
        val close = "detailed_description:\n[Shot 1] Camera zooms in during the kiss."
        assertTrue(H3FollowPerson.retryGuide(close,2,0).contains("both principal faces"))
    }

    @Test fun trackingAllowsCorrectionButDirectedShotsDoNot() {
        fun shot(action: String) = "detailed_description:\n[Shot 1] " + action + "\nnon_diegetic_music: tango"
        assertTrue(H3FollowPerson.allowsRecentering(shot("Camera tracks both dancers.")))
        assertFalse(H3FollowPerson.allowsRecentering(shot("Camera orbits both dancers.")))
        assertFalse(H3FollowPerson.allowsRecentering(shot("Camera tracks both dancers and pans left.")))
        assertFalse(H3FollowPerson.allowsRecentering(shot("Camera stays fixed.")))
        assertFalse(H3FollowPerson.allowsRecentering(shot("Camera zooms in during the kiss.")))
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

    @Test fun fourCompositionModesPreserveIntentAndDirectedTransition() {
        fun shot(action: String) = "detailed_description:\n[Shot 1] " + action + "\nnon_diegetic_music: tango"
        assertEquals(H3FollowPerson.Composition.FULL_BODY,H3FollowPerson.composition(shot("They dance. Never zoom in.")))
        assertEquals(H3FollowPerson.Composition.MEDIUM,H3FollowPerson.composition(shot("Medium shot, waist-up.")))
        assertEquals(H3FollowPerson.Composition.CLOSE_UP,H3FollowPerson.composition(shot("Camera zooms in to heads and shoulders during the kiss.")))
        val extreme = shot("Start full-body. Camera zooms in during the kiss to an extreme close-up.")
        assertEquals(H3FollowPerson.Composition.EXTREME_CLOSE_UP,H3FollowPerson.composition(extreme))
        assertEquals(H3FollowPerson.Framing.CLOSE_UP,H3FollowPerson.framing(extreme))
        assertFalse(H3FollowPerson.allowsRecentering(extreme))
        assertTrue(H3FollowPerson.retryGuide(extreme,0,3).contains("shoulders and limbs may leave"))
        assertFalse(H3FollowPerson.retryGuide(extreme,0,3).contains("Leave extra space"))
        assertEquals(H3FollowPerson.Composition.MEDIUM,H3FollowPerson.composition(shot("[Camera framing: medium] Camera zooms in.")))
        assertEquals(H3FollowPerson.Composition.EXTREME_CLOSE_UP,H3FollowPerson.composition(shot("[Camera framing: extreme close-up] The pair kisses.")))
    }

    @Test fun tightShotGuidanceDoesNotCompeteWithFullBodyRules() {
        val prompt = "detailed_description:\n[Shot 1] [Camera framing: close-up] The pair kisses.\nnon_diegetic_music: tango"
        val out = H3FollowPerson.guide(prompt, true)
        assertTrue(out.contains("natural hair detail"))
        assertTrue(out.contains("partial facial occlusion"))
        assertFalse(out.contains("normally from head to toe"))
        assertFalse(out.contains("generous headroom, footroom"))
        assertEquals(H3FollowPerson.Composition.CLOSE_UP, H3FollowPerson.composition(out))
        assertEquals(out, H3FollowPerson.guide(out, true))
        assertTrue(out.endsWith("non_diegetic_music: tango"))
    }

    @Test fun closeTransitionProtectsOpeningWithoutLockingFinalFraming() {
        val prompt = "detailed_description:\n[Shot 1] Start full-body. Zoom in to faces only. [Camera transition: 70%]"
        val out = H3FollowPerson.guide(prompt, true)
        assertTrue(out.contains("Preserve the requested opening full-body composition"))
        assertTrue(out.contains("shoulders and limbs may leave the frame"))
        assertEquals(.7f, H3FollowPerson.transitionStart(out)!!, .001f)
        assertFalse(H3FollowPerson.allowsRecentering(out))
    }

    @Test fun transitionTimeAloneDoesNotForceFullBodyOpening() {
        val prompt = "detailed_description:\n[Shot 1] Start medium shot. Zoom in to faces only. [Camera transition: 70%]"
        val out = H3FollowPerson.guide(prompt, true)
        assertFalse(out.contains("Preserve the requested opening full-body composition"))
        assertEquals(.7f, H3FollowPerson.transitionStart(out)!!, .001f)
    }

    @Test fun transitionTimingIsLocalAndDoesNotOverrideExplicitFullBody() {
        fun shot(a: String) = "detailed_description:\n[Shot 1] $a\nnon_diegetic_music: tango"
        assertEquals(.7f, H3FollowPerson.transitionStart(shot("Start full-body. Zoom in to faces only. [Camera transition: 70%]"))!!, .001f)
        assertEquals(.5f, H3FollowPerson.transitionStart(shot("Start full-body. Zoom in to a close-up."))!!, .001f)
        assertNull(H3FollowPerson.transitionStart(shot("Close-up from the beginning.")))
        assertNull(H3FollowPerson.transitionStart(shot("[Camera framing: full-body] Zoom in. [Camera transition: 70%]")))
    }

    @Test fun currentShotRegeneratesStaleCameraRule() {
        val prompt = "detailed_description:\nCamera framing priority: Wide full body.\n[Shot 1] [Camera framing: close-up] The couple kisses.\nnon_diegetic_music: tango"
        val out = H3FollowPerson.guide(prompt, true)
        assertFalse(out.contains("Wide full body."))
        assertTrue(out.contains("heads and shoulders"))
        assertTrue(out.endsWith("non_diegetic_music: tango"))
        assertEquals(1, Regex("Camera framing priority:").findAll(out).count())
        assertEquals(out, H3FollowPerson.guide(out, true))
    }

    @Test fun horizontalEvidenceTargetsRetryWithoutChangingDirectedCamera() {
        val tracking = "detailed_description:\n[Shot 1] Camera tracks both dancers.\nnon_diegetic_music: tango"
        assertTrue(H3FollowPerson.retryGuide(tracking, 6, 5, "EDGE_RISK", "LEFT").contains("toward the left"))
        assertTrue(H3FollowPerson.retryGuide(tracking, 6, 0, "NO_EDGE_EVIDENCE").contains("existing horizontal composition"))
        val close = "detailed_description:\n[Shot 1] Camera zooms in to their faces."
        assertFalse(H3FollowPerson.retryGuide(close, 6, 5, "EDGE_RISK", "LEFT").contains("toward the left"))
        val orbit = "detailed_description:\n[Shot 1] Camera orbits both dancers."
        assertFalse(H3FollowPerson.retryGuide(orbit, 6, 5, "EDGE_RISK", "LEFT").contains("toward the left"))
    }
}
