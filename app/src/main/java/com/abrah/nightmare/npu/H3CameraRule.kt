package com.abrah.nightmare.npu

/** Rebuild camera guidance for the current shot, rather than inheriting a prior shot's rule. */
internal object H3CameraRule {
    const val MARKER = "Camera framing priority:"
    private val generatedLine = Regex("(?m)^[ \\t]*Camera framing priority:[^\\r\\n]*(?:\\r?\\n|$)")
    fun strip(prompt: String): String = generatedLine.replace(prompt, "")

    // Concrete composition target, not a hard crop or a mathematical guarantee.
    const val WIDE_CLEARANCE = "Compose slightly wider: the people occupy about three quarters of the image height, with visible ground beneath every shoe and open space above their heads. Keep the entire moving group and extended limbs inside the side margins."
    const val TRACK_PAIR = "Smoothly follow the combined centre horizontally and vertically, pulling back before a step or turn reaches an edge."
    const val DIRECTED = "Preserve the requested camera path and timing; choose a wide enough composition to retain the moving group."

    fun wide(people: String, tracking: Boolean = true): String =
        "$MARKER $people remain visible together, normally from head to toe. " +
        "Keep their combined bounding area within generous headroom, footroom and side margins. $WIDE_CLEARANCE " +
        (if (tracking) TRACK_PAIR else DIRECTED) + " Honor deliberate shot-specific camera direction; never zoom early into a later requested close-up. " +
        "If an incidental object is released, let it leave the frame while the camera stays with the people. " +
        "End with the principal people visible. Keep the action and soundtrack unchanged."

    /** Never infer a missing person from horizontal data alone. Use the signal only to target a retry. */
    fun feedback(horizontal: String?, direction: String?, closeUp: Boolean): String = when {
        closeUp -> ""
        horizontal == "EDGE_RISK" && direction == "LEFT" ->
            " Counter leftward subject drift: track the shared centre toward the left as the people move, with space on both sides."
        horizontal == "EDGE_RISK" && direction == "RIGHT" ->
            " Counter rightward subject drift: track the shared centre toward the right as the people move, with space on both sides."
        horizontal == "EDGE_RISK" ->
            " Track the shared centre smoothly and widen before the people reach either side of the frame."
        horizontal == "NO_EDGE_EVIDENCE" ->
            " Keep the existing horizontal composition; retain both distinct people through turns and overlap, with headroom and footroom."
        else -> ""
    }
}
