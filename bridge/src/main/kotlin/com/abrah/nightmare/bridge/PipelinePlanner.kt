package com.abrah.nightmare.bridge

/** General pipeline planner, independent of Android and any specific model runtime.
 * Each stage is indivisible unless an explicitly supported adapter decomposes it.
 * Estimates are advisory; an executor must recheck memory and thermals at dispatch.
 */
internal object PipelinePlanner {
    enum class Backend { CPU, GPU, NPU }
    enum class Kind { TEXT_ENCODE, IMAGE_ENCODE, IMAGE_EDIT, DENOISE, VIDEO_DENOISE,
        VAE_DECODE, POSE, TRACK, UPSCALE, AUDIO, MEDIA_ENCODE, CUSTOM }
    data class Adapter(val id: String, val fingerprint: String, val backend: Backend)
    data class Device(val id: String, val availableMiB: Long, val thermalReady: Boolean,
        val adapters: Set<Adapter>)
    data class Stage(val id: String, val kind: Kind, val dependencies: Set<String>,
        val adapter: Adapter, val peakMiB: Long, val outputBytes: Long,
        val secondsByDevice: Map<String, Double>, val localOnly: Boolean = false)
    data class Assignment(val stageId: String, val deviceId: String,
        val startSeconds: Double, val endSeconds: Double)

    /** Conservative serial execution per device; independent stages may overlap across devices.
     * Dependency transfer is charged before processing; bandwidth is an estimate, not a guarantee.
     */
    fun plan(coordinator: String, devices: List<Device>, stages: List<Stage>,
        bytesPerSecond: Double): List<Assignment> {
        require(bytesPerSecond.isFinite() && bytesPerSecond > 0)
        require(devices.map { it.id }.toSet().size == devices.size)
        require(devices.any { it.id == coordinator } && devices.all { it.availableMiB >= 0 })
        val byId = stages.associateBy { it.id }
        require(byId.size == stages.size && stages.all { it.id.isNotBlank() &&
            it.peakMiB >= 0 && it.outputBytes >= 0 && it.dependencies.all { d -> d in byId } })
        val remaining = stages.toMutableList()
        val completed = linkedMapOf<String, Assignment>()
        val busyUntil = devices.associate { it.id to 0.0 }.toMutableMap()
        while (remaining.isNotEmpty()) {
            val ready = remaining.filter { completed.keys.containsAll(it.dependencies) }
            require(ready.isNotEmpty()) { "Cyclic pipeline" }
            var best: Assignment? = null
            for (s in ready) for (d in devices) {
                val seconds = s.secondsByDevice[d.id] ?: continue
                if (!seconds.isFinite() || seconds <= 0 || !d.thermalReady ||
                    d.availableMiB < s.peakMiB || s.adapter !in d.adapters ||
                    (s.localOnly && d.id != coordinator)) continue
                val dependencyReady = s.dependencies.maxOfOrNull { id -> completed.getValue(id).endSeconds } ?: 0.0
                val transfer = s.dependencies.sumOf { id ->
                    if (completed.getValue(id).deviceId == d.id) 0.0
                    else byId.getValue(id).outputBytes.toDouble() / bytesPerSecond
                }
                val start = maxOf(busyUntil.getValue(d.id), dependencyReady) + transfer
                val candidate = Assignment(s.id, d.id, start, start + seconds)
                if (best == null || candidate.endSeconds < best.endSeconds) best = candidate
            }
            val chosen = requireNotNull(best) { "No compatible device for remaining ready stages" }
            completed[chosen.stageId] = chosen
            busyUntil[chosen.deviceId] = chosen.endSeconds
            remaining.removeAll { it.id == chosen.stageId }
        }
        return completed.values.toList()
    }
}

/** Executable host smoke test; run without Android or model files. */
internal object PipelinePlannerSmoke {
    @JvmStatic fun main(args: Array<String>) {
        val p = PipelinePlanner
        val enc = PipelinePlanner.Adapter("encoder", "enc-v1", PipelinePlanner.Backend.CPU)
        val den = PipelinePlanner.Adapter("wan", "wan-v1", PipelinePlanner.Backend.NPU)
        val dec = PipelinePlanner.Adapter("vae", "vae-v1", PipelinePlanner.Backend.GPU)
        val phone = PipelinePlanner.Device("phone", 8000, true, setOf(enc, den, dec))
        val tablet = PipelinePlanner.Device("tablet", 4500, true, setOf(enc, dec))
        val stages = listOf(
            PipelinePlanner.Stage("text", PipelinePlanner.Kind.TEXT_ENCODE, emptySet(), enc, 1000, 1024,
                mapOf("phone" to 5.0, "tablet" to 1.0)),
            PipelinePlanner.Stage("image", PipelinePlanner.Kind.IMAGE_ENCODE, emptySet(), enc, 1000, 1024,
                mapOf("phone" to 1.0, "tablet" to 5.0)),
            PipelinePlanner.Stage("video", PipelinePlanner.Kind.VIDEO_DENOISE, setOf("text", "image"), den, 7000,
                4096, mapOf("phone" to 20.0, "tablet" to 10.0)),
            PipelinePlanner.Stage("decode", PipelinePlanner.Kind.VAE_DECODE, setOf("video"), dec, 3000,
                8192, mapOf("phone" to 10.0, "tablet" to 2.0)),
            PipelinePlanner.Stage("save", PipelinePlanner.Kind.MEDIA_ENCODE, setOf("decode"), enc, 500,
                0, mapOf("phone" to 1.0, "tablet" to 1.0), localOnly=true)
        )
        val plan = p.plan("phone", listOf(phone, tablet), stages, 1_000_000.0).associateBy { it.stageId }
        check(plan.getValue("text").deviceId == "tablet")
        check(plan.getValue("image").deviceId == "phone")
        check(plan.getValue("video").deviceId == "phone")
        check(plan.getValue("decode").deviceId == "tablet")
        check(plan.getValue("save").deviceId == "phone")
        check(plan.getValue("image").startSeconds == plan.getValue("text").startSeconds)
        check(plan.getValue("video").startSeconds >= plan.getValue("text").endSeconds)
        check(p.plan("phone", listOf(phone, tablet.copy(thermalReady=false)), stages, 1e6)
            .all { it.deviceId == "phone" })
        check(runCatching { p.plan("phone", listOf(phone.copy(availableMiB=5000), tablet), stages, 1e6) }.isFailure)
        println("General pipeline planner smoke tests passed")
    }
}
