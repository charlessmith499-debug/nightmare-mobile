package org.nightmare.director

import kotlin.math.exp

/** BiRefNet-lite 512 has a measured ~1.7 GB inference peak on the original
 * Nightmare Mobile's reference phone. Keep ample system headroom on tablets;
 * never use the 1024-pixel export. No new button or mandatory download. */
internal object DirectorMaskPolicy {
    const val MODEL_BYTES = 191_877_254L
    const val MIN_AVAILABLE_RAM = 3_600_000_000L
    private const val STORAGE_RESERVE = 256_000_000L

    fun canUse(availableRam: Long, lowMemory: Boolean, availableStorage: Long, cached: Boolean): Boolean =
        !lowMemory && availableRam >= MIN_AVAILABLE_RAM &&
            (cached || availableStorage >= MODEL_BYTES + STORAGE_RESERVE)

    fun probability(logit: Float): Float {
        require(logit.isFinite())
        return (1.0 / (1.0 + exp(-logit.toDouble()))).toFloat()
    }

    /** A fully blank/solid prediction must not become a fake cutout after
     * arbitrary min/max normalization. Preserve the trained probability. */
    fun usable(probabilities: FloatArray): Boolean =
        probabilities.isNotEmpty() && probabilities.all { it.isFinite() && it in 0f..1f } &&
            probabilities.any { it < .5f } && probabilities.any { it >= .5f }
}
