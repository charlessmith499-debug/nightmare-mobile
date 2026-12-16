package com.abrah.nightmare.npu

import org.junit.Assert.*
import org.junit.Test

class H3ReferenceBudgetTest {
    @Test fun fourReferencesShareOutputAreaAndPrioritizeIdentities() {
        val roles = listOf(true, true, false, false)
        val sizes = List(4) { H3ReferenceBudget.Shape(1024, 1024) }
        val result = H3ReferenceBudget.allocate(640, 384, roles, sizes)
        assertTrue(result.sumOf { it.pixels } <= 640L * 384)
        assertEquals(result[0], result[1])
        assertTrue(result[0].pixels > result[2].pixels)
        assertTrue(result.all { it.width % 32 == 0 && it.height % 32 == 0 })
    }
    @Test fun twoCharactersAndOneGuidePrioritizeIdentityWithinExistingCap() {
        val result = H3ReferenceBudget.allocate(640, 384, listOf(true, true, false),
            List(3) { H3ReferenceBudget.Shape(1024, 1024) })
        assertEquals(listOf(H3ReferenceBudget.Shape(320, 320),
            H3ReferenceBudget.Shape(320, 320), H3ReferenceBudget.Shape(160, 160)), result)
        assertEquals(230400L, result.sumOf { it.pixels })
        assertTrue(result.sumOf { it.pixels } <= H3ReferenceBudget.totalPixels(640, 384))
    }
    @Test fun portraitReferencesKeepGuideWhenIdentityWeightingCannotImproveDetail() {
        val result = H3ReferenceBudget.allocate(640, 384, listOf(true, true, false),
            listOf(H3ReferenceBudget.Shape(768, 1024), H3ReferenceBudget.Shape(768, 1024),
                H3ReferenceBudget.Shape(1024, 768)))
        assertEquals(listOf(H3ReferenceBudget.Shape(256, 352),
            H3ReferenceBudget.Shape(256, 352), H3ReferenceBudget.Shape(256, 192)), result)
        assertTrue(result.sumOf { it.pixels } <= H3ReferenceBudget.totalPixels(640, 384))
    }
    @Test fun smallIdentitySourcesDoNotStarvePoseGuide() {
        val result = H3ReferenceBudget.allocate(640, 384, listOf(true, true, false),
            listOf(H3ReferenceBudget.Shape(128, 192), H3ReferenceBudget.Shape(128, 192),
                H3ReferenceBudget.Shape(1024, 1024)))
        assertEquals(listOf(H3ReferenceBudget.Shape(128, 192),
            H3ReferenceBudget.Shape(128, 192), H3ReferenceBudget.Shape(192, 192)), result)
    }
    @Test fun otherRoleCombinationsKeepPriorAllocation() {
        val result = H3ReferenceBudget.allocate(640, 384, listOf(true, false, false),
            List(3) { H3ReferenceBudget.Shape(1024, 1024) })
        assertEquals(listOf(H3ReferenceBudget.Shape(320, 320),
            H3ReferenceBudget.Shape(224, 224), H3ReferenceBudget.Shape(224, 224)), result)
    }
    @Test fun portraitAndLandscapeStayWithinBudget() {
        val result = H3ReferenceBudget.allocate(640, 384, listOf(true, true),
            listOf(H3ReferenceBudget.Shape(768, 1024), H3ReferenceBudget.Shape(1024, 768)))
        assertTrue(result[0].height > result[0].width)
        assertTrue(result[1].width > result[1].height)
        assertTrue(result.sumOf { it.pixels } <= 640L * 384)
    }
    @Test fun extremeAspectRatiosStillFit() {
        val result = H3ReferenceBudget.allocate(384, 384, List(4) { false },
            List(4) { H3ReferenceBudget.Shape(16384, 1) })
        assertTrue(result.all { it.width in 32..512 && it.height in 32..512 })
        assertTrue(result.sumOf { it.pixels } <= 384L * 384)
    }
    @Test fun singleReferenceIsNeverAbove512OrItsPixelBudget() {
        val result = H3ReferenceBudget.allocate(1344, 768, listOf(true),
            listOf(H3ReferenceBudget.Shape(2048, 2048))).single()
        assertEquals(H3ReferenceBudget.Shape(512, 512), result)
    }
}
