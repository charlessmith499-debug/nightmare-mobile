package com.abrah.nightmare.npu

/** Opt-in replacements for a controlled comparison against the reference renderer. */
data class TaraRenderOptions(
    val lightweightDecoder: Boolean = false,
    val skipAudioDecode: Boolean = false,
    val nativeAttentionMask: Boolean = false,
    val subjectBoxes: List<Float>? = null,
) {
    internal fun checkpointSuffix(): String {
        val flags = listOf(lightweightDecoder, skipAudioDecode, nativeAttentionMask)
        if (flags.none { it }) return ""
        return "/mobile-v1/" + flags.joinToString("") { if (it) "1" else "0" }
    }

    internal fun diagnosticLabel(): String =
        "Decoder ${if (lightweightDecoder) "TAEH3" else "H3 VAE"} · " +
            "audio VAE ${if (skipAudioDecode) "skipped" else "enabled"} · " +
            "attention ${if (nativeAttentionMask) "native mask requested" else "compact"}"
}
