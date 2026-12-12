package com.abrah.nightmare.npu

internal enum class TaraAudio(val label: String) {
    GUIDE("Original guide"),
    SILENT("Silent"),
    GENERATED("Generated");

    val skipDecode get() = this != GENERATED

    companion object {
        fun read(label: String?, legacySilent: Boolean): TaraAudio =
            entries.firstOrNull { it.label == label } ?: if (legacySilent) SILENT else GUIDE
    }
}
