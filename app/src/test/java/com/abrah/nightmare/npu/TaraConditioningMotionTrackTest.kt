package com.abrah.nightmare.npu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TaraConditioningMotionTrackTest {
    @Test fun plainPromptGetsTwoOrderedIndependentIdentityAssignments() {
        val prompt = TaraPrompt.build("A tango in the ballroom.", 22, 24)
        assertTrue(prompt.startsWith("motion_transfer:"))
        val first = prompt.indexOf("<Subject 1> is the person shown in <Picture 1>.")
        val second = prompt.indexOf("<Subject 2> is the person shown in <Picture 2>.")
        assertTrue(first >= 0 && second > first)
        assertTrue("<Video 1>" in prompt)
        assertTrue("A tango in the ballroom." in prompt)
        assertTrue("The target video lasts 0.92 seconds." in prompt)
    }

    @Test fun explicitAssignmentsSurviveSectionFormattingAndAreNotReplaced() {
        val authored = "motion_transfer:\nsubject_definitions:\nThe follower from <Picture 2> is <Subject 1>."
        assertEquals(authored, TaraPrompt.build(authored, 22, 24))
        assertEquals(authored, TaraPrompt.build(authored, 5, 24))
    }

    @Test fun multilineRequestKeepsTheUnindentedMotionAdapterHeader() {
        val prompt = TaraPrompt.build("Use the ballroom.\nKeep the camera steady.", 5, 24)
        assertTrue(prompt.startsWith("motion_transfer:\n"))
        assertTrue("Use the ballroom.\nKeep the camera steady." in prompt)
    }

    @Test fun smokeTestUsesExactlyOneLegalFiveFrameSection() {
        assertEquals(listOf(TaraParts.Section(0, 5, 5)), TaraParts.forSmoke(168))
    }

    @Test fun everyMobileOptionCombinationHasItsOwnCheckpointKey() {
        val enabled = listOf(false, true)
        val keys = enabled.flatMap { decoder ->
            enabled.flatMap { audio ->
                enabled.map { attention -> TaraRenderOptions(decoder, audio, attention).checkpointSuffix() }
            }
        }
        assertEquals(8, keys.toSet().size)
        assertEquals("", TaraRenderOptions().checkpointSuffix())
    }
}
