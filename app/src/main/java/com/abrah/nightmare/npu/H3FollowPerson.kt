package com.abrah.nightmare.npu

/** Stage one of H3 follow-person: visual conditioning for every shot, not a hard tracking lock. */
object H3FollowPerson {
    private const val MARKER = "Camera framing priority:"
    private val visualSection = Regex("(?m)^(?:detailed_description|integrated_multimodal_description):[ \\t]*")

    enum class Framing { FULL_BODY, CLOSE_UP }
    enum class Composition { FULL_BODY, MEDIUM, CLOSE_UP, EXTREME_CLOSE_UP }

    private val shotMarker = Regex("""\[Shot\s+1\]""", RegexOption.IGNORE_CASE)
    private val endSection = Regex("""(?m)^\s*(?:overall_soundscape|non_diegetic_music|retention_analysis|summary|subject_definitions):""")
    private val framingTag = Regex("""\[Camera framing:\s*(full[- ]body|medium(?:[- ]shot)?|close[- ]up|extreme[- ]close[- ]up)\s*\]""", RegexOption.IGNORE_CASE)
    private val closeRequest = Regex("""\b(?:close[- ]up|zoom(?:s|ing)? in|push(?:es|ing)? in|head(?:s)? and shoulders|faces? and heads?)\b""", RegexOption.IGNORE_CASE)
    private val mediumRequest = Regex("""\b(?:medium(?:[- ]shot)?|waist[- ]up|chest[- ]up)\b""", RegexOption.IGNORE_CASE)
    private val extremeRequest = Regex("""\b(?:extreme[- ]close[- ]up|faces? only|only (?:their |both )?faces?)\b""", RegexOption.IGNORE_CASE)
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
    fun composition(prompt: String): Composition {
        val action = shotAction(prompt)
        framingTag.find(action)?.let {
            val tag = it.groupValues[1].lowercase()
            return when {
                tag.startsWith("extreme") -> Composition.EXTREME_CLOSE_UP
                tag.startsWith("close") -> Composition.CLOSE_UP
                tag.startsWith("medium") -> Composition.MEDIUM
                else -> Composition.FULL_BODY
            }
        }
        val clauses = action.split('.', '!', '?', ';', '\n').filterNot { negative.containsMatchIn(it) }
        return when {
            clauses.any { extremeRequest.containsMatchIn(it) } -> Composition.EXTREME_CLOSE_UP
            clauses.any { closeRequest.containsMatchIn(it) } -> Composition.CLOSE_UP
            clauses.any { mediumRequest.containsMatchIn(it) } -> Composition.MEDIUM
            else -> Composition.FULL_BODY
        }
    }

    /** Optional explicit timing in percent of the current shot. Without a timing
     * tag, an explicitly full-body opening is protected for the first half;
     * the remaining half permits the intended transition. */
    private val transitionTag = Regex("""\[Camera transition:\s*(\d{1,3})\s*%\s*\]""", RegexOption.IGNORE_CASE)
    private val fullBodyOpening = Regex("""\b(?:start(?:s|ing)?|begin(?:s|ning)?|open(?:s|ing)?|initially)\b[^.!?;\n]{0,50}\b(?:full[- ]body|head[- ]to[- ]toe|wide shot)\b""", RegexOption.IGNORE_CASE)

    private fun opensFullBody(prompt: String): Boolean =
        shotAction(prompt).split('.', '!', '?', ';', '\n').any {
            fullBodyOpening.containsMatchIn(it) && !negative.containsMatchIn(it)
        }

    /** The timing of a zoom alone does not imply a full-body opening.
     * Use only this value for full-body validation before a tighter shot. */
    fun fullBodyUntil(prompt: String): Float? =
        if (opensFullBody(prompt)) transitionStart(prompt) else null

    fun transitionStart(prompt: String): Float? {
        if (composition(prompt) == Composition.FULL_BODY) return null
        val action = shotAction(prompt)
        transitionTag.find(action)?.groupValues?.get(1)?.toIntOrNull()?.let {
            if (it in 0..99) return it / 100f
        }
        return if (opensFullBody(prompt)) .5f else null
    }

    // Retain the existing binary policy contract for all current rendering callers:
    // any directed tighter composition opts out of full-body edge enforcement.
    fun framing(prompt: String): Framing =
        if (composition(prompt) == Composition.FULL_BODY) Framing.FULL_BODY else Framing.CLOSE_UP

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
    fun retryGuide(prompt: String, missing: Int, edge: Int, horizontal: String? = null, direction: String? = null): String {
        val guided = guide(prompt, true)
        val scale = when (composition(prompt)) {
            Composition.FULL_BODY -> "Use a wide full-body composition with both people. ${H3CameraRule.WIDE_CLEARANCE} " +
                (if (allowsRecentering(prompt)) H3CameraRule.TRACK_PAIR else H3CameraRule.DIRECTED)
            Composition.MEDIUM -> "Keep both principal faces and the intended upper-body area visible; allow lower-body cropping at the requested timing."
            Composition.CLOSE_UP -> "Keep both principal faces in the intended composition at the requested close-up scale and timing. Heads and shoulders are sufficient; lower bodies may leave the frame. Natural profiles and partial facial occlusion are allowed during close contact."
            Composition.EXTREME_CLOSE_UP -> "Keep both principal faces in the intended extreme close-up composition and timing; shoulders and limbs may leave the frame. Natural profiles and partial facial occlusion are allowed during close contact."
        }
        val evidence = when {
            missing > 0 && edge > 0 -> "Maintain both people in the frame, including during their overlap and movement near the edges."
            missing > 0 -> "Retain both people throughout the action, including turns and close contact."
            edge > 0 && composition(prompt) == Composition.FULL_BODY -> "Leave extra space around the moving group; do not follow a detached prop or isolated limb."
            edge > 0 -> "Preserve the intended facial composition; lower-body edges are not a reason to widen."
            else -> "Keep the moving group centred in the frame rather than following scenery."
        }
        val feedback = H3CameraRule.feedback(horizontal, direction, !allowsRecentering(prompt))
        val opening = if ((fullBodyUntil(prompt) ?: 0f) > 0f)
            " Preserve the requested opening full-body composition until the specified transition. ${H3CameraRule.WIDE_CLEARANCE} Only then move into the requested tighter shot."
        else ""
        val rule = "$MARKER $scale$opening $evidence$feedback Honor deliberate shot-specific camera movement and timing. Do not redirect toward incidental props or scenery unless explicitly requested. Preserve the original action and soundtrack."
        val line = guided.lineSequence().firstOrNull { it.trimStart().startsWith(MARKER) } ?: return guided
        return guided.replaceFirst(line, rule)
    }

    fun guide(rawPrompt: String, twoPeople: Boolean): String {
        val prompt = H3CameraRule.strip(rawPrompt)
        val people = if (twoPeople) "Both principal people (S1 and S2)" else "All principal people"
        val mode = composition(prompt)
        val transition = transitionStart(prompt)
        val rule = if (mode != Composition.FULL_BODY) {
            val scale = when (mode) {
                Composition.MEDIUM -> "Frame the intended upper bodies and faces."
                Composition.CLOSE_UP -> "Frame the intended faces, heads and shoulders together."
                Composition.EXTREME_CLOSE_UP -> "Frame the intended faces and heads; shoulders and limbs may leave the frame."
                else -> error("Unexpected close composition")
            }
            val timing = if (transition != null && transition > 0f && opensFullBody(prompt))
                "Preserve the requested opening full-body composition until the specified transition. ${H3CameraRule.WIDE_CLEARANCE} Then move smoothly into the tighter shot."
            else "Honor the requested opening composition and transition timing; do not force full-body framing on a directed tighter shot."
            "$MARKER $people stay within the intended composition. $scale $timing " +
                "Generate recognizable facial features and natural hair detail at the changing scale; do not merely enlarge a soft face from the wide shot. " +
                "Allow natural profile views and partial facial occlusion during close contact without losing the subjects' identities. " +
                "Keep the shared centre of the people as the camera target, not detached clothing, hands or scenery. Keep the action and soundtrack unchanged."
        } else H3CameraRule.wide(people, allowsRecentering(prompt))
        val section = visualSection.find(prompt)
        if (section == null) return "$rule\n$prompt"
        val end = section.range.last + 1
        return prompt.substring(0, end) + "\n" + rule + "\n" + prompt.substring(end).trimStart('\n')
    }
}
