package com.abrah.nightmare.npu

import java.io.File
import java.security.MessageDigest

/** Opt-in Ref2VA adapter candidate; never mix two turbo distillations. */
internal object H3Ref2vTurbo {
    const val LEGACY = "ref2v_turbo4.safetensors"
    const val CANDIDATE = "minimax_h3_ref2v_turbo_4step_v1.0_768p_comfyui_bf16.safetensors"
    const val SHA256 = "b4da466e43588004097dfbcde245ccc439c34a26bc997cb76a0b53a1d549ea0d"
    const val URL = "https://huggingface.co/lightx2v/Minimax-h3-Turbo/resolve/30f485e/" + CANDIDATE

    /** The existing video ABI accepts the video shift; audio remains 3 in H3. */
    fun candidateShift(loras: List<Pair<String, Double>>): Double? {
        val v1 = loras.filter {
            File(it.first).name.startsWith("minimax_h3_ref2v_turbo_4step_v1.0", ignoreCase = true)
        }
        require(v1.all { File(it.first).name == CANDIDATE }) {
            "Use the exact verified Ref2VA v1.0 ComfyUI BF16 adapter; renamed or alternate formats are not supported"
        }
        val candidate = v1
        if (candidate.isEmpty()) return null
        require(candidate.size == 1 && candidate.single().second == 1.0) {
            "Ref2VA v1.0 requires exactly one candidate adapter at strength 1.0"
        }
        require(loras.none { File(it.first).name == LEGACY ||
            File(it.first).name.startsWith("minimax_h3_ref2v_turbo_4step_v0.1") }) {
            "Do not combine Ref2VA v1.0 with the legacy four-step turbo adapter"
        }
        return 6.0
    }

    /** Verify the selected file before a render, using a bounded buffer. */
    fun verifyCandidate(file: File): Boolean = file.isFile && file.name == CANDIDATE &&
        runCatching { digest(file) == SHA256 }.getOrDefault(false)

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
