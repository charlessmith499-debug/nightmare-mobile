package com.abrah.nightmare.npu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.ByteBuffer
import java.nio.ByteOrder

class TaraPartsMotionTrackTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun everySectionStartsOnThePreviousLastFrameAndKeepsTheWholeGuide() {
        for (guideFrames in 5..400) {
            val sections = TaraParts.plan(guideFrames, 39, null)
            assertEquals(0, sections.first().first)
            assertEquals(guideFrames, sections.last().let { it.first + it.visible })
            assertTrue(sections.all { it.rendered in it.visible..39 && (it.rendered - 5) % 17 == 0 })
            sections.zipWithNext().forEach { (previous, next) ->
                assertEquals(previous.first + previous.visible - 1, next.first)
            }
        }
    }

    @Test fun manualPartCountStillLimitsTheGuide() {
        assertEquals(listOf(TaraParts.Section(0, 39, 39), TaraParts.Section(38, 39, 39)),
            TaraParts.plan(300, 39, maxParts = 2))
    }

    @Test fun smallerSectionsKeepTheReportedRunLengthAndTheOriginalPartBoundaries() {
        val limit = TaraParts.renderLimit(56, 11084L shl 20)
        assertEquals(22, limit)
        val sections = TaraParts.plan(168, 56, maxParts = null, renderLimit = limit)
        assertEquals(168, sections.last().let { it.first + it.visible })
        assertTrue(sections.all { it.rendered <= 22 })
        assertTrue(listOf(0, 55, 110, 165).all { boundary -> sections.any { it.first == boundary } })
        sections.zipWithNext().forEach { (previous, next) ->
            assertEquals(previous.first + previous.visible - 1, next.first)
        }
        assertEquals(111, TaraParts.plan(168, 56, maxParts = 2, renderLimit = limit)
            .last().let { it.first + it.visible })
        assertEquals(56, TaraParts.renderLimit(56, 16L shl 30))
    }

    @Test fun onePromptAvoidsExtraJoinsAtTheOriginalPartBoundaries() {
        val sections = TaraParts.plan(168, 56, null, 22, keepPromptBoundaries = false)
        assertEquals(8, sections.size)
        assertEquals(168, sections.last().let { it.first + it.visible })
        assertTrue(sections.all { it.rendered <= 22 })
        sections.zipWithNext().forEach { (previous, next) ->
            assertEquals(previous.first + previous.visible - 1, next.first)
        }
        assertEquals(111, TaraParts.plan(168, 56, 2, 22, keepPromptBoundaries = false)
            .last().let { it.first + it.visible })
    }

    @Test fun internalGuideFitsTheEncoderBudgetInEitherOrientation() {
        assertEquals(224 to 128, TaraParts.guideSize(736, 480))
        assertEquals(128 to 224, TaraParts.guideSize(480, 736))
        assertEquals(192 to 192, TaraParts.guideSize(384, 384))
    }

    @Test fun alignedSoundDropsTheSharedFrameAndPaddingAndOverwritesOnRetry() {
        val part = tmp.newFile("part.pcm")
        val raw = tmp.newFile("joined.raw")
        val meta = tmp.newFolder().resolve("format")
        val header = ByteBuffer.allocate(20 + 6 * 4).order(ByteOrder.LITTLE_ENDIAN)
        header.put("NMA1".toByteArray()).putInt(48).putInt(1).putLong(6)
        for (i in 1..6) header.putFloat(i.toFloat())
        part.writeBytes(header.array())

        AudioMux.appendAlignedPart(part, raw, meta, 0, 0, 2, fps = 24)
        AudioMux.appendAlignedPart(part, raw, meta, 1, 2, 3, fps = 24)
        AudioMux.appendAlignedPart(part, raw, meta, 1, 2, 3, fps = 24)
        val samples = ByteBuffer.wrap(raw.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        assertEquals(listOf(1f, 2f, 3f, 4f, 3f, 4f), List(samples.remaining()) { samples.get() })
        assertEquals("48 1 6", meta.readText())
    }
}
