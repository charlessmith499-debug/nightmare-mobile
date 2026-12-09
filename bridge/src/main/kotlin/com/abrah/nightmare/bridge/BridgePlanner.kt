package com.abrah.nightmare.bridge

/** Pure scheduling core. No network, Android APIs, media or model execution. */
internal object BridgePlanner {
    const val PROTOCOL = 1
    enum class Stage { FRAME_DETECTION, FORWARD_TRACK, REVERSE_TRACK, RECONCILE, WAN_RENDER }
    data class Device(val id: String, val protocol: Int, val modelFingerprint: String,
        val freeMiB: Long, val framesPerSecond: Double, val thermalOk: Boolean,
        val stages: Set<Stage>)
    data class Batch(val first: Int, val endExclusive: Int, val deviceId: String)
    data class Plan(val batches: List<Batch>, val coordinator: String)

    /** Only independent frame inference may be split here. Temporal passes stay intact. */
    fun plan(frameCount: Int, batchSize: Int, coordinator: Device, workers: List<Device>,
        requiredMiB: Long, transferSecondsPerFrame: Double): Plan {
        require(frameCount >= 0 && batchSize in 1..256 && requiredMiB >= 0)
        require(transferSecondsPerFrame.isFinite() && transferSecondsPerFrame >= 0.0)
        require(coordinator.id.isNotBlank() && coordinator.protocol == PROTOCOL)
        require(coordinator.modelFingerprint.isNotBlank())
        val eligible = (listOf(coordinator) + workers).distinctBy { it.id }.filter {
            it.id.isNotBlank() && it.protocol == PROTOCOL &&
                it.modelFingerprint == coordinator.modelFingerprint &&
                it.freeMiB >= requiredMiB && it.thermalOk &&
                it.framesPerSecond.isFinite() && it.framesPerSecond > 0.0 &&
                Stage.FRAME_DETECTION in it.stages
        }
        if (frameCount == 0) return Plan(emptyList(), coordinator.id)
        require(eligible.isNotEmpty()) { "No compatible, thermally ready inference device" }
        val finish = eligible.associate { it.id to 0.0 }.toMutableMap()
        fun duration(d: Device, size: Int): Double =
            size / d.framesPerSecond + if (d.id == coordinator.id) 0.0 else size * transferSecondsPerFrame
        val batches = mutableListOf<Batch>()
        var first = 0
        while (first < frameCount) {
            val size = minOf(batchSize, frameCount - first)
            val d = eligible.minByOrNull { finish.getValue(it.id) + duration(it, size) }!!
            finish[d.id] = finish.getValue(d.id) + duration(d, size)
            batches.add(Batch(first, first + size, d.id))
            first += size
        }
        return Plan(batches, coordinator.id)
    }

    /** A failed lease is retried as the same frame range, never as new identities.
     * Caller must reject late results using job and attempt IDs before committing.
     */
    fun retry(batch: Batch, coordinator: Device, expectedModelFingerprint: String,
        requiredMiB: Long): Batch {
        require(requiredMiB >= 0 && batch.first >= 0 && batch.endExclusive > batch.first)
        require(coordinator.protocol == PROTOCOL &&
            coordinator.modelFingerprint == expectedModelFingerprint &&
            coordinator.thermalOk && coordinator.freeMiB >= requiredMiB &&
            Stage.FRAME_DETECTION in coordinator.stages)
        return batch.copy(deviceId = coordinator.id)
    }
}
