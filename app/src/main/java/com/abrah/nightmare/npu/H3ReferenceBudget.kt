package com.abrah.nightmare.npu

import kotlin.math.floor
import kotlin.math.sqrt

/**
 * Bound the aggregate spatial footprint of independent H3 references.
 * This is an input-token budget, not a prediction of NPU allocator success.
 * In a two-character, one-guide job, favor character detail within the same cap.
 * Other role combinations retain the previous allocation.
 */
object H3ReferenceBudget {
    data class Shape(val width: Int, val height: Int) {
        val pixels: Long get() = width.toLong() * height
    }

    const val MAX_SIDE = 512
    private const val GRID = 32
    private const val MAX_TOTAL_PIXELS = 2L * MAX_SIDE * MAX_SIDE

    fun totalPixels(outputWidth: Int, outputHeight: Int): Long {
        require(outputWidth >= GRID && outputHeight >= GRID)
        return minOf(outputWidth.toLong() * outputHeight, MAX_TOTAL_PIXELS)
    }

    fun allocate(outputWidth: Int, outputHeight: Int, identity: List<Boolean>,
                 sources: List<Shape>): List<Shape> {
        require(sources.size in 1..4 && identity.size == sources.size)
        val budget = totalPixels(outputWidth, outputHeight)
        require(budget >= sources.size * GRID.toLong() * GRID)
        // A/B candidate: spend more of the existing budget on two identities.
        // Do not change the output size, reference count, maximum side or total cap.
        val baseline = allocateWeighted(budget, identity, sources, 2)
        if (identity.size != 3 || identity.count { it } != 2) return baseline
        val candidate = allocateWeighted(budget, identity, sources, 3)
        // Grid rounding and source-size limits can consume the entire nominal gain.
        // In that case, keep the guide at its original resolution.
        val gainsIdentityDetail = identity.indices.any { identity[it] && candidate[it].pixels > baseline[it].pixels }
        val losesIdentityDetail = identity.indices.any { identity[it] && candidate[it].pixels < baseline[it].pixels }
        return if (gainsIdentityDetail && !losesIdentityDetail) candidate else baseline
    }

    private fun allocateWeighted(budget: Long, identity: List<Boolean>,
                                 sources: List<Shape>, characterWeight: Int): List<Shape> {
        val weights = identity.map { if (it) characterWeight else 1 }
        val reserved = sources.size * GRID.toLong() * GRID
        val remaining = budget - reserved
        return sources.mapIndexed { i, src ->
            require(src.width > 0 && src.height > 0)
            val cap = GRID.toLong() * GRID + remaining * weights[i] / weights.sum()
            val factor = minOf(1.0, MAX_SIDE.toDouble() / maxOf(src.width, src.height),
                sqrt(cap.toDouble() / src.pixels))
            fun grid(v: Double): Int = (floor(v / GRID).toInt() * GRID).coerceIn(GRID, MAX_SIDE)
            var w = grid(src.width * factor)
            var h = grid(src.height * factor)
            // Very thin sources may hit the grid floor. Never exceed their share.
            while (w.toLong() * h > cap) {
                if (w >= h && w > GRID) w -= GRID
                else if (h > GRID) h -= GRID
                else error("Reference budget cannot hold one spatial token")
            }
            Shape(w, h)
        }.also { require(it.sumOf(Shape::pixels) <= budget) }
    }
}
