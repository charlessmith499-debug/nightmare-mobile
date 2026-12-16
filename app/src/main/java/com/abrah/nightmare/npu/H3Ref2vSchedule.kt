package com.abrah.nightmare.npu

import java.io.File

/** The training grid is endpoint-exclusive: four evaluations, then sigma zero. */
internal object H3Ref2vSchedule {
    data class Recipe(val videoShift: Double, val audioShift: Double = 3.0) {
        val sigmas: List<Double> get() = grid(videoShift)
        val audioSigmas: List<Double> get() = grid(audioShift)
    }

    fun grid(shift: Double): List<Double> {
        require(shift.isFinite() && shift > 0)
        return (0..4).map { i ->
            val q = 1.0 - i / 4.0
            shift * q / (1.0 + (shift - 1.0) * q)
        }
    }

    fun forLoras(loras: List<Pair<String, Double>>): Recipe? {
        H3Ref2vTurbo.candidateShift(loras)?.let { return Recipe(it) }
        val legacy = loras.filter { File(it.first).name == H3Ref2vTurbo.LEGACY }
        if (legacy.isEmpty()) return null
        require(legacy.size == 1 && legacy.single().second == 1.0) {
            "The built-in H3 Ref2VA turbo requires exactly one legacy adapter at strength 1.0"
        }
        return Recipe(12.0)
    }
}
