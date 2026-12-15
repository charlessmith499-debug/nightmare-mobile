package com.abrah.nightmare.npu

/** Stage one of H3 follow-person: visual conditioning for every shot, not a hard tracking lock. */
object H3FollowPerson {
    private const val MARKER = "Camera framing priority:"
    private val visualSection = Regex("(?m)^(?:detailed_description|integrated_multimodal_description):[ \\t]*")

    fun guide(prompt: String, twoPeople: Boolean): String {
        if (MARKER in prompt) return prompt
        val people = if (twoPeople) "Both principal people (S1 and S2)" else "All principal people"
        val rule = "$MARKER $people remain visible together, normally from head to toe with room around limbs. " +
            "Use one stable wide full-body camera with a fixed viewing direction; track only their combined centre with small smooth translations. Keep generous headroom, footroom and side margins. Widen before a turn, dip or separation if needed. At the end of every full-body shot both people must still be visible together, ready for the next shot. " +
            "Never orbit, turn towards the scenery, follow a removed hat or prop, or crop out a principal person. " +
            "Full-body framing takes priority unless the current shot explicitly requests a deliberate close-up. In that case, follow the requested timing and keep all principal faces in frame together; never zoom early. Keep the action and soundtrack unchanged."
        val section = visualSection.find(prompt)
        if (section == null) return "$rule\n$prompt"
        val end = section.range.last + 1
        return prompt.substring(0, end) + "\n" + rule + "\n" + prompt.substring(end).trimStart('\n')
    }
}
