package com.abrah.nightmare

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager

internal object PowerMonitor {
    fun settings(ctx: Context) = ctx.getSharedPreferences("render-power", Context.MODE_PRIVATE)
    @Volatile var charge = -1
    @Volatile var charging = false
    @Volatile var reasons = ""
    @Volatile var active = false
    @Volatile var progress = ""
    @Volatile var pending = false

    fun manual(ctx: Context) = settings(ctx).getBoolean("manual",false)
    fun percent(ctx: Context): Int {
        val b = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return -1
        val level = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = b.getIntExtra(BatteryManager.EXTRA_SCALE, 0)
        val status = b.getIntExtra(BatteryManager.EXTRA_STATUS,-1)
        charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        return if (scale > 0 && level in 0..scale) (level * 100L / scale).toInt() else -1
    }

    @Synchronized fun held(ctx: Context): Boolean {
        val prefs = settings(ctx)
        val old = prefs.getBoolean("held", false)
        charge=percent(ctx)
        val next = Recharge.held(old, prefs.getBoolean("enabled", true),charge,
            prefs.getInt("pause", 10), prefs.getInt("resume", 100))
        if (old != next) prefs.edit().putBoolean("held", next).apply()
        return next
    }
}
