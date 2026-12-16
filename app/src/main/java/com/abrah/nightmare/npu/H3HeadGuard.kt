package com.abrah.nightmare.npu

/** Conservative eligibility for the optional CPU head pass, independent of Android APIs. */
internal object H3HeadGuard {
    const val MIN_FREE_BYTES = 2L * 1024 * 1024 * 1024
    enum class Reason { READY, CANCELLED, BACKEND_RESIDENT, BRIDGE_UNVERIFIED, LOW_MEMORY, TEMPERATURE_UNKNOWN, WARM }
    /** A paired session is not automatically unsafe. Media-only work may be idle;
     * any RPC participation remains unverified until the whole bridge job releases. */
    fun bridgeIdle(paired: Boolean, rpcUsed: Boolean, previewPending: Boolean,
        paused: Boolean, cooling: Boolean): Boolean =
        !paired || (!rpcUsed && !previewPending && !paused && !cooling)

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
