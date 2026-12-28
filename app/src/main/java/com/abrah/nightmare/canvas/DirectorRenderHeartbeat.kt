package com.abrah.nightmare.canvas

import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * A native sampler can be silent for minutes while loading, cooling or
 * evaluating one step. Keep the exact leased shot live and observe tablet
 * cancellation independently of progress events. Progress callbacks never
 * block on TCP; the single supervised heartbeat sends the latest snapshot.
 */
internal class DirectorRenderHeartbeat {
    data class Report(val status: String, val percent: Int)
    private data class State(val phase: String = "loading_model", val percent: Int = 0, val cooling: Boolean = false)
    private val state = AtomicReference(State())

    fun phase(value: String) { state.updateAndGet { it.copy(phase = value) } }
    fun cooling(value: Boolean) { state.updateAndGet { it.copy(cooling = value) } }
    fun progress(step: Int, total: Int) {
        if (total <= 0) return
        val percent = (100L * step / total).toInt().coerceIn(0, 99)
        state.updateAndGet { it.copy(percent = maxOf(it.percent, percent)) }
    }

    fun snapshot(): Report = state.get().let { Report(if (it.cooling) "cooling" else it.phase, it.percent) }

    /** The callback returns true only for an authenticated matching cancel ACK. */
    suspend fun <T> watch(
        intervalMs: Long = 5_000L,
        report: suspend (Report) -> Boolean,
        abort: () -> Unit,
        work: suspend () -> T,
    ): T = coroutineScope {
        require(intervalMs > 0)
        val owner = this
        val heartbeat = launch(Dispatchers.IO) {
            while (true) {
                currentCoroutineContext().ensureActive()
                val cancelRequested = try {
                    report(snapshot())
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // A broken telemetry link cannot discard a valid locally
                    // rendered clip. The worker still verifies the lease before
                    // delivery; try again on the next heartbeat.
                    false
                }
                currentCoroutineContext().ensureActive()
                if (cancelRequested) {
                    try { abort() } finally {
                        // Cancelling a child alone would leave inference running.
                        owner.cancel(CancellationException("Director tablet requested shot correction"))
                    }
                    return@launch
                }
                delay(intervalMs)
            }
        }
        try {
            work()
        } finally {
            // Structured scope joins this child before any result is delivered.
            heartbeat.cancel()
        }
    }
}
