package com.abrah.nightmare.npu

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class H3UpstreamReliabilityTest {
    @Test fun actualMovementRenewsButRepeatedProgressDoesNot() {
        val gate = H3ProgressRenewal()
        assertTrue(gate.moved("shot1:sample:1/4", 0L))
        assertFalse(gate.moved("shot1:sample:2/4", 20_000L))
        assertFalse(gate.moved("shot1:sample:2/4", 3_600_000L))
        assertTrue(gate.moved("shot1:sample:3/4", 3_600_001L))
        assertFalse(gate.moved("shot1:sample:3/4", 7_200_001L))
        gate.reset()
        assertTrue(gate.moved("shot1:sample:3/4", 7_200_002L))
    }

    @Test fun retriesFalseAndExceptionsUntilNativeAcknowledges() = runBlocking {
        var attempts = 0
        assertTrue(H3NativeRelease.retry(send = {
            when (++attempts) {
                1 -> false
                2 -> throw java.io.IOException("lost response")
                else -> true
            }
        }, waitMs = 0L))
        assertEquals(3, attempts)
    }

    @Test fun acknowledgementStopsRetriesAndFailureIsBounded() = runBlocking {
        var attempts = 0
        assertTrue(H3NativeRelease.retry(send = { ++attempts; true }, waitMs = 0L))
        assertEquals(1, attempts)
        attempts = 0
        assertFalse(H3NativeRelease.retry(send = { ++attempts; false }, waitMs = 0L))
        assertEquals(3, attempts)
        attempts = 0
        assertFalse(H3NativeRelease.retry(send = { ++attempts; delay(500L); true }, waitMs = 0L, timeoutMs = 10L))
        assertEquals(3, attempts)
    }
}
