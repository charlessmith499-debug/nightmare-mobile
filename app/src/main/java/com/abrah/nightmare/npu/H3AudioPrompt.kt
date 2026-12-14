package com.abrah.nightmare.npu

/** Ref2VA labels the independent soundtrack <Audio 1> in its conditioner.
 * Keep motion instructions intact, but replace contradictory no-music defaults.
 * A reference provides conditioning, not guaranteed beat-locked choreography.
 */
object H3AudioPrompt {
    const val VERSION = "audio1-v2"
    private val heading = Regex("(?m)^[ \\t]*(subject_definitions|summary|retention_analysis|detailed_description|overall_soundscape|non_diegetic_music|integrated_multimodal_description):[ \\t]*")
    private const val music = "Audio 1 is the supplied soundtrack segment for this shot. Preserve its tempo, phrasing, accents and musical character. Time the movement and changes of weight to its rhythm; do not invent an unrelated score."
    private const val retention = "Audio 1: follow the supplied music and timing."
    private val noMusicDefaults = setOf(
        "N/A - no score, no soundtrack.",
        "N/A - no score, no soundtrack, no musical arrangement at any point."
    )
    private const val noReferenceDefault =
        "N/A - no reference images, video or audio are supplied; everything is generated."

    private fun withGuide(body: String, guide: String, defaults: Set<String>): String {
        val retained = body.lineSequence().filterNot {
            val line = it.trim()
            line == guide || defaults.any { default -> line.equals(default, ignoreCase = true) }
        }.joinToString("\n").trim()
        return if (retained.isEmpty()) guide else retained + "\n" + guide
    }

    fun apply(prompt: String): String {
        val matches = heading.findAll(prompt).toList()
        if (matches.isEmpty()) return prompt.trimEnd() + "\n\nnon_diegetic_music:\n" + music
        val result = StringBuilder(prompt.substring(0, matches.first().range.first))
        var sawMusic = false
        for ((index, match) in matches.withIndex()) {
            val end = matches.getOrNull(index + 1)?.range?.first ?: prompt.length
            val body = prompt.substring(match.range.last + 1, end).trim()
            val name = match.groupValues[1]
            result.append(name).append(":\n")
            when (name) {
                "non_diegetic_music" -> {
                    result.append(withGuide(body, music, noMusicDefaults))
                    sawMusic = true
                }
                "retention_analysis" ->
                    result.append(withGuide(body, retention, setOf(noReferenceDefault)))
                else -> result.append(body)
            }
            result.append("\n\n")
        }
        if (!sawMusic) result.append("non_diegetic_music:\n").append(music)
        return result.toString().trimEnd()
    }
}
