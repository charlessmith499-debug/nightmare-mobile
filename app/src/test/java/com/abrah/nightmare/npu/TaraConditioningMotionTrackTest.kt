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

    @Test fun alignedGuideKeepsFramingOfTheActualOutputCanvas() {
        assertEquals(736f to 480f, TaraParts.guideSpan(736, 480, 736, 480))
        val (width, height) = TaraParts.guideSpan(1920, 1080, 736, 480)
        assertEquals(1920f, width, 0.001f)
        assertEquals(1920f * 480 / 736, height, 0.001f)
        assertTrue(height >= 1080f)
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

    @Test fun publishedDmdUsesEightSimpleSigmaIntervalsAtH3Shift() {
        val expected = listOf(1.0, 84.0 / 85, 36.0 / 37, 20.0 / 21, 12.0 / 13,
            36.0 / 41, 4.0 / 5, 12.0 / 19, 0.0)
        assertEquals(expected.size, TaraSampling.dmdSigmas.size)
        expected.zip(TaraSampling.dmdSigmas).forEach { (want, actual) ->
            assertEquals(want, actual, 1e-9)
        }
    }

    @Test fun guideTracksKeepTheirPictureOrderWhenDancersCross() {
        fun box(center: Float) = TaraSubjects.Box(center - 0.05f, 0.15f, center + 0.05f, 0.80f)
        val track = TaraSubjects()
        track.sample(0, listOf(box(0.76f), box(0.24f)))
        track.sample(6, listOf(box(0.40f), box(0.60f)))
        track.sample(12, listOf(box(0.44f), box(0.56f)))
        val placed = requireNotNull(track.section(TaraParts.Section(0, 13, 22)))
        assertEquals(3, track.anchoredSamples)
        assertEquals(22 * 8, placed.size)
        assertEquals(0.51f, placed[12 * 8], 0.001f)
        assertEquals(0.39f, placed[12 * 8 + 4], 0.001f)
        assertEquals(0.27f, placed[3 * 8], 0.001f)
        assertEquals(placed.subList(12 * 8, 13 * 8), placed.takeLast(8))
    }

    @Test fun uncertainOrDiscontinuousTracksDoNotPlaceEitherDancer() {
        val first = TaraSubjects.Box(0.13f, 0.15f, 0.35f, 0.8f)
        val second = TaraSubjects.Box(0.65f, 0.15f, 0.87f, 0.8f)
        val track = TaraSubjects()
        track.sample(0, listOf(first, second))
        track.sample(6, listOf(first))
        track.sample(24, listOf(second, first))
        val placed = requireNotNull(track.section(TaraParts.Section(0, 25, 39)))
        assertTrue(placed.take(8).any { it > 0f })
        assertTrue(placed.drop(8).all { it == 0f })
        assertNull(track.section(TaraParts.Section(6, 19, 22)))
    }

    @Test fun explicitDmdSelectionRemovesBothKnownNamesOfTheFourStepAdapter() {
        val dmd = "/models/_loras/${TaraSampling.DMD}" to 1.0
        val motion = "/models/_loras/minimax_h3_motion_transfer_tara_v1.0_ref2va.safetensors" to 1.0
        val selected = listOf(dmd, motion,
            "/models/_loras/minimax_h3_ref2v_turbo_4step_v0.1_comfyui_bf16.safetensors" to 1.0,
            "/models/_loras/ref2v_turbo4.safetensors" to 1.0)
        assertTrue(TaraSampling.usesDmd(selected))
        assertFalse(TaraSampling.usesDmd(listOf(motion, dmd.first to 0.0)))
        assertFalse(TaraSampling.usesDmd(listOf(motion)))
        assertEquals(listOf(dmd, motion), TaraSampling.withoutStockTurbo(selected, "ref2v_turbo4.safetensors"))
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
