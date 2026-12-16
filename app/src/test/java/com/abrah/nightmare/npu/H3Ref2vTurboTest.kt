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
