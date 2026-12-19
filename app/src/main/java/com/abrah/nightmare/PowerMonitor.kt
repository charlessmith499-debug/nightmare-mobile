package com.abrah.nightmare

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager

internal object PowerMonitor {
    fun settings(ctx: Context) = ctx.getSharedPreferences("render-power", Context.MODE_PRIVATE)
    fun percent(ctx: Context): Int {
        val b = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return -1
        val level = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = b.getIntExtra(BatteryManager.EXTRA_SCALE, 0)
        return if (scale > 0 && level in 0..scale) (level * 100L / scale).toInt() else -1
    }

    // Persist only transitions so a restart at partial charge keeps the hold.
    @Synchronized fun held(ctx: Context): Boolean {
        val prefs = settings(ctx)
        val old = prefs.getBoolean("held", false)
        val enabled = prefs.getBoolean("enabled", true)
        val next = Recharge.held(old, enabled, if (enabled) percent(ctx) else -1,
            prefs.getInt("pause", 10), prefs.getInt("resume", 100))
        if (old != next) prefs.edit().putBoolean("held", next).apply()
        return next
    }
}
