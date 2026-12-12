package com.abrah.nightmare.npu

/** H3 uses 5 + 17k frames per invocation. Output joins share exactly one guide frame. */
internal object TaraParts {
    data class Section(val first: Int, val visible: Int, val rendered: Int)

    // Keep this stable across runs so completed sections can be resumed even
    // when Android's available memory changes.
    fun renderLimit(perPart: Int, ramBytes: Long): Int =
        if (ramBytes in 1..(12L shl 30)) minOf(perPart, 22) else perPart

    fun guideSize(width: Int, height: Int, detailed: Boolean = false): Pair<Int, Int> {
        val guideWidth = (width / 64 * 32).coerceAtLeast(32)
        val guideHeight = (height / 64 * 32).coerceAtLeast(32)
        val maxEdge = if (detailed) 320.0 else 224.0
        val scale = minOf(1.0, maxEdge / maxOf(guideWidth, guideHeight))
        fun aligned(size: Int) = (kotlin.math.round(size * scale / 32).toInt() * 32).coerceAtLeast(32)
        return aligned(guideWidth) to aligned(guideHeight)
    }

    /** The guide's smaller, aligned raster still represents the whole output canvas. */
    fun guideSpan(sourceWidth: Int, sourceHeight: Int, outputWidth: Int, outputHeight: Int): Pair<Float, Float> {
        val scale = maxOf(sourceWidth.toFloat() / outputWidth, sourceHeight.toFloat() / outputHeight)
        return outputWidth * scale to outputHeight * scale
    }

    fun forSmoke(guideFrames: Int): List<Section> {
        require(guideFrames >= 5) { "The TARA motion guide needs at least five frames." }
        return listOf(Section(first = 0, visible = 5, rendered = 5))
    }

    fun plan(
        guideFrames: Int,
        perPart: Int,
        maxParts: Int?,
        renderLimit: Int = perPart,
        keepPromptBoundaries: Boolean = true,
    ): List<Section> {
        require(guideFrames >= 5) { "The TARA motion guide needs at least five frames." }
        require(perPart in 22..209 && (perPart - 5) % 17 == 0)
        require(maxParts == null || maxParts > 0)
        require(renderLimit in 5..perPart && (renderLimit - 5) % 17 == 0)
        val total = maxParts?.let { minOf(guideFrames.toLong(), 1L + it.toLong() * (perPart - 1)).toInt() }
            ?: guideFrames
        return buildList {
            var partStart = 0
            while (partStart < total) {
                val partEnd = if (keepPromptBoundaries) partStart + minOf(perPart, total - partStart) else total
                var first = partStart
                while (first < partEnd) {
                    val visible = minOf(renderLimit, partEnd - first)
                    val rendered = 5 + (visible - 5).coerceAtLeast(0).let { (it + 16) / 17 } * 17
                    add(Section(first, visible, rendered))
                    if (first + visible == partEnd) break
                    first += visible - 1
                }
                if (partEnd == total) break
                partStart = partEnd - 1
            }
        }
    }
}
