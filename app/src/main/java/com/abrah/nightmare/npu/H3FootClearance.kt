package com.abrah.nightmare.npu

/** Conservative clearance evidence, not a shoe segmentation or a clipping verdict. */
internal object H3FootClearance {
    enum class State { LIKELY_CLEAR, TIGHT, UNKNOWN }
    /** Ankle is the lower of two reliable ankles in original-frame pixels. Scale
     * is an independently measured head height, or a body envelope height when
     * only the existing pose pass is available. Both use the same frame units. */
    fun assess(ankle: Float, scale: Float, frameHeight: Float, headScale: Boolean): State {
        if (!frameHeight.isFinite() || frameHeight <= 0f || !ankle.isFinite() ||
            !scale.isFinite() || scale <= 0f || scale > frameHeight || ankle < 0f || ankle > frameHeight)
            return State.UNKNOWN
        val reserve = (if (headScale) .5f else .08f) * scale + .01f * frameHeight
        return if (frameHeight - ankle >= reserve) State.LIKELY_CLEAR else State.TIGHT
    }
    fun pair(states: List<State>): State = when {
        states.size != 2 -> State.UNKNOWN
        states.any { it == State.TIGHT } -> State.TIGHT
        states.all { it == State.LIKELY_CLEAR } -> State.LIKELY_CLEAR
        else -> State.UNKNOWN
    }
}
