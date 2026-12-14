package com.abrah.nightmare.npu

import org.junit.Assert.*
import org.junit.Test

class H3AudioPromptTest {
    @Test fun replacesNoSoundtrackDefaultWithoutLosingChoreography() {
        val raw = "subject_definitions:\nS1 and S2\nretention_analysis:\nPicture 1: S1\nPicture 2: S2\ndetailed_description:\n[Shot 1] Tango pivot\nnon_diegetic_music:\nN/A - no score, no soundtrack."
        val result = H3AudioPrompt.apply(raw)
        assertTrue(result.contains("Picture 1: S1"))
        assertTrue(result.contains("Picture 2: S2"))
        assertTrue(result.contains("[Shot 1] Tango pivot"))
        assertTrue(result.contains("Audio 1 is the supplied soundtrack segment"))
        assertFalse(result.contains("N/A - no score"))
        assertEquals(result, H3AudioPrompt.apply(result))
    }

    @Test fun audioOnlyPromptDoesNotClaimNoReferences() {
        val raw = "retention_analysis:\nN/A - no reference images, video or audio are supplied; everything is generated.\ndetailed_description:\n[Shot 1] Dance"
        val result = H3AudioPrompt.apply(raw)
        assertFalse(result.contains("no reference images"))
        assertTrue(result.contains("Audio 1: follow"))
        assertTrue(result.contains("[Shot 1] Dance"))
    }

    @Test fun customSoundtrackAndRetentionSurviveAudioConditioning() {
        val raw = """
            subject_definitions:
            S1 and S2
            retention_analysis:
            N/A - no reference images, video or audio are supplied; everything is generated.
            The hat stays on the ground after the toss.
            Full body except the final kiss.
            detailed_description:
            [Shot 1] Kiss during the supported dip. Begin the zoom when lips meet.
            non_diegetic_music:
            N/A - no score, no soundtrack, no musical arrangement at any point.
            Use the original Argentine tango soundtrack exclusively.
            Align the final kiss with the musical phrase.
            Never restart the soundtrack between shots.
        """.trimIndent()
        val result = H3AudioPrompt.apply(raw)
        assertTrue(result.contains("The hat stays on the ground after the toss."))
        assertTrue(result.contains("Full body except the final kiss."))
        assertTrue(result.contains("Begin the zoom when lips meet."))
        assertTrue(result.contains("Use the original Argentine tango soundtrack exclusively."))
        assertTrue(result.contains("Align the final kiss with the musical phrase."))
        assertTrue(result.contains("Never restart the soundtrack between shots."))
        assertFalse(result.contains("N/A - no score"))
        assertFalse(result.contains("N/A - no reference images"))
        assertEquals(result, H3AudioPrompt.apply(result))
    }
}
