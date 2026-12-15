package com.abrah.nightmare.npu

/** Stage one of H3 follow-person: visual conditioning for every shot, not a hard tracking lock. */
object H3FollowPerson {
    private const val MARKER = "Camera framing priority:"
    private val visualSection = Regex("(?m)^(?:detailed_description|integrated_multimodal_description):[ \\t]*")

    enum class Framing { FULL_BODY, CLOSE_UP }

    private val shotMarker = Regex("""\[Shot\s+1\]""", RegexOption.IGNORE_CASE)
    private val endSection = Regex("""(?m)^\s*(?:overall_soundscape|non_diegetic_music|retention_analysis|summary|subject_definitions):""")
    private val framingTag = Regex("""\[Camera framing:\s*(full[- ]body|close[- ]up)\s*\]""", RegexOption.IGNORE_CASE)
    private val closeRequest = Regex("""\b(?:close[- ]up|medium shot|waist[- ]up|chest[- ]up|zoom(?:s|ing)? in)\b""", RegexOption.IGNORE_CASE)
    private val negative = Regex("""\b(?:no|never|not|avoid|without|do not|don't)\b""", RegexOption.IGNORE_CASE)
    private val directedMotion = Regex("""\b(?:camera|viewpoint|shot)\b[^.!?\n]{0,60}\b(?:orbit(?:s|ing)?|pan(?:s|ning)?|tilt(?:s|ing)?|zoom(?:s|ing)?|dolly|track(?:s|ing)?|crane|push(?:es)? in|pull(?:s)? back|static|stationary|fixed)\b""", RegexOption.IGNORE_CASE)

    private fun shotAction(prompt: String): String {
        val start = shotMarker.find(prompt)?.range?.last?.plus(1)
            ?: visualSection.find(prompt)?.range?.last?.plus(1) ?: 0
        val end = endSection.find(prompt, start)?.range?.first ?: prompt.length
        return prompt.substring(start, end)
            .lineSequence().filterNot { it.trimStart().startsWith(MARKER) }.joinToString("\n")
    }

    /** Explicit shot framing wins; ordinary positive close-up language remains supported.
     * A requested zoom or close-up never disables the two-person retention check. */
    fun framing(prompt: String): Framing {
        val action = shotAction(prompt)
        framingTag.find(action)?.let {
            return if (it.groupValues[1].startsWith("close", ignoreCase = true)) Framing.CLOSE_UP else Framing.FULL_BODY
        }
        return if (action.split('.', '!', '?', ';', '\n').any { closeRequest.containsMatchIn(it) && !negative.containsMatchIn(it) })
            Framing.CLOSE_UP else Framing.FULL_BODY
    }

    /** Do not add an encoder crop over deliberate camera choreography. */
    fun preserveComposition(prompt: String): Boolean =
        framing(prompt) == Framing.CLOSE_UP || directedMotion.containsMatchIn(shotAction(prompt))

    fun guide(prompt: String, twoPeople: Boolean): String {
        if (MARKER in prompt) return prompt
        val people = if (twoPeople) "Both principal people (S1 and S2)" else "All principal people"
        val rule = "$MARKER $people remain visible together, normally from head to toe with room around limbs. " +
            "Default to a stable wide full-body composition and follow their combined centre. Honor deliberate shot-specific camera direction, including fixed viewpoints, tracking, pans, orbit, dolly and zoom. Keep generous margins and widen when needed. At the end of each shot retain the intended subjects for continuity. " +
            "Never let unintended camera drift, scenery or a removed prop displace a principal person. " +
            "Full-body framing takes priority unless the current shot explicitly requests a deliberate close-up. In that case, follow the requested timing and keep all principal faces in frame together; never zoom early. Keep the action and soundtrack unchanged."
        val section = visualSection.find(prompt)
        if (section == null) return "$rule\n$prompt"
        val end = section.range.last + 1
        return prompt.substring(0, end) + "\n" + rule + "\n" + prompt.substring(end).trimStart('\n')
    }
}
