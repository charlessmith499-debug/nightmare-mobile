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
}
