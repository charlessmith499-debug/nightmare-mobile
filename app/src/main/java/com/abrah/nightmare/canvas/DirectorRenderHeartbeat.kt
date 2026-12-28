package com.abrah.nightmare.canvas

import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicBoolean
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
    private data class State(val phase: String = "loading_model", val percent: Int = 0,
                             val cooling: Boolean = false, val batteryHold: Boolean = false)
    private val state = AtomicReference(State())

    fun phase(value: String) { state.updateAndGet { it.copy(phase = value) } }
    fun cooling(value: Boolean) { state.updateAndGet { it.copy(cooling = value) } }
    fun batteryHold(value: Boolean) { state.updateAndGet { it.copy(batteryHold = value) } }
    fun progress(step: Int, total: Int) {
        if (total <= 0) return
        val percent = (100L * step / total).toInt().coerceIn(0, 99)
        state.updateAndGet { it.copy(percent = maxOf(it.percent, percent)) }
    }

    fun snapshot(): Report = state.get().let {
        Report(when {
            it.cooling -> "cooling"
            it.batteryHold -> "battery_hold"
            else -> it.phase
        }, it.percent)
    }

    /** The callback returns true only for an authenticated matching cancel ACK. */
    suspend fun <T> watch(
        intervalMs: Long = 5_000L,
        report: suspend (Report) -> Boolean,
        abort: () -> Unit,
        work: suspend () -> T,
    ): T = coroutineScope {
        require(intervalMs > 0)
        val owner = this
        val correcting = AtomicBoolean(false)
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
                    // Mark the cause before aborting the SSE reader. Disconnect
                    // may itself make the rendering thread throw an IOException;
                    // that is a tablet correction, not a failed H3 render.
                    correcting.set(true)
                    owner.cancel(CancellationException("Director tablet requested shot correction"))
                    runCatching { abort() }
                    return@launch
                }
                delay(intervalMs)
            }
        }
        try {
            work()
        } catch (failure: Exception) {
            if (correcting.get() && failure !is CancellationException)
                throw CancellationException("Director tablet requested shot correction").apply { initCause(failure) }
            throw failure
        } finally {
            // Structured scope joins this child before any result is delivered.
            heartbeat.cancel()
        }
    }
}

/** A cooling release cannot override a low-battery hold, or vice versa.
 * Unknown readings preserve a previously observed hold until Android reports
 * that it cleared. The phone's existing thermal threshold is supplied by the
 * caller; no new battery percentage threshold is invented.
 */
internal data class DirectorSafetyHold(val cooling: Boolean = false, val lowBattery: Boolean = false) {
    val paused: Boolean get() = cooling || lowBattery
    fun update(heatEnabled: Boolean, temperature: Double?, pauseAt: Double, resumeAt: Double,
               lowBatteryEnabled: Boolean, batteryLow: Boolean?): DirectorSafetyHold =
        DirectorSafetyHold(
            cooling = if (!heatEnabled) false else if (temperature == null) cooling
                else if (cooling) temperature > resumeAt else temperature >= pauseAt,
            lowBattery = if (lowBatteryEnabled) batteryLow ?: lowBattery else false,
        )
}
