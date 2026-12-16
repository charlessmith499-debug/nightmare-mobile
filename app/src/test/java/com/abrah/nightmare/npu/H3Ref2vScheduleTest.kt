package com.abrah.nightmare.npu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class H3Ref2vScheduleTest {
    private fun assertGrid(expected: List<Double>, actual: List<Double>) {
        assertEquals(5, actual.size)
        expected.zip(actual).forEach { (e, a) -> assertEquals(e, a, 1e-9) }
        assertTrue(actual.zipWithNext().all { (a, b) -> a > b })
    }

    @Test fun originalAdapterUsesPublishedFourEvaluationGrid() {
        val recipe = H3Ref2vSchedule.forLoras(listOf("/models/minimax_h3_ref/" + H3Ref2vTurbo.LEGACY to 1.0))!!
        assertEquals(12.0, recipe.videoShift, 0.0)
        assertGrid(listOf(1.0, 36.0/37.0, 12.0/13.0, .8, 0.0), recipe.sigmas)
        assertGrid(listOf(1.0, .9, .75, .5, 0.0), recipe.audioSigmas)
    }

    @Test fun v1AdapterUsesCandidateFourEvaluationGrid() {
        val recipe = H3Ref2vSchedule.forLoras(listOf("/loras/" + H3Ref2vTurbo.CANDIDATE to 1.0))!!
        assertEquals(6.0, recipe.videoShift, 0.0)
        assertGrid(listOf(1.0, 18.0/19.0, 6.0/7.0, 2.0/3.0, 0.0), recipe.sigmas)
        assertGrid(listOf(1.0, .9, .75, .5, 0.0), recipe.audioSigmas)
    }

    @Test fun otherModelsAreUnaffected() {
        assertNull(H3Ref2vSchedule.forLoras(emptyList()))
        assertNull(H3Ref2vSchedule.forLoras(listOf("/loras/ordinary.safetensors" to 1.0)))
    }
}
