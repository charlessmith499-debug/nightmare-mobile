package com.abrah.nightmare.npu

/** H3 uses 5 + 17k frames per invocation. Output joins share exactly one guide frame. */
internal object TaraParts {
    data class Section(val first: Int, val visible: Int, val rendered: Int)

    fun plan(guideFrames: Int, perPart: Int, maxParts: Int?): List<Section> {
        require(guideFrames >= 5) { "The TARA motion guide needs at least five frames." }
        require(perPart in 22..209 && (perPart - 5) % 17 == 0)
        require(maxParts == null || maxParts > 0)
        val total = maxParts?.let { minOf(guideFrames, perPart + (it - 1) * (perPart - 1)) } ?: guideFrames
        return buildList {
            var first = 0
            while (first < total) {
                val visible = minOf(perPart, total - first)
                val rendered = 5 + (visible - 5).coerceAtLeast(0).let { (it + 16) / 17 } * 17
                add(Section(first, visible, rendered))
                if (first + visible == total) break
                first += visible - 1
            }
        }
    }
}
