package com.abrah.nightmare.npu

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
        assertTrue("show both together" in prompt)
        assertTrue("<Subject 1> and <Subject 2> perform" in prompt)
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

    @Test fun soundtrackDefaultsToGuideAndMigratesExplicitSilence() {
        assertEquals(TaraAudio.GUIDE, TaraAudio.read(null, false))
        assertEquals(TaraAudio.SILENT, TaraAudio.read(null, true))
        assertEquals(TaraAudio.GUIDE, TaraAudio.read("Original guide", true))
        assertTrue(TaraAudio.GUIDE.skipDecode)
        assertTrue(TaraAudio.SILENT.skipDecode)
        assertFalse(TaraAudio.read("Generated", true).skipDecode)
    }

    @Test fun detailedGuideRetainsMorePixelsWithinBoundedAlignedDimensions() {
        assertEquals(224 to 128, TaraParts.guideSize(736, 480))
        assertEquals(320 to 192, TaraParts.guideSize(736, 480, detailed = true))
        assertEquals(192 to 320, TaraParts.guideSize(480, 736, detailed = true))
        assertEquals(192 to 192, TaraParts.guideSize(384, 384, detailed = true))
    }

    @Test fun motionSampleDistinguishesHeldFramesFromChangedFrames() {
        val file = File.createTempFile("tara-motion-test-", ".nmv")
        try {
            file.writeBytes(ByteArray(20) + ByteArray(24) + ByteArray(12) { 100 })
            val sample = requireNotNull(TaraFrameMotion.measure(file, 2, 2, 3))
            assertEquals(2, sample.pairs)
            assertEquals(1, sample.identicalPairs)
            assertEquals(50.0, sample.meanChange, 1e-9)
            assertEquals(1, requireNotNull(TaraFrameMotion.measure(file, 2, 2, 2)).identicalPairs)
            assertNull(TaraFrameMotion.measure(file, 2, 2, 4))
        } finally {
            file.delete()
        }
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
