package com.abrah.nightmare.npu

/** Stage one of H3 follow-person: visual conditioning for every shot, not a hard tracking lock. */
object H3FollowPerson {
    private const val MARKER = "Camera framing priority:"
    private val visualSection = Regex("(?m)^(?:detailed_description|integrated_multimodal_description):[ \\t]*")

    fun guide(prompt: String, twoPeople: Boolean): String {
        if (MARKER in prompt) return prompt
        val people = if (twoPeople) "Both principal people (S1 and S2)" else "All principal people"
        val rule = "$MARKER $people remain visible together, normally from head to toe with room around limbs. " +
            "Use a stable wide full-body composition and gently follow their group centre. Widen before a turn, dip or separation if needed. " +
            "Never pan away, cut to the background, follow a removed hat or prop, or crop out a principal person. " +
            "Full-body framing takes priority unless the current shot explicitly requests a deliberate close-up. In that case, follow the requested timing and keep all principal faces in frame together; never zoom early. Keep the action and soundtrack unchanged."
        val section = visualSection.find(prompt)
        if (section == null) return "$rule\n$prompt"
        val end = section.range.last + 1
        return prompt.substring(0, end) + "\n" + rule + "\n" + prompt.substring(end).trimStart('\n')
    }
}
