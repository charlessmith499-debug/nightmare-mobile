package com.abrah.nightmare

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

object BatteryHeat {
    const val WARN_AT = 40.0
    const val PAUSE_AT = 45.0
    private const val POLL_MS = 10_000L

    private fun batteryIntent(context: Context): Intent? =
        runCatching { context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }.getOrNull()

    private fun batteryCelsius(intent: Intent?): Double? = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        ?.div(10.0)?.takeIf { it in -40.0..100.0 }

    fun celsius(context: Context): Double? = batteryCelsius(batteryIntent(context))
    fun format(c: Double): String = String.format(Locale.ROOT, "%.0f", c)
    fun resumeAt(pauseAt: Double) = pauseAt - ThermalPolicy.RESUME_GAP

    fun warnIfWarm(context: Context, ctx: NodeCtx): Double? = celsius(context).also {
        if (it != null) warnIfWarm(it, ctx)
    }

    private fun warnIfWarm(celsius: Double, ctx: NodeCtx) {
        if (celsius >= WARN_AT) ctx.warn(ctx.text(R.string.run_heat_start,
            "Battery temperature at render start is %1\$s °C", format(celsius)))
    }

    internal fun read(context: Context, forecast: Boolean): ThermalPolicy.Reading {
        val power = context.getSystemService(PowerManager::class.java)
        val battery = batteryIntent(context)
        val status = if (Build.VERSION.SDK_INT >= 29) runCatching { power?.currentThermalStatus }.getOrNull() else null
        val headroom = if (forecast && Build.VERSION.SDK_INT >= 30) {
            runCatching { power?.getThermalHeadroom(10)?.takeIf { it.isFinite() && it >= 0 } }.getOrNull()
        } else null
        return ThermalPolicy.Reading(batteryCelsius(battery), status, headroom,
            (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0)
    }

    internal class Session(start: ThermalPolicy.Decision, private val send: suspend (ThermalPolicy.Decision) -> Boolean) {
        internal val state = MutableStateFlow(start)
        private val appWait = java.util.concurrent.atomic.AtomicLong()
        val appCoolingMs get() = appWait.get()
        suspend fun syncBackend(): Boolean = try {
            send(state.value)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
        suspend fun awaitReady() {
            if (!state.value.paused) return
            val startedAt = SystemClock.elapsedRealtime()
            try { state.first { !it.paused } }
            finally { appWait.addAndGet(SystemClock.elapsedRealtime() - startedAt) }
        }
    }

    internal suspend fun <T> watch(
        context: Context,
        pause: Boolean,
        ctx: NodeCtx,
        setLoad: suspend (ThermalPolicy.Decision) -> Boolean,
        pauseAt: Double = Prefs.heatPauseAt.toDouble(),
        tara: Boolean = false,
        render: suspend (Session) -> T,
    ): T {
        val limit = if (tara) minOf(if (pause) pauseAt else PAUSE_AT, PAUSE_AT) else pauseAt.takeIf { pause }
        val recovery = limit?.let { if (tara) minOf(40.0, resumeAt(it)) else resumeAt(it) }
        val policy = ThermalPolicy(limit, recovery)
        val first = read(context, forecast = true)
        first.battery?.let { warnIfWarm(it, ctx) }
        var peak = first.battery
        val session = Session(policy.update(first), setLoad)

        fun publish(reading: ThermalPolicy.Reading, decision: ThermalPolicy.Decision, changed: Boolean) {
            val chip = ChipTemps.read()
            val battery = reading.battery?.let { "${"%.1f".format(Locale.ROOT, it)} °C" } ?: "unavailable"
            val forecast = reading.headroom?.let { "%.2f".format(Locale.ROOT, it) } ?: "unavailable"
            val source = decision.reasons.joinToString(" + ") {
                when (it) {
                    ThermalPolicy.Cause.BATTERY -> "battery, resume at ${format(requireNotNull(recovery))} °C"
                    ThermalPolicy.Cause.ANDROID -> "Android thermal status, resume at Moderate or lower"
                }
            }
            val condition = if (source.isNotEmpty()) "Hold ($source), two safe readings required"
                else if (decision.cpuThreads != 0) "${decision.cpuThreads} CPU threads, ${decision.restMs} ms recovery intervals"
                else "Normal workload"
            val line = "$condition · battery $battery${if (reading.charging) " charging" else ""}" +
                " · Android ${ThermalPolicy.statusLabel(reading.androidStatus)} · headroom $forecast" +
                chip?.description()?.takeUnless(String::isBlank)?.let { " · $it" }.orEmpty()
            com.abrah.nightmare.npu.TaraTelemetry.thermal(line)
            if (decision.paused && changed) ctx.say(line)
        }
        publish(first, session.state.value, changed = true)
        val critical = Channel<Unit>(Channel.CONFLATED)
        val power = context.getSystemService(PowerManager::class.java)
        val statusListener = if (Build.VERSION.SDK_INT >= 29 && power != null) {
            PowerManager.OnThermalStatusChangedListener { status ->
                if (status >= PowerManager.THERMAL_STATUS_CRITICAL) critical.trySend(Unit)
            }.takeIf { listener -> runCatching { power.addThermalStatusListener(listener) }.isSuccess }
        } else null
        return try {
            coroutineScope {
                val watcher = launch(Dispatchers.IO) {
                    var lastForecastAt = SystemClock.elapsedRealtime()
                    var lastForecast = first.headroom
                    var lastSnapshotAt = lastForecastAt
                    while (true) {
                        val emergency = withTimeoutOrNull(POLL_MS) { critical.receive(); true } == true
                        val now = SystemClock.elapsedRealtime()
                        val refreshForecast = now - lastForecastAt >= POLL_MS
                        val sampled = read(context, forecast = refreshForecast)
                        if (refreshForecast) {
                            lastForecast = sampled.headroom
                            lastForecastAt = now
                        }
                        val reading = sampled.copy(
                            androidStatus = if (emergency) maxOf(sampled.androidStatus ?: 0, ThermalPolicy.CRITICAL)
                                else sampled.androidStatus,
                            headroom = if (refreshForecast) sampled.headroom else lastForecast,
                        )
                        reading.battery?.let { peak = maxOf(peak ?: it, it) }
                        val previous = session.state.value
                        val next = policy.update(reading)
                        session.state.value = next
                        publish(reading, next, changed = previous.reasons != next.reasons)
                        if (next != previous || next.paused) session.syncBackend()
                        if (previous.paused && !next.paused) ctx.say("Thermal recovery confirmed. Resuming with a reduced workload.")
                        if (tara && (now - lastSnapshotAt >= 30_000L || previous.paused != next.paused)) {
                            com.abrah.nightmare.npu.TaraStorage.persistDiagnostics(context)
                            lastSnapshotAt = now
                        }
                    }
                }
                try {
                    session.syncBackend()
                    session.awaitReady()
                    render(session)
                } finally {
                    watcher.cancel()
                }
            }
        } finally {
            if (Build.VERSION.SDK_INT >= 29 && statusListener != null) {
                runCatching { power?.removeThermalStatusListener(statusListener) }
            }
            critical.close()
            withContext(NonCancellable) { runCatching { setLoad(ThermalPolicy.Decision(emptySet(), 0, 0)) } }
            if ((peak ?: 0.0) >= pauseAt) ctx.say("Peak battery temperature ${format(requireNotNull(peak))} °C")
        }
    }
}
