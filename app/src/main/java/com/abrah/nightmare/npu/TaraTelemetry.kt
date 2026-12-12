package com.abrah.nightmare.npu

import android.os.SystemClock
import com.abrah.nightmare.canvas.formatMs
import java.util.Locale

internal object TaraTelemetry {
    private data class Cost(var setup: Long = 0, var compute: Long = 0, var graphs: Int = 0)
    private data class SegmentCost(var count: Int = 0, var weights: Long = 0, var upload: Long = 0, var sync: Long = 0)
    private class MotionTotals {
        private var pairs = 0
        private var identical = 0
        private var change = 0.0

        fun add(sample: TaraFrameMotion.Sample?) {
            if (sample == null) return
            pairs += sample.pairs
            identical += sample.identicalPairs
            change += sample.meanChange * sample.pairs
        }

        fun describe(): String? = if (pairs == 0) null else
            "%d/%d identical sampled frame pairs · mean RGB change %.2f/255".format(Locale.ROOT, identical, pairs, change / pairs)
    }
    private val profile = Regex("""\[tara-profile] ([\w.-]+) ([\w.-]+) (\d+)/(\d+) weights (\d+) ms inputs (\d+) ms sync (\d+) ms""")
    private val stages = linkedMapOf<String, Long>()
    private val segments = sortedMapOf<Int, SegmentCost>()
    private val audit = linkedMapOf<String, Int>()
    private var currentStage: String? = null
    private var stageStart = 0L
    private var settings = ""
    private var outcome = ""
    private var startedWall = 0L
    private val timing = Regex("""\[tara-timing] ([\w.-]+) ([\w.-]+) setup (\d+) ms compute (\d+) ms cpu threads (\d+)""")
    private val segment = Regex("""\[tara-segment] \d+/\d+ [\w.-]+, available (\d+) MiB, cut cache ([\d.]+) MiB""")
    private val costs = linkedMapOf<String, Cost>()
    private var thermalStatus = ""
    private var activeBackend = ""
    private var activeCompute = 0L
    private var setupTime = 0L
    private var startedAt = 0L
    private var endedAt = 0L
    private var running = false
    private var totalFrames = 0
    private var completedFrames = 0
    private var requestCooling = 0L
    private var finishedCooling = 0L
    private var appCooling = 0L
    private var startedFrames = 0
    private var measuredSections = 0
    private var minimumAvailable = Long.MAX_VALUE
    private var guideWall = 0L
    private var codecWall = 0L
    private var audioOutput = ""
    private var subjects = ""
    private var guideMotion = MotionTotals()
    private var outputMotion = MotionTotals()

    @Synchronized fun isRunning() = running

    @Synchronized fun start(frames: Int, generationSettings: String) {
        startedWall = System.currentTimeMillis()
        settings = generationSettings
        outcome = "In progress at last snapshot"
        currentStage = null
        stageStart = 0L
        stages.clear()
        segments.clear()
        audit.clear()
        startedAt = SystemClock.elapsedRealtime()
        endedAt = 0L
        running = true
        totalFrames = frames
        completedFrames = 0
        requestCooling = 0
        finishedCooling = 0
        appCooling = 0
        startedFrames = 0
        measuredSections = 0
        minimumAvailable = Long.MAX_VALUE
        guideWall = 0
        codecWall = 0
        audioOutput = ""
        subjects = ""
        guideMotion = MotionTotals()
        outputMotion = MotionTotals()
        thermalStatus = ""
        activeBackend = ""
        activeCompute = 0L
        setupTime = 0L
        costs.clear()
    }

    @Synchronized fun end(result: String) {
        if (!running) return
        requestEnd()
        outcome = result
        endedAt = SystemClock.elapsedRealtime()
        running = false
    }

    @Synchronized fun thermal(line: String) {
        if (running) thermalStatus = line
    }

    @Synchronized fun backendLine(line: String) {
        if (!running) return
        if ("[tara-profile]" in line) profile.find(line)?.groupValues?.let {
            if (it[1] == "minimax_h3") {
                val cost = segments.getOrPut(it[3].toInt()) { SegmentCost() }
                cost.count++
                cost.weights += it[5].toLong()
                cost.upload += it[6].toLong()
                cost.sync += it[7].toLong()
            }
        }
        if ("[tara-audit]" in line) {
            val evidence = line.substringAfter("[tara-audit] ").trim()
            if (audit.size < 32 || evidence in audit) audit[evidence] = (audit[evidence] ?: 0) + 1
        }
        if ("[video-memory] TARA " in line) {
            val phase = line.substringAfter("[video-memory] TARA ")
            val stage = when {
                phase.startsWith("adapter setup") -> "Adapter and backend setup"
                phase.startsWith("identity") && "VAE encode" in phase -> "Identity VAE"
                phase.startsWith("guide VAE encode (") -> "Guide VAE"
                phase.startsWith("continuation frame VAE encode") -> "Continuation VAE"
                phase.startsWith("vision and text conditioning") -> "Vision and text"
                phase.startsWith("diffusion sampling setup") -> "Diffusion"
                phase.startsWith("audio decode") -> "Audio decode"
                phase.startsWith("video decode") -> "Video decode"
                else -> null
            }
            if (stage != null && stage != currentStage) setStage(stage)
        }
        if ("[tara-timing]" in line) timing.find(line)?.groupValues?.let {
            val cost = costs.getOrPut("${it[1]} on ${it[2]}") { Cost() }
            val setup = it[3].toLong()
            val compute = it[4].toLong()
            cost.setup += setup
            cost.compute += compute
            setupTime += setup
            activeCompute += compute
            activeBackend = it[2]
            cost.graphs++
        }
        if ("[tara-segment]" in line) segment.find(line)?.groupValues?.let {
            minimumAvailable = minOf(minimumAvailable, it[1].toLong())
        }
    }

    private fun setStage(next: String?) {
        val now = SystemClock.elapsedRealtime()
        currentStage?.let { stages[it] = (stages[it] ?: 0L) + now - stageStart }
        currentStage = next
        stageStart = now
    }

    @Synchronized fun requestEnd() = setStage(null)

    @Synchronized fun requestStart() {
        setStage("Backend request setup")
        finishedCooling += requestCooling
        requestCooling = 0L
    }

    @Synchronized fun waiting(backendMs: Long, localMs: Long) {
        requestCooling = maxOf(backendMs, requestCooling)
        appCooling = maxOf(localMs, appCooling)
    }

    @Synchronized fun resumeAt(frames: Int) {
        completedFrames = frames
        startedFrames = frames
    }

    @Synchronized fun completed(frames: Int) {
        completedFrames = frames
        measuredSections++
    }

    @Synchronized fun subjects(summary: String) { subjects = summary }

    @Synchronized fun audioOutput(outcome: String) { audioOutput = outcome }

    @Synchronized fun motion(guide: TaraFrameMotion.Sample?, output: TaraFrameMotion.Sample?) {
        guideMotion.add(guide)
        outputMotion.add(output)
    }

    @Synchronized fun guide(ms: Long) { guideWall += ms }
    @Synchronized fun codec(ms: Long) { codecWall += ms }

    @Synchronized fun live(now: Long): String? {
        if (!running) return null
        val elapsed = (now - startedAt).coerceAtLeast(0)
        val cooled = finishedCooling + requestCooling + appCooling
        val progress = if (totalFrames > 0) {
            val percent = 100L * completedFrames / totalFrames
            "$completedFrames/$totalFrames frames ($percent% committed)"
        } else ""
        val rate = if (measuredSections >= 2 && elapsed > 0) (completedFrames - startedFrames) * 1000.0 / elapsed else 0.0
        val eta = if (rate > 0 && completedFrames < totalFrames) {
            " · %.2f fps · ETA %s".format(Locale.ROOT, rate, formatMs(((totalFrames - completedFrames) / rate * 1000).toLong()))
        } else ""
        return "$progress · cooling and recovery ${formatMs(cooled)}$eta"
    }

    @Synchronized fun workSummary(): String? {
        if (!running || activeBackend.isBlank()) return null
        return "$activeBackend · compute ${formatMs(activeCompute)} · setup ${formatMs(setupTime)}"
    }

    @Synchronized fun report(): String = buildString {
        if (startedAt == 0L) return@buildString
        val elapsed = ((if (running) SystemClock.elapsedRealtime() else endedAt) - startedAt).coerceAtLeast(0)
        appendLine("Job started ${java.time.Instant.ofEpochMilli(startedWall)} · $outcome")
        appendLine(settings)
        appendLine("Render wall time ${formatMs(elapsed)} · $completedFrames/$totalFrames frames committed")
        appendLine("Time at thermal checkpoints ${formatMs(finishedCooling + requestCooling + appCooling)}")
        appendLine("Guide preparation wall time ${formatMs(guideWall)} · final codec wall time ${formatMs(codecWall)}")
        if (subjects.isNotBlank()) appendLine("Guide dancer tracks · $subjects")
        if (audioOutput.isNotBlank()) appendLine("Soundtrack output · $audioOutput")
        guideMotion.describe()?.let { appendLine("Guide motion sample · $it") }
        outputMotion.describe()?.let { appendLine("Output motion sample · $it") }
        if (minimumAvailable != Long.MAX_VALUE) appendLine("Lowest sampled RAM available during diffusion $minimumAvailable MiB")
        if (thermalStatus.isNotBlank()) appendLine("Latest thermal sample $thermalStatus")
        if (stages.isNotEmpty() || currentStage != null) {
            appendLine("Sequential backend stage wall times, including any thermal waits")
            val stageTimes = stages.toMutableMap()
            currentStage?.let { stageTimes[it] = (stageTimes[it] ?: 0L) + SystemClock.elapsedRealtime() - stageStart }
            for ((stage, time) in stageTimes) appendLine("  $stage · ${formatMs(time)}")
        }
        for ((name, cost) in costs) {
            appendLine("$name · ${cost.graphs} graphs · setup ${formatMs(cost.setup)} · execution ${formatMs(cost.compute)}")
        }
        if (segments.isNotEmpty()) {
            appendLine("Diffusion segment totals across all evaluated steps")
            appendLine("Weights and input upload are included in setup. Explicit synchronization is included in execution.")
            for ((segment, cost) in segments) {
                appendLine("  $segment · ${cost.count} graphs · weights ${formatMs(cost.weights)} · input uploads ${formatMs(cost.upload)} · sync ${formatMs(cost.sync)}")
            }
        }
        for ((event, count) in audit) appendLine("Conditioning · $event · $count occurrence(s)")
    }
}
