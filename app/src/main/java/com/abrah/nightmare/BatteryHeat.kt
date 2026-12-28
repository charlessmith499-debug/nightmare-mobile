package com.abrah.nightmare

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import com.abrah.nightmare.canvas.DirectorSafetyHold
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
object BatteryHeat {

    const val WARN_AT = 40.0
    /** ⭐ The default pause; Settings moves it to 40 or 50 ([Prefs.heatPauseAt]). */
    const val PAUSE_AT = 45.0

    /** It carries on this much cooler, a gap so it never flaps. */
    const val RESUME_GAP = 5.0

    fun resumeAt(pauseAt: Double) = pauseAt - RESUME_GAP
    private const val POLL_MS = 10_000L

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

    /** Use Android's battery-low policy rather than a new percentage setting. */
    private fun batteryLow(context: Context): Boolean? = runCatching {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        if (intent.hasExtra(BatteryManager.EXTRA_BATTERY_LOW))
            intent.getBooleanExtra(BatteryManager.EXTRA_BATTERY_LOW, false) else null
    }.getOrNull()

    /** An unattended Director calendar must wait before model launch and before
     * each new native request, with no new low-battery percentage threshold. */
    suspend fun awaitDirectorReady(context: Context, ctx: NodeCtx, heatChanged: (Boolean) -> Unit,
                                  lowBatteryChanged: (Boolean) -> Unit) {
        val pauseAt = Prefs.heatPauseAt.toDouble()
        var hold = DirectorSafetyHold()
        try {
            while (true) {
                val next = hold.update(Prefs.heatPause, celsius(context), pauseAt, resumeAt(pauseAt),
                    true, batteryLow(context))
                if (next.cooling != hold.cooling) {
                    heatChanged(next.cooling)
                    if (next.cooling) ctx.warn("Director waiting for battery to cool to ${format(resumeAt(pauseAt))} °C")
                }
                if (next.lowBattery != hold.lowBattery) {
                    lowBatteryChanged(next.lowBattery)
                    if (next.lowBattery) ctx.warn("Director waiting for Android's low-battery warning to clear")
                }
                hold = next
                if (!hold.paused) return
                delay(POLL_MS)
            }
        } finally {
            heatChanged(false)
            lowBatteryChanged(false)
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
        setPaused: suspend (Boolean) -> Unit,
        pauseAt: Double = Prefs.heatPauseAt.toDouble(),
        pauseChanged: (Boolean) -> Unit = {},
        directorLowBattery: Boolean = false,
        lowBatteryChanged: (Boolean) -> Unit = {},
        render: suspend () -> T,
    ): T {
        val start = warnIfWarm(context, ctx)
        var peak = start ?: 0.0
        var hold = DirectorSafetyHold()
        var backendPaused = false
        return try {
            coroutineScope {
                val watcher = launch {
                    while (true) {
                        delay(POLL_MS)
                        val c = celsius(context)
                        if (c != null) peak = maxOf(peak, c)
                        val next = hold.update(pause, c, pauseAt, resumeAt(pauseAt), directorLowBattery,
                            if (directorLowBattery) batteryLow(context) else null)
                        if (next.cooling && !hold.cooling && c != null) {
                            ctx.warn(ctx.text(R.string.run_heat_paused,
                                "Paused: the battery is at %1\$s °C. The clip carries on when it cools to %2\$s °C",
                                format(c), format(resumeAt(pauseAt))))
                        }
                        if (next.lowBattery && !hold.lowBattery)
                            ctx.warn("Director paused: Android reports low battery. Rendering resumes when the warning clears.")
                        if (hold.paused && !next.paused) ctx.say("  battery safeguards cleared: carrying on")
                        // Retry unpause if the previous request failed; clearing
                        // one reason must not release the other safety hold.
                        if (next.paused) {
                            // A lost response does not prove the native pause
                            // failed. Remember the need for a future release.
                            backendPaused = true
                            runCatching { setPaused(true) }
                        } else if (backendPaused || hold.paused) {
                            backendPaused = !runCatching { setPaused(false) }.isSuccess
                        }
                        if (next.cooling != hold.cooling) pauseChanged(next.cooling)
                        if (next.lowBattery != hold.lowBattery) lowBatteryChanged(next.lowBattery)
                        hold = next
                    }
                }
                try {
                    render()
                } finally {
                    watcher.cancel()
                }
            }
        } finally {
            if (hold.paused || backendPaused) runCatching { setPaused(false) }
            if (hold.cooling) pauseChanged(false)
            if (hold.lowBattery) lowBatteryChanged(false)
            warnIfHot(peak, ctx, pauseAt)
        }
    }
}
