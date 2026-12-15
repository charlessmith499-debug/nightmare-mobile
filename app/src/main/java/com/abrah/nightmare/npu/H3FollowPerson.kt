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

    /** Subject tracking permits a small corrective crop; deliberate composition
     * changes (including orbit, fixed camera and close-up) remain untouched. */
    fun allowsRecentering(prompt: String): Boolean {
        if (framing(prompt) == Framing.CLOSE_UP) return false
        val action = shotAction(prompt)
        val nonTracking = Regex("""\b(?:camera|viewpoint|shot)\b[^.!?\n]{0,60}\b(?:orbit(?:s|ing)?|pan(?:s|ning)?|tilt(?:s|ing)?|zoom(?:s|ing)?|dolly|crane|push(?:es)? in|pull(?:s)? back|static|stationary|fixed)\b""", RegexOption.IGNORE_CASE)
        return !nonTracking.containsMatchIn(action)
    }

    /** Retry only the failed shot, without accumulating competing camera rules.
     * Preserve the exact action, references, duration and soundscape sections. */
    fun retryGuide(prompt: String, missing: Int, edge: Int): String {
        val guided = guide(prompt, true)
        val scale = if (framing(prompt) == Framing.CLOSE_UP)
            "Keep both principal faces visible together at the requested close-up scale and timing."
        else "Use a wide full-body composition with both people, generous margins and their combined centre as the camera target. Widen rather than cut off either person."
        val evidence = when {
            missing > 0 && edge > 0 -> "Maintain both people in the frame, including during their overlap and movement near the edges."
            missing > 0 -> "Retain both people throughout the action, including turns and close contact."
            edge > 0 -> "Leave extra space around the moving group; do not follow a detached prop or isolated limb."
            else -> "Keep the moving group centred in the frame rather than following scenery."
        }
        val rule = "$MARKER $scale $evidence Honor deliberate shot-specific camera movement and timing. Do not redirect toward hats, other props or scenery. Preserve the original dance and soundtrack."
        val line = guided.lineSequence().firstOrNull { it.trimStart().startsWith(MARKER) } ?: return guided
        return guided.replaceFirst(line, rule)
    }

    fun guide(prompt: String, twoPeople: Boolean): String {
        if (MARKER in prompt) return prompt
        val people = if (twoPeople) "Both principal people (S1 and S2)" else "All principal people"
        val rule = "$MARKER $people remain visible together, normally from head to toe with room around limbs. " +
            "For full-body shots, keep the combined bounding area of the principal people near the image centre, with generous headroom, footroom and side margins. Honor deliberate shot-specific camera direction; move or widen the view only as needed for that framing and the requested movement. At the end of each shot retain the intended subjects for continuity. " +
            "The camera follows the people, not their hands, detached clothing, thrown objects or scenery. When an object leaves their hands, let it leave the frame while the camera stays with the people. During a turn, spin or dip, keep the entire group visible rather than tracking one moving limb or one person alone. " +
            "Full-body framing takes priority unless the current shot explicitly requests a deliberate close-up. In that case, follow the requested timing and keep all principal faces in frame together; never zoom early. Keep the action and soundtrack unchanged."
        val section = visualSection.find(prompt)
        if (section == null) return "$rule\n$prompt"
        val end = section.range.last + 1
        return prompt.substring(0, end) + "\n" + rule + "\n" + prompt.substring(end).trimStart('\n')
    }
}
