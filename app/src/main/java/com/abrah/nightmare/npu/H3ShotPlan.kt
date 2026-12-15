package com.abrah.nightmare.npu

/**
 * A master H3 prompt is compiled into independent, duration-correct shot prompts.
 * Only numbered, line-leading [Shot N] markers in detailed_description are
 * interpreted. All other sections are kept verbatim.
 */
object H3ShotPlan {
    // Section values may begin on the header line or on the next line. A suffix
    // header must terminate the action even when its sound or music is inline.
    private val section = Regex("(?m)^[ \\t]*detailed_description:[ \\t]*")
    private val nextSection = Regex("(?m)^[ \\t]*(?:overall_soundscape|non_diegetic_music|summary|retention_analysis|subject_definitions):[ \\t]*")
    private val marker = Regex("(?m)^[ \\t]*\\[Shot ([1-9][0-9]*)\\][ \\t]*")

    private val duration = Regex("""The target video lasts [0-9]+(\.[0-9]+)? seconds\.""")

    data class Plan(val prompts: List<String>) {
        val count: Int get() = prompts.size
    }

    /** Null means legacy single-shot or plain prompt; malformed sequences fail loudly. */
    fun compile(rawMaster: String, frames: Int, fps: Int = 24): Plan? {
        val master = rawMaster.replace("\r\n", "\n").replace('\r', '\n')
        require(frames > 0 && fps > 0)
        val start = section.find(master)?.range?.last?.plus(1) ?: return null
        val end = nextSection.find(master, start)?.range?.first ?: master.length
        val detail = master.substring(start, end)
        val marks = marker.findAll(detail).toList()
        if (marks.isEmpty()) return null
        if (marks.size == 1 && marks.first().groupValues[1] == "1") return null
        require("subject_definitions:" in master) { "Numbered H3 shots need a structured master prompt" }
        val numbers = marks.map { it.groupValues[1].toIntOrNull() }
        require(numbers == (1..marks.size).toList()) { "Number H3 shots consecutively from Shot 1" }
        require(marks.size <= 120) { "H3 shot plan exceeds 120 shots" }
        val before = detail.substring(0, marks.first().range.first)
        val suffix = master.substring(end)
        val prompts = marks.mapIndexed { index, shot ->
            val stop = marks.getOrNull(index + 1)?.range?.first ?: detail.length
            val movement = detail.substring(shot.range.last + 1, stop).trim()
            require(movement.isNotBlank()) { "H3 Shot ${index + 1} has no movement instructions" }
            val prefix = (master.substring(0, start) + before).trimEnd() + "\n"
            val rebuilt = prefix + "[Shot 1] " + movement + "\n\n" + suffix
            val timed = if (duration.containsMatchIn(rebuilt)) rebuilt else {
                val seconds = String.format(java.util.Locale.ROOT, "%.2f", frames.toDouble() / fps)
                prefix + "The target video lasts $seconds seconds.\n[Shot 1] " + movement + "\n\n" + suffix
            }
            H3Prompt.build(timed, frames, fps)
        }
        return Plan(prompts)
    }
}
