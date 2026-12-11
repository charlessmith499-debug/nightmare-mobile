package com.abrah.nightmare

internal class ThermalPolicy(
    private val batteryLimit: Double?,
    private val batteryRecovery: Double? = batteryLimit?.minus(RESUME_GAP),
) {
    enum class Cause { BATTERY, ANDROID }
    data class Reading(val battery: Double?, val androidStatus: Int?, val headroom: Float?, val charging: Boolean)
    data class Decision(val reasons: Set<Cause>, val cpuThreads: Int, val restMs: Int) {
        val paused get() = reasons.isNotEmpty()

        fun holdLabel() = when {
            Cause.ANDROID in reasons && Cause.BATTERY in reasons -> "Cooling · Android and battery"
            Cause.ANDROID in reasons -> "Cooling · Android thermal status"
            Cause.BATTERY in reasons -> "Cooling · battery"
            else -> "Waiting at thermal checkpoint"
        }
    }

    private var batteryHeld = false
    private var androidHeld = false
    private var healthySamples = 0
    private var previousBattery: Double? = null
    private var previousHeadroom: Float? = null
    private var tier = 0

    fun update(reading: Reading): Decision {
        val status = reading.androidStatus
        val battery = reading.battery
        val previous = previousBattery
        val rising = battery != null && previous != null && battery - previous >= 0.09
        val forecastRising = reading.headroom?.let { current -> previousHeadroom?.let { current > it } } == true
        previousBattery = battery
        previousHeadroom = reading.headroom
        if (status != null && status >= CRITICAL) androidHeld = true
        if (batteryLimit != null && battery != null && battery >= batteryLimit) batteryHeld = true
        val wasHeld = batteryHeld || androidHeld
        val coolBattery = !batteryHeld || (battery != null && batteryRecovery != null && battery <= batteryRecovery)
        val coolSystem = !androidHeld || (status != null && status <= MODERATE)
        if (wasHeld && coolBattery && coolSystem && !rising) healthySamples++ else healthySamples = 0
        if (healthySamples >= 2) {
            batteryHeld = false
            androidHeld = false
        }
        val batteryNearLimit = batteryLimit != null && battery != null && battery >= batteryLimit - RESUME_GAP
        val severeForecast = reading.headroom?.let { it >= 1f } == true
        val warmingWhilePowered = reading.charging && (rising || forecastRising)
        val earlyRecovery = batteryNearLimit && warmingWhilePowered
        val needsTier = when {
            batteryHeld || androidHeld || wasHeld || (status != null && status >= SEVERE) || severeForecast || earlyRecovery -> 2
            (status != null && status >= MODERATE) || (batteryNearLimit && rising) ||
                warmingWhilePowered -> 1
            else -> 0
        }
        tier = if (needsTier < tier) tier - 1 else needsTier
        val reasons = buildSet {
            if (batteryHeld) add(Cause.BATTERY)
            if (androidHeld) add(Cause.ANDROID)
        }
        return when (tier) {
            2 -> Decision(reasons, cpuThreads = 2, restMs = 180)
            1 -> Decision(reasons, cpuThreads = 4, restMs = 60)
            else -> Decision(reasons, cpuThreads = 0, restMs = 0)
        }
    }

    companion object {
        const val MODERATE = 2
        const val SEVERE = 3
        const val CRITICAL = 4
        const val RESUME_GAP = 2.0

        fun statusLabel(value: Int?): String = when (value) {
            0 -> "None"
            1 -> "Light"
            MODERATE -> "Moderate"
            SEVERE -> "Severe"
            CRITICAL -> "Critical"
            5 -> "Emergency"
            6 -> "Shutdown"
            else -> "Unavailable"
        }
    }
}
