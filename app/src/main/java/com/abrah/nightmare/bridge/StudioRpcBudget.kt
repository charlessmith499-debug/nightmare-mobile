package com.abrah.nightmare.bridge

/** Budget from two observations; never increase it after worker launch.
 * Native H3 separately reserves 2 GiB for workspace/activations and enforces
 * live per-cut capacity checks. This is not shared physical RAM. */
internal object StudioRpcBudget {
    const val MIN_AVAILABLE=3L*1024*1024*1024
    private const val QUARTER_GIB=256L*1024*1024
    fun conservativeBytes(probe:Long,ready:Long):Long? =
        minOf(probe,ready).takeIf{it>=MIN_AVAILABLE}
    fun gibFloor(bytes:Long):Double =
        (bytes.coerceAtLeast(0)/QUARTER_GIB)/4.0
}
