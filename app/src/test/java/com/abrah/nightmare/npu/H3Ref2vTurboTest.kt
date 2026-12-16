package com.abrah.nightmare.npu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

class H3Ref2vTurboTest {
    private val legacy = "/models/" + H3Ref2vTurbo.LEGACY
    private val candidate = "/loras/" + H3Ref2vTurbo.CANDIDATE

    @Test fun legacyAndUnrelatedAdaptersKeepNativeDefault() {
        assertNull(H3Ref2vTurbo.candidateShift(emptyList()))
        assertNull(H3Ref2vTurbo.candidateShift(listOf(legacy to 1.0, "/loras/dance.safetensors" to .5)))
    }

    @Test fun candidateUsesSixAndSupportsOtherNonTurboAdapters() {
        assertEquals(6.0, H3Ref2vTurbo.candidateShift(listOf(candidate to 1.0))!!, 0.0)
        assertEquals(6.0, H3Ref2vTurbo.candidateShift(listOf(candidate to 1.0, "/loras/dance.safetensors" to .5))!!, 0.0)
    }

    @Test fun invalidCandidateCombinationsAreRefused() {
        val bad = listOf(
            listOf(candidate to 0.5),
            listOf("/loras/minimax_h3_ref2v_turbo_4step_v1.0_768p_bf16.safetensors" to 1.0),
            listOf(candidate to 1.0, candidate.removeSuffix(".safetensors").plus("_copy.safetensors") to 1.0),
            listOf(candidate to 1.0, candidate to 1.0),
            listOf(candidate to 1.0, legacy to 1.0),
            listOf(candidate to 1.0, "/loras/minimax_h3_ref2v_turbo_4step_v0.1_comfyui_bf16.safetensors" to 1.0)
        )
        for (loras in bad) {
            try { H3Ref2vTurbo.candidateShift(loras); fail("Accepted $loras") }
            catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun fusionUsesPublishedShiftAndDistinctPinnedIdentity() {
        val fusion = "/loras/" + H3Ref2vTurbo.FUSION
        val selected = H3Ref2vTurbo.selected(listOf(fusion to 1.0))!!
        assertEquals(H3Ref2vTurbo.FUSION, selected.name)
        assertEquals(12.0, selected.shift, 0.0)
        assertEquals(H3Ref2vTurbo.FUSION_SHA256, selected.sha256)
        assertEquals(true, H3Ref2vTurbo.isPinned(selected.name, selected.url, selected.sha256))
        assertFalse(H3Ref2vTurbo.isPinned(selected.name, selected.url, H3Ref2vTurbo.SHA256))
        assertFalse(H3Ref2vTurbo.isPinned(selected.name, H3Ref2vTurbo.URL, selected.sha256))
        val recipe = H3Ref2vSchedule.forLoras(listOf(fusion to 1.0))!!
        listOf(1.0, 36.0/37.0, 12.0/13.0, 0.8, 0.0).zip(recipe.sigmas).forEach { (e, a) -> assertEquals(e, a, 1e-9) }
        listOf(1.0, 0.9, 0.75, 0.5, 0.0).zip(recipe.audioSigmas).forEach { (e, a) -> assertEquals(e, a, 1e-9) }
    }

    @Test fun fusionRefusesWrongStrengthAndMixedOrUnknownTurbo() {
        val fusion = "/loras/" + H3Ref2vTurbo.FUSION
        for (loras in listOf(
            listOf(fusion to 0.5),
            listOf(fusion to 1.0, legacy to 1.0),
            listOf(fusion to 1.0, candidate to 1.0),
            listOf(fusion to 1.0, fusion to 1.0),
            listOf(fusion.replace("4step", "8step") to 1.0),
            listOf(fusion.replace("_pruned", "") to 1.0)
        )) {
            try { H3Ref2vTurbo.candidateShift(loras); fail("Accepted $loras") }
            catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun fusionChecksumRejectsCorruptFile() {
        val dir = java.nio.file.Files.createTempDirectory("ref2v-fusion-test").toFile()
        try {
            val file = File(dir, H3Ref2vTurbo.FUSION)
            assertFalse(H3Ref2vTurbo.verifyCandidate(file))
            file.writeText("not the pinned adapter")
            assertFalse(H3Ref2vTurbo.verifyCandidate(file))
        } finally { dir.deleteRecursively() }
    }

    @Test fun candidateRejectsMissingAndCorruptFiles() {
        val dir = java.nio.file.Files.createTempDirectory("ref2v-test").toFile()
        try {
            val file = File(dir, H3Ref2vTurbo.CANDIDATE)
            assertFalse(H3Ref2vTurbo.verifyCandidate(file))
            file.writeText("not a real adapter")
            assertFalse(H3Ref2vTurbo.verifyCandidate(file))
        } finally { dir.deleteRecursively() }
    }
}
