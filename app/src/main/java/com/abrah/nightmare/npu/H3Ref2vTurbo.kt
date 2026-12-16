package com.abrah.nightmare.npu

import java.io.File
import java.security.MessageDigest

/** Pinned Ref2VA adapter identities; the model catalog supplies Fusion Lite by default. */
internal object H3Ref2vTurbo {
    const val LEGACY = "ref2v_turbo4.safetensors"
    const val CANDIDATE = "minimax_h3_ref2v_turbo_4step_v1.0_768p_comfyui_bf16.safetensors"
    const val SHA256 = "b4da466e43588004097dfbcde245ccc439c34a26bc997cb76a0b53a1d549ea0d"
    const val URL = "https://huggingface.co/lightx2v/Minimax-h3-Turbo/resolve/30f485ed874aa44c8183348ad361c5eabad318da/" + CANDIDATE
    const val FUSION = "minimax_h3_ref2v_turbo_fusion_4step_v1.0_lite_r32_pruned_comfyui.safetensors"
    const val FUSION_BYTES = 818_925_468L
    const val FUSION_SHA256 = "fc088567ba9452137a3d91007b92aa2e045bfe79325f881f8da50d74a620df81"
    const val FUSION_URL = "https://huggingface.co/lightx2v/Minimax-H3-Turbo-Fusion/resolve/660ce29d8082a504bc14bf6b7299e60441c05633/pruned/" + FUSION

    data class Adapter(val name: String, val sha256: String, val url: String, val shift: Double)
    private val adapters = listOf(
        Adapter(CANDIDATE, SHA256, URL, 6.0),
        Adapter(FUSION, FUSION_SHA256, FUSION_URL, 12.0),
    )
    fun byName(name: String): Adapter? = adapters.firstOrNull { it.name == name }
    fun isPinned(name: String, url: String, hash: String?): Boolean =
        byName(name)?.let { it.url == url && it.sha256 == hash } == true

    fun selected(loras: List<Pair<String, Double>>): Adapter? {
        val entries = loras.filter {
            val name = File(it.first).name
            name.startsWith("minimax_h3_ref2v_turbo_4step_v1.0", ignoreCase = true) ||
                name.startsWith("minimax_h3_ref2v_turbo_fusion", ignoreCase = true)
        }
        require(entries.all { byName(File(it.first).name) != null }) {
            "Use an exact supported four-step Ref2VA adapter; alternate formats, aliases and eight-step Fusion are unsupported"
        }
        if (entries.isEmpty()) return null
        require(entries.size == 1 && entries.single().second == 1.0) {
            "Select exactly one Ref2VA candidate at strength 1.0"
        }
        require(loras.none {
            val name = File(it.first).name
            name.equals(LEGACY, ignoreCase = true) ||
                name.startsWith("minimax_h3_ref2v_turbo_4step_v0.1", ignoreCase = true) ||
                name.startsWith("minimax_h3_ref2v_turbo_8step", ignoreCase = true)
        }) { "Do not combine Ref2VA turbo distillations" }
        return byName(File(entries.single().first).name)
    }

    fun candidateShift(loras: List<Pair<String, Double>>): Double? = selected(loras)?.shift

    fun verifyCandidate(file: File): Boolean = file.isFile &&
        byName(file.name)?.let { adapter ->
            runCatching { digest(file) == adapter.sha256 }.getOrDefault(false)
        } == true

    private fun digest(file: File): String {
        val hash = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered(128 * 1024).use { stream ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                hash.update(buffer, 0, count)
            }
        }
        return hash.digest().joinToString("") { "%02x".format(it) }
    }
}
