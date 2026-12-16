package com.abrah.nightmare.npu

/** Candidate policy: head evidence is not proof of full-body visibility. */
internal object H3HeadAcceptance {
    enum class Decision { ACCEPT, RETRY, REVIEW, BASELINE }
    data class Evidence(val state: H3HeadTemporal.State, val fullBodyVerified: Boolean)

    fun decide(frames: List<Evidence>, complete: Boolean, closeUp: Boolean,
        baselineRejected: Boolean, endpointVerified: Boolean): Decision {
        if (closeUp || !complete || frames.isEmpty()) return Decision.BASELINE
        var edgeRun = 0
        for (frame in frames) {
            edgeRun = if (frame.state == H3HeadTemporal.State.EDGE_RISK) edgeRun + 1 else 0
            if (edgeRun >= 3) return Decision.RETRY
        }
        if (edgeRun >= 2) return Decision.RETRY
        if (frames.any { it.state == H3HeadTemporal.State.EDGE_RISK }) return Decision.BASELINE
        val allVerified = frames.all { it.fullBodyVerified &&
            (it.state == H3HeadTemporal.State.POSE_PAIR || it.state == H3HeadTemporal.State.HEAD_PAIR) }
        if (allVerified && endpointVerified) return Decision.ACCEPT
        if (!baselineRejected) return Decision.BASELINE
        if (frames.any { it.state == H3HeadTemporal.State.HEAD_PAIR } &&
            frames.none { it.state == H3HeadTemporal.State.UNKNOWN }) return Decision.REVIEW
        return Decision.BASELINE
    }
}
