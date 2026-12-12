package com.abrah.nightmare.npu

import java.util.Locale

/** The TARA adapter uses numbered picture labels and the native Video 1 reference. */
internal object TaraPrompt {
    private val duration = Regex("""The target video lasts [0-9]+(?:\.[0-9]+)? seconds\.""")
    private val heading = Regex("""(?m)^\s*motion_transfer:\s*""")

    fun build(text: String, frames: Int, fps: Int): String {
        val length = "The target video lasts %.2f seconds.".format(Locale.ROOT, frames.toDouble() / fps)
        val request = text.trim().replace(duration, length)
        if (heading.containsMatchIn(request)) return request
        // Preserve an authored set of subject definitions and its instructions as written.
        if ("subject_definitions:" in request) return "motion_transfer:\n$request"
        val roles = """
            motion_transfer:
            subject_definitions:
            <Subject 1> is the person shown in <Picture 1>.
            <Subject 2> is the person shown in <Picture 2>.
            summary:
            Transfer the partnered performance from <Video 1> to the two distinct reference subjects. Whenever both performers are visible in <Video 1>, show both together in the same frame.
            retention_analysis:
            Preserve each person's own face, hair, clothing and body proportions. Preserve the guide's setting and camera movement.
            detailed_description:
            $length
            [Shot 1] Begin in the stance and positions shown at the start of <Video 1>. <Subject 1> and <Subject 2> perform their respective guide dancers' steps, weight shifts, turns and hand contact as shown in <Video 1>. Maintain two distinct bodies and faces through overlap and occlusion.
        """.trimIndent()
        val audio = """
            overall_soundscape:
            Preserve the guide's soundtrack. No dialogue is requested.
            non_diegetic_music:
            No additional music.
        """.trimIndent()
        return listOf(roles, request, audio).filter(String::isNotBlank).joinToString("\n")
    }
}
