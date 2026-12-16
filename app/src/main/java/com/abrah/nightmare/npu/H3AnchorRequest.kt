package com.abrah.nightmare.npu

/** Request-scoped experiment, separate from model/backend identity. */
internal object H3AnchorRequest {
    const val PARAM = "experimental_continuation_anchor"
    const val ALIAS = "h3_anchor_euler_v1"
    const val CACHE = "h3_native_anchor=v1_025"
    fun enabled(value: String?, reference: Boolean, parts: Int, sampler: String, steps: Int,
        customSigmas: Boolean): Boolean = value == "true" && reference && parts > 1 &&
        sampler == "euler" && steps == 4 && !customSigmas
    fun sampler(base: String, enabled: Boolean, part: Int, start: Boolean,
        tracking: Boolean): String = if (enabled && part > 0 && start && tracking &&
        base == "euler") ALIAS else base
    fun cacheTag(enabled: Boolean): String? = CACHE.takeIf { enabled }
    fun isEuler(method: String): Boolean = method == "euler" || method == ALIAS
}
