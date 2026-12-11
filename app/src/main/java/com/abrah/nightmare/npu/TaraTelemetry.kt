package com.abrah.nightmare.npu

import android.os.SystemClock
import com.abrah.nightmare.canvas.formatMs
import java.util.Locale

internal object TaraTelemetry {
    private data class Cost(var setup: Long = 0, var compute: Long = 0, var graphs: Int = 0)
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

    @Synchronized fun start(frames: Int) {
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
        thermalStatus = ""
        activeBackend = ""
        activeCompute = 0L
        setupTime = 0L
        costs.clear()
    }

    @Synchronized fun end() {
        if (!running) return
        endedAt = SystemClock.elapsedRealtime()
        running = false
    }

    @Synchronized fun thermal(line: String) {
        if (running) thermalStatus = line
    }

    @Synchronized fun backendLine(line: String) {
        if (!running) return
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

    @Synchronized fun requestStart() {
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

    @Synchronized fun guide(ms: Long) { guideWall += ms }
    @Synchronized fun codec(ms: Long) { codecWall += ms }

    @Synchronized fun live(now: Long): String? {
        if (!running) return null
        val elapsed = (now - startedAt).coerceAtLeast(0)
        val cooled = finishedCooling + requestCooling + appCooling
        val progress = if (totalFrames > 0) "$completedFrames/$totalFrames frames" else ""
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
        appendLine("Render wall time ${formatMs(elapsed)} · $completedFrames/$totalFrames frames committed")
        appendLine("Time at thermal checkpoints ${formatMs(finishedCooling + requestCooling + appCooling)}")
        appendLine("Guide preparation wall time ${formatMs(guideWall)} · final codec wall time ${formatMs(codecWall)}")
        if (minimumAvailable != Long.MAX_VALUE) appendLine("Lowest sampled RAM available during diffusion $minimumAvailable MiB")
        if (thermalStatus.isNotBlank()) appendLine("Latest thermal sample $thermalStatus")
        for ((name, cost) in costs) {
            appendLine("$name · ${cost.graphs} graphs · setup ${formatMs(cost.setup)} · execution ${formatMs(cost.compute)}")
        }
    }
}
