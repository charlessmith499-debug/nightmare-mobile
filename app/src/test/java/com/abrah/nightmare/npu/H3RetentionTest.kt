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
        assertTrue(once.contains("unless the shot explicitly specifies a close-up"))
    }

    @Test fun singleCharacterDoesNotReceiveTwoCharacterInstructions() {
        val result = H3Retention.merge("One person walks.", "Picture 1: identity.", false)
        assertFalse(result.contains("S1 and S2"))
    }
}
