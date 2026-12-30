package com.abrah.nightmare.npu

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** Adapted from Nightmare Mobile v1.6.489 (df49494, 453923b).
 * Only renew on a different real progress event; limit renewals to one a minute.
 * A repeating/stalled engine must not keep the device awake indefinitely. */
internal class H3ProgressRenewal {
    private var last: String? = null
    private var renewedAt: Long? = null

    fun moved(event: String, elapsedMs: Long): Boolean {
        if (event == last) return false
        last = event
        val previous = renewedAt
        if (previous != null && elapsedMs - previous < 60_000L) return false
        renewedAt = elapsedMs
        return true
    }

    fun reset() {
        last = null
        renewedAt = null
    }
}

/** Called after the safety watcher has terminated, even on cancellation.
 * A native HTTP failure is not an acknowledgement. Bound every attempt and
 * never send an unlimited series of requests to an unavailable backend. */
internal object H3NativeRelease {
    suspend fun retry(send: suspend () -> Boolean, waitMs: Long = 1_000L, timeoutMs: Long = 5_000L): Boolean {
        repeat(3) { i ->
            val accepted = withTimeoutOrNull(timeoutMs) {
                try { send() }
                catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { false }
            } == true
            if (accepted) return true
            if (i < 2) delay(waitMs)
        }
        return false
    }
}
