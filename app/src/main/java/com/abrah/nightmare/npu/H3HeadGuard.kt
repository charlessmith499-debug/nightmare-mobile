package com.abrah.nightmare.npu

/** Conservative eligibility for the optional CPU head pass, independent of Android APIs. */
internal object H3HeadGuard {
    const val MIN_FREE_BYTES = 2L * 1024 * 1024 * 1024
    enum class Reason { READY, CANCELLED, BACKEND_RESIDENT, BRIDGE_UNVERIFIED, LOW_MEMORY, TEMPERATURE_UNKNOWN, WARM }
    fun check(cancelled: Boolean, backendReleased: Boolean, bridgeReleased: Boolean,
        availableBytes: Long, lowMemory: Boolean, temperature: Double?): Reason = when {
        cancelled -> Reason.CANCELLED
        !backendReleased -> Reason.BACKEND_RESIDENT
        !bridgeReleased -> Reason.BRIDGE_UNVERIFIED
        lowMemory || availableBytes < MIN_FREE_BYTES -> Reason.LOW_MEMORY
        temperature == null || !temperature.isFinite() || temperature < 0 -> Reason.TEMPERATURE_UNKNOWN
        temperature > 40.0 -> Reason.WARM
        else -> Reason.READY
    }
}
