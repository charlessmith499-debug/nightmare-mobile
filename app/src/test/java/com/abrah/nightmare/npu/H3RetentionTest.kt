package com.abrah.nightmare.npu

import org.junit.Assert.*
import org.junit.Test

class H3RetentionTest {
    private val guide = "Picture 1: S1 identity. Picture 2: S2 identity. Picture 3: pose only."

    @Test fun unstructuredPromptDoesNotAccumulateReferenceMappings() {
        val input = "S1 removes S2's baseball cap."
        val once = H3Retention.merge(input, guide, true)
        assertEquals(once, H3Retention.merge(once, guide, true))
        assertTrue(once.contains(input))
    }

    @Test fun structuredPromptPreservesActionsAndSoundtrack() {
        val input = "retention_analysis:\nPreserve S2's hairstyle.\ndetailed_description:\nS1 removes S2's baseball cap.\nnon_diegetic_music:\nContinue the original soundtrack."
        val once = H3Retention.merge(input, guide, true)
        assertEquals(once, H3Retention.merge(once, guide, true))
        assertTrue(once.contains("Preserve S2's hairstyle."))
        assertTrue(once.contains("detailed_description:\nS1 removes S2's baseball cap."))
        assertTrue(once.contains("non_diegetic_music:\nContinue the original soundtrack."))
        assertTrue(once.contains("do not repeat a completed action or reintroduce a removed item"))
        assertTrue(once.contains("honor requested tighter compositions"))
    }

    @Test fun sceneRetentionPreservesHistoricalLightingAndDynamicWeather() {
        val input = "retention_analysis:\nVictorian gas streetlamps with warm flames. Continuous snowfall.\ndetailed_description:\n[Shot 1] Camera tracks the dancers.\nnon_diegetic_music:\nContinue tango."
        val out = H3Retention.merge(input, guide, true)
        assertTrue(out.contains("Victorian gas streetlamps with warm flames. Continuous snowfall."))
        assertTrue(out.contains("do not substitute a generic modern equivalent"))
        assertTrue(out.contains("allow parallax, moving weather and intentional camera changes"))
        assertTrue(out.contains("Honor explicit scene or lighting changes in the current shot"))
        assertTrue(out.endsWith("non_diegetic_music:\nContinue tango."))
        assertEquals(out, H3Retention.merge(out, guide, true))
    }

    @Test fun singleSubjectRetainsIdentityAndIntentionalChanges() {
        val input = "A cyclist removes a helmet and rides onward."
        val out = H3Retention.merge(input, "Picture 1: identity.", false)
        assertTrue(out.contains(input))
        assertTrue(out.contains("Keep each referenced subject's distinguishing features"))
        assertTrue(out.contains("do not repeat a completed action or reintroduce a removed item"))
        assertFalse(out.contains("S1 and S2"))
        assertEquals(out, H3Retention.merge(out, "Picture 1: identity.", false))
    }

    @Test fun additionalRequestedSubjectsAndSceneChangesRemainAllowed() {
        val input = "Two recurring characters meet a third person in a futuristic station."
        val out = H3Retention.merge(input, guide, true)
        assertTrue(out.contains(input))
        assertTrue(out.contains("Additional subjects are allowed only when requested by the user"))
        assertTrue(out.contains("Honor explicit scene or lighting changes in the current shot"))
    }

    @Test fun singleCharacterDoesNotReceiveTwoCharacterInstructions() {
        val result = H3Retention.merge("One person walks.", "Picture 1: identity.", false)
        assertFalse(result.contains("S1 and S2"))
    }
}
