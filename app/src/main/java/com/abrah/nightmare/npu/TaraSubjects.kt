package com.abrah.nightmare.npu

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln

/** A pair of guide tracks, ordered once by their first clear appearance. */
internal class TaraSubjects {
    data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val x get() = (left + right) * 0.5f
        val y get() = (top + bottom) * 0.5f
        val area get() = (right - left) * (bottom - top)

        fun intersect(other: Box): Float =
            (minOf(right, other.right) - maxOf(left, other.left)).coerceAtLeast(0f) *
                (minOf(bottom, other.bottom) - maxOf(top, other.top)).coerceAtLeast(0f)

        fun blend(other: Box, t: Float): Box = Box(
            left + (other.left - left) * t, top + (other.top - top) * t,
            right + (other.right - right) * t, bottom + (other.bottom - bottom) * t,
        )

        fun appendTo(out: MutableList<Float>) {
            out.add(left); out.add(top); out.add(right); out.add(bottom)
        }
    }

    private data class PairAt(val frame: Int, val first: Box, val second: Box)
    private val samples = sortedMapOf<Int, PairAt?>()
    private var last: PairAt? = null
    private var previous: PairAt? = null
    val anchoredSamples get() = samples.values.count { it != null }

    fun sample(frame: Int, detected: List<Box>) {
        val ordered = order(frame, detected)
        if (ordered != null) {
            previous = last
            last = ordered
        }
        samples[frame] = ordered
    }

    private fun order(frame: Int, detected: List<Box>): PairAt? {
        if (detected.size != 2) return null
        val (a, b) = detected
        if (minOf(a.area, b.area) < 0.012f ||
            a.intersect(b) > 0.60f * minOf(a.area, b.area)) return null

        val prior = last
        if (prior == null) {
            if (abs(a.x - b.x) < 0.07f) return null
            return if (a.x < b.x) PairAt(frame, a, b) else PairAt(frame, b, a)
        }
        // Avoid reassigning identities after a cut, a long occlusion, or an entrance.
        val gap = frame - prior.frame
        if (gap !in 1..(STRIDE * 3)) return null
        val older = previous
        val dt = if (older == null) 0f else (gap.toFloat() / (prior.frame - older.frame)).coerceAtMost(2f)
        fun cost(candidate: Box, recent: Box, earlier: Box?): Float {
            val dx = candidate.x - recent.x - (recent.x - (earlier?.x ?: recent.x)) * dt
            val dy = candidate.y - recent.y - (recent.y - (earlier?.y ?: recent.y)) * dt
            return hypot(dx, dy) + 0.06f * abs(ln(candidate.area / recent.area))
        }
        val straight = cost(a, prior.first, older?.first) + cost(b, prior.second, older?.second)
        val crossed = cost(b, prior.first, older?.first) + cost(a, prior.second, older?.second)
        if (minOf(straight, crossed) > 0.38f || abs(straight - crossed) < 0.045f) return null
        return if (straight < crossed) PairAt(frame, a, b) else PairAt(frame, b, a)
    }

    fun section(section: TaraParts.Section): List<Float>? {
        val out = ArrayList<Float>(section.rendered * 8)
        var hasTracks = false
        val frames = samples.keys.toList()
        repeat(section.rendered) { offset ->
            val frame = section.first + minOf(offset, section.visible - 1)
            val found = frames.binarySearch(frame)
            val match = if (found >= 0) samples[frame] else {
                val next = -found - 1
                val before = frames.getOrNull(next - 1)?.let { samples[it] }
                val after = frames.getOrNull(next)?.let { samples[it] }
                if (before != null && after != null && after.frame - before.frame <= STRIDE) {
                    val t = (frame - before.frame).toFloat() / (after.frame - before.frame)
                    PairAt(frame, before.first.blend(after.first, t), before.second.blend(after.second, t))
                } else null
            }
            if (match == null) repeat(8) { out.add(0f) }
            else {
                hasTracks = true
                match.first.appendTo(out)
                match.second.appendTo(out)
            }
        }
        return out.takeIf { hasTracks }
    }

    companion object {
        const val STRIDE = 6
    }
}
