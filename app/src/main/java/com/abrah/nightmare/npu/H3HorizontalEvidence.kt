package com.abrah.nightmare.npu

/** Horizontal evidence only. A merged interior detection never verifies two people. */
internal object H3HorizontalEvidence {
    data class Observation(val frame: Int, val left: Float, val right: Float) {
        val center: Float get() = (left + right) * .5f
    }
    enum class Status { EDGE_RISK, NO_EDGE_EVIDENCE, UNKNOWN }
    enum class Direction { LEFT, RIGHT }
    data class Warning(val frame: Int, val direction: Direction)
    data class Result(val status: Status, val firstWarning: Warning?)

    fun assess(samples: List<Observation?>, fps: Int): Result {
        require(fps > 0)
        val history = ArrayList<Observation>(4)
        var firstWarning: Warning? = null
        var edgeRun = 0
        var edgeSeen = false
        var unknown = false
        var previous = -1
        for (s in samples) {
            if (s == null || s.frame <= previous || !s.left.isFinite() || !s.right.isFinite() ||
                s.left !in 0f..1f || s.right !in 0f..1f || s.left >= s.right) {
                history.clear(); edgeRun = 0; unknown = true; continue
            }
            // Sparse/discontinuous observations cannot establish continuous movement.
            if (previous >= 0 && (s.frame - previous).toFloat() / fps > .4f) {
                history.clear(); edgeRun = 0; unknown = true
            }
            previous = s.frame
            val edge = s.left <= .05f || s.right >= .95f
            if (edge) edgeSeen = true
            edgeRun = if (edge) edgeRun + 1 else 0
            if (history.size == 4) history.removeAt(0)
            history.add(s)
            if (firstWarning == null && history.size == 4) {
                val dt = (s.frame - history[0].frame).toFloat() / fps
                if (dt in .4f.. .8f) {
                    val v = (s.center - history[0].center) / dt
                    val shifts = history.zipWithNext { a, b -> b.center - a.center }
                    if (v < -.072f && shifts.all { it < 0f } && s.left + v * .625f < .05f)
                        firstWarning = Warning(s.frame, Direction.LEFT)
                    else if (v > .072f && shifts.all { it > 0f } && s.right + v * .625f > .95f)
                        firstWarning = Warning(s.frame, Direction.RIGHT)
                }
            }
        }
        val status = when {
            edgeRun >= 2 -> Status.EDGE_RISK
            samples.isEmpty() || unknown || edgeSeen -> Status.UNKNOWN
            else -> Status.NO_EDGE_EVIDENCE
        }
        return Result(status, firstWarning)
    }
}
