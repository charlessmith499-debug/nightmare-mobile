package com.abrah.nightmare.bridge

/** Admission and native allocation are distinct. The post-launch available
 * memory already accounts for the worker's initial RSS. Leave Android's
 * emergency floor outside the native cap, then round DOWN. The native
 * planner also reserves workspace within that cap and measures each cut.
 * These are experimental budgets, not guaranteed process RSS limits. */
internal object StudioRpcBudget {
    const val MIB=1024L*1024
    const val MIN_AVAILABLE=1792L*MIB
    const val MIN_READY=1536L*MIB
    const val SYSTEM_RESERVE=512L*MIB
    const val MAX_NATIVE=2048L*MIB
    private const val QUARTER_GIB=256L*MIB
    fun canProbe(available:Long)=available>=MIN_AVAILABLE
    fun canReady(available:Long)=available>=MIN_READY
    fun conservativeBytes(probe:Long,ready:Long):Long? {
        if(!canProbe(probe) || !canReady(ready))return null
        return (minOf(probe,ready)-SYSTEM_RESERVE).coerceAtMost(MAX_NATIVE)
    }
    /** The worker's published cap is authoritative, even when the phone's
     * earlier probe saw more available memory. Reject missing, malformed or
     * unaligned caps rather than guessing. */
    fun agreedBytes(probe:Long,ready:Long,workerCap:Long):Long? {
        if(workerCap !in QUARTER_GIB..MAX_NATIVE || workerCap%QUARTER_GIB!=0L)return null
        val local=conservativeBytes(probe,ready) ?: return null
        return (minOf(local,workerCap)/QUARTER_GIB)*QUARTER_GIB
    }
    fun gibFloor(bytes:Long):Double =
        (bytes.coerceAtLeast(0)/QUARTER_GIB)/4.0
}
