package com.abrah.nightmare.npu

import java.io.File

internal object TaraSampling {
    const val DMD = "minimax_h3_dmd_ref2va_8step_turbo_pruned.safetensors"
    private const val STOCK = "minimax_h3_ref2v_turbo_4step_v0.1_comfyui_bf16.safetensors"

    fun usesDmd(adapters: List<Pair<String, Double>>): Boolean =
        adapters.any { (path, strength) -> File(path).name == DMD && strength > 0 }

    fun withoutStockTurbo(adapters: List<Pair<String, Double>>, bundledName: String): List<Pair<String, Double>> =
        adapters.filterNot { (path, _) ->
            val name = File(path).name
            name == STOCK || name == bundledName
        }

    // Comfy's simple scheduler samples every 125th entry in H3's
    // 1,000-entry flow schedule. H3 uses a video flow shift of 12.
    val dmdSigmas: List<Double> = List(8) { i ->
        val t = (1000 - 125 * i) / 1000.0
        12.0 * t / (1.0 + 11.0 * t)
    } + 0.0
}
