package com.abrah.nightmare.npu

/** Seed policy is independent of shot identity, filenames, and continuation frames. */
object H3ShotSeeds {
    const val PARAM = "shot_seed_strategy"
    const val SEQUENTIAL = "Sequential"
    const val FIXED = "Fixed"
    const val RANDOM = "Random"
    val OPTIONS = listOf(SEQUENTIAL, FIXED, RANDOM)

    fun policy(value: String?): String = OPTIONS.firstOrNull { it.equals(value, ignoreCase = true) } ?: SEQUENTIAL

    /** Random uses a deterministic per-shot stream derived from the run's resolved seed.
     * Reopening a checkpoint never re-rolls unfinished shots. Shot one always uses the base. */
    fun seed(base: Long, index: Int, strategy: String): Long {
        require(index >= 0)
        if (index == 0) return base
        return when (policy(strategy)) {
            FIXED -> base
            RANDOM -> 1L + java.util.Random(base xor (index.toLong() * -7046029254386353131L)).nextInt(Int.MAX_VALUE - 1)
            else -> base + index
        }
    }

    /** One alternate noise seed for the failed shot only; fixed is the normal-attempt policy. */
    fun retry(initial: Long): Long {
        val next = initial + 1000003L
        return if (next == 0L) 1L else next
    }
}
