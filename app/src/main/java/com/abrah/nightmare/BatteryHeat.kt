package com.abrah.nightmare

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * ⭐⭐ **Heat on a video render** (the user, 2026-10-30: "a proper warning for all video models about heating, it can
 * damage phones"; a tester, Saved #7354: lithium cells wear fast above ~45 °C while the chip itself is fine at 100).
 * A video render keeps the NPU busy for minutes, so the run log says the battery's temperature when it is already
 * warm, and says so again when the clip pushed it high. With [Prefs.heatPause] on, the render WAITS between steps
 * from [Prefs.heatPauseAt] until it cools 5 °C lower ([resumeAt]; backend 051's `/pause`). An app cannot set clocks; waiting is what
 * it can do. The battery's own sensor (`ACTION_BATTERY_CHANGED`, no permission), the one the tester asked for.
 */
internal class PartGuard(val check: () -> Boolean) :
    kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<PartGuard>
    suspend fun awaitClear() { while (check()) delay(2_000) }
}

object BatteryHeat {

    const val WARN_AT = 40.0
    /** ⭐ The default pause; Settings moves it to 40 or 50 ([Prefs.heatPauseAt]). */
    const val PAUSE_AT = 45.0

    /** It carries on this much cooler, a gap so it never flaps. */
    const val RESUME_GAP = 5.0

    fun resumeAt(pauseAt: Double) = pauseAt - RESUME_GAP
    private const val POLL_MS = 10_000L

    // Watch more closely only within one degree of the active edge.
    internal fun intervalMs(enabled: Boolean, paused: Boolean, c: Double?, limit: Double): Long {
        if (!enabled || c == null || !c.isFinite()) return POLL_MS
        val near = if (paused) c <= resumeAt(limit) + 1 else c >= limit - 1
        return if (near) 2_000L else POLL_MS
    }

    private fun remainingNwh(context: Context): Long? = runCatching {
        val status = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        if (status != BatteryManager.BATTERY_STATUS_DISCHARGING) return null
        context.getSystemService(BatteryManager::class.java)
            ?.getLongProperty(BatteryManager.BATTERY_PROPERTY_ENERGY_COUNTER)
            ?.takeIf { it > 0 }
    }.getOrNull()

    /** The battery's temperature in °C, or null where the phone does not say. */
    fun celsius(context: Context): Double? = runCatching {
        val i = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val t = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        if (t == Int.MIN_VALUE || t <= -400) null else t / 10.0
    }.getOrNull()

    /** ⚠ Pure: whether to be paused at [c] °C, given [paused] now (a gap between the two edges, so it never flaps). */
    fun nextPaused(paused: Boolean, c: Double, pauseAt: Double = PAUSE_AT): Boolean =
        if (paused) c > resumeAt(pauseAt) else c >= pauseAt

    fun format(c: Double): String = String.format(java.util.Locale.ROOT, "%.0f", c)

    /** ⭐ The run log's warning before a video render when the battery is already warm; the reading, or null. */
    fun warnIfWarm(context: Context, ctx: NodeCtx): Double? {
        val start = celsius(context)
        if (start != null && start >= WARN_AT) {
            ctx.warn(ctx.text(R.string.run_heat_start,
                "The battery is at %1\$s °C before this clip. Long video renders heat the phone, and heat wears the battery: keep it off the charger and out of the sun, and stop if it gets hot to hold. Settings, Performance can pause a render while the battery is hot",
                format(start)))
        }
        return start
    }

    /** ⭐ The run log's warning after a render that took the battery to [PAUSE_AT] ([peak] the hottest reading). */
    fun warnIfHot(peak: Double?, ctx: NodeCtx, pauseAt: Double = PAUSE_AT) {
        if (peak != null && peak >= pauseAt) {
            ctx.warn(ctx.text(R.string.run_heat_end,
                "The battery reached %1\$s °C during this clip. Let the phone cool before the next one",
                format(peak)))
        }
    }

    /**
     * ⭐ Runs [render] (one video clip, all its parts) while watching the battery: a warning before it when the battery
     * is already at [WARN_AT], the pause when [pause] is on, and a warning after it when the clip took the battery
     * to [PAUSE_AT]. [setPaused] is backend 051's `/pause`; it is sent again on every poll while paused, so a part
     * that starts a new request (which clears the pause) is held too. Always left unpaused.
     */
    suspend fun <T> watch(
        context: Context,
        pause: Boolean,
        ctx: NodeCtx,
        setPaused: suspend (Boolean) -> Boolean,
        pauseAt: Double = Prefs.heatPauseAt.toDouble(),
        sharedPolicy: ((Double) -> Boolean)? = null,
        render: suspend () -> T,
    ): T {
        val began = android.os.SystemClock.elapsedRealtime()
        val initialEnergy = remainingNwh(context)
        val start = warnIfWarm(context, ctx)
        var peak = start ?: 0.0
        PowerMonitor.progress=""
        PowerMonitor.active=true
        val powerPrefs=PowerMonitor.settings(context)
        var paused = false
        return try {
            coroutineScope {
                val gate = coroutineContext[com.abrah.nightmare.bridge.StudioGate]
                var thermal = pause && powerPrefs.getBoolean("thermal",false)
                var charge = false
                var last = start
                val guardLock = Any()
                fun restricted(): Boolean = synchronized(guardLock) {
                    val c = celsius(context)
                    if (c != null) {
                        last = c
                        peak = maxOf(peak, c)
                        val local = nextPaused(thermal,c,pauseAt)
                        val nextHeat = pause && ((sharedPolicy?.invoke(c) == true) || local)
                        if(thermal!=nextHeat) powerPrefs.edit().putBoolean("thermal",nextHeat).apply()
                        thermal=nextHeat
                    }
                    val nextCharge = PowerMonitor.held(context)
                    if (nextCharge && !charge) ctx.warn("Battery low. Waiting for the configured charge target.")
                    charge = nextCharge
                    val manual=PowerMonitor.manual(context)
                    PowerMonitor.reasons=listOfNotNull(
                        if(charge)"Battery hold to ${powerPrefs.getInt("resume",100)}%" else null,
                        if(thermal)"Cooling to ${format(resumeAt(pauseAt))} °C" else null,
                        if(manual)"Manual hold" else null,
                        if(gate?.paused==true)"Bridge paused" else null).joinToString(" + ")
                    com.abrah.nightmare.npu.H3Review.power(PowerMonitor.reasons)
                    Recharge.blocked(charge, thermal, manual || gate?.paused == true)
                }
                var waiting = false
                while (restricted()) {
                    if (!waiting) ctx.warn("Waiting for power, temperature or manual pause before starting")
                    waiting = true
                    delay(2_000)
                }
                if(waiting) RunWakeLock.progress()
                val watcher = launch {
                    while (true) {
                        delay(if(paused) 2_000L else minOf(2_000L,intervalMs(pause,thermal,last,pauseAt)))
                        val next = restricted()
                        if (next != paused) {
                            if (next) ctx.warn("Pause requested. Charge=$charge, thermal=$thermal, manual=${gate?.paused == true}")
                            else ctx.say("Power and manual restrictions cleared")
                        }
                        if (next || paused) {
                            val accepted = try { setPaused(next) }
                                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                                catch (_: Exception) { false }
                            if (!accepted && !paused) ctx.warn("Waiting for native pause acknowledgement")
                            // Repeat a missed release. Never assume that the backend resumed.
                            if(accepted && !next) RunWakeLock.progress()
                            PowerMonitor.pending = !accepted
                            paused = next || !accepted
                        }
                    }
                }
                try {
                    kotlinx.coroutines.withContext(PartGuard(::restricted)) { render() }
                } finally {
                    watcher.cancel()
                }
            }
        } finally {
            PowerMonitor.active=false
            PowerMonitor.reasons=""
            PowerMonitor.pending=false
            if (paused) kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                kotlinx.coroutines.withTimeoutOrNull(5000L) { runCatching { setPaused(false) } }
            }
            val end = celsius(context)
            if (end != null) peak = maxOf(peak, end)
            val finalEnergy = if (initialEnergy != null) remainingNwh(context) else null
            val delta = if (initialEnergy != null && finalEnergy != null && initialEnergy > finalEnergy)
                initialEnergy - finalEnergy else null
            val elapsed = android.os.SystemClock.elapsedRealtime() - began
            val high = peak.takeIf { it > 0 }
            android.util.Log.i("H3PERF", "clip_ms=$elapsed start_c=$start peak_c=$high end_c=$end battery_delta_nwh=$delta")
            warnIfHot(peak, ctx, pauseAt)
        }
    }
}
