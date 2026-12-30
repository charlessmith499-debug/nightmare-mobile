package com.abrah.nightmare.npu

import org.junit.Assert.*
import org.junit.Test

class H3ContinuationPolicyTest {
    private fun shot(frames: Int = 56, hardCut: Boolean = false, audio: Boolean = true) =
        H3ContinuationPolicy.Shot(640, 384, 24, frames, true, true, hardCut, audio)
    private fun native(abi: Int = 115, paired: Boolean = true, audio: Boolean = true) =
        H3ContinuationPolicy.NativeCapability(abi, paired, true, audio, true)

    @Test fun productionAbi114NeverEnablesContinuation() {
        assertFalse(H3ContinuationPolicy.decide(shot(), shot(), native(abi = 114), true).enabled)
        assertFalse(H3ContinuationPolicy.decide(shot(), shot(), native(paired = false), true).enabled)
        assertFalse(H3ContinuationPolicy.decide(shot(), shot(), native(), false).enabled)
    }

    @Test fun unverifiedOverlapAssemblyCannotEnableContinuation() {
        val unsafe = native().copy(supportsExactOverlapAssembly = false)
        assertFalse(H3ContinuationPolicy.decide(shot(), shot(), unsafe, true).enabled)
    }

    @Test fun hardCutsAndUnmatchedDimensionsStayIndependent() {
        assertFalse(H3ContinuationPolicy.decide(shot(), shot(hardCut = true), native(), true).enabled)
        assertFalse(H3ContinuationPolicy.decide(null, shot(), native(), true).enabled)
        assertFalse(H3ContinuationPolicy.decide(shot(), shot().copy(fps = 30), native(), true).enabled)
        assertFalse(H3ContinuationPolicy.decide(shot(), shot().copy(width = 512), native(), true).enabled)
    }

    @Test fun audioMustHavePairedContinuationSupport() {
        assertFalse(H3ContinuationPolicy.decide(shot(), shot(), native(audio = false), true).enabled)
        assertFalse(H3ContinuationPolicy.decide(shot(), shot(audio = false), native(), true).enabled)
        assertTrue(H3ContinuationPolicy.decide(shot(audio = false), shot(audio = false), native(audio = false), true).enabled)
    }

    @Test fun overlapRequiresFramesAndNeverExtendsShotDuration() {
        assertEquals(22, H3ContinuationPolicy.decide(shot(), shot(), native(), true).overlapFrames)
        assertEquals(5, H3ContinuationPolicy.decide(shot(12), shot(12), native(), true).overlapFrames)
        assertFalse(H3ContinuationPolicy.decide(shot(5), shot(5), native(), true).enabled)
        assertFalse(H3ContinuationPolicy.decide(shot(4), shot(56), native(), true).enabled)
    }
}
