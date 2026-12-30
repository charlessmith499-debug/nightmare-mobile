package org.nightmare.director

import org.junit.Assert.*
import org.junit.Test

class DirectorMaskPolicyTest {
    @Test fun largeModelOnlyWhenRamAndDiskPermit() {
        assertFalse(DirectorMaskPolicy.canUse(3_599_999_999L, false, Long.MAX_VALUE, false))
        assertFalse(DirectorMaskPolicy.canUse(Long.MAX_VALUE, true, Long.MAX_VALUE, true))
        assertFalse(DirectorMaskPolicy.canUse(Long.MAX_VALUE, false, DirectorMaskPolicy.MODEL_BYTES, false))
        assertTrue(DirectorMaskPolicy.canUse(3_600_000_000L, false, 0L, true))
        assertTrue(DirectorMaskPolicy.canUse(Long.MAX_VALUE, false, 1_000_000_000L, false))
    }

    @Test fun logitsAreAbsoluteProbabilitiesAndRejectBlankMatte() {
        assertEquals(.5f, DirectorMaskPolicy.probability(0f), 0f)
        assertTrue(DirectorMaskPolicy.probability(-10f) < .001f)
        assertTrue(DirectorMaskPolicy.probability(10f) > .999f)
        assertTrue(DirectorMaskPolicy.usable(floatArrayOf(.2f, .8f)))
        assertFalse(DirectorMaskPolicy.usable(floatArrayOf(.8f, .99f)))
        assertFalse(DirectorMaskPolicy.usable(floatArrayOf(.1f, .2f)))
        assertFalse(DirectorMaskPolicy.usable(floatArrayOf(Float.NaN, .8f)))
    }
}
