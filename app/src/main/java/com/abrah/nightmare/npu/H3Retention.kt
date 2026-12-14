package com.abrah.nightmare.npu

/** Preserve the user's retention constraints and inject independent reference
 * roles once. Prompt-level guidance is not a physical tracking constraint. */
internal object H3Retention {
    private val header=Regex("(?m)^[ \\t]*retention_analysis:[ \\t]*")
    private val next=Regex("(?m)^[ \\t]*(?:subject_definitions|summary|detailed_description|overall_soundscape|non_diegetic_music|integrated_multimodal_description):[ \\t]*")
    private const val begin="Independent reference mapping:"
    private const val end="End independent reference mapping."
    private val generated=Regex("(?ms)^"+Regex.escape(begin)+"\\n.*?^"+Regex.escape(end)+"[ \\t]*(?:\\n|$)")
    private val generic=setOf(
        "Picture 1: keep the subject's identity, face, hair, clothing and colours exactly.",
        "N/A - no reference images, video or audio are supplied; everything is generated."
    )
    fun merge(prompt:String,guide:String,twoCharacters:Boolean):String {
        val normalized=prompt.replace("\r\n","\n").replace('\r','\n')
        val block=buildString {
            append(begin).append('\n').append(guide.trim()).append('\n')
            if(twoCharacters)append("S1 and S2 are exactly two distinct recurring people. Never exchange their faces, bodies, hair, clothing or assigned roles. Pose and environment guides do not introduce additional people. When the shot calls for both people to be visible, keep both in the intended framing with stable relative scale; for dance or full-body action preserve feet, hands and contact unless the shot explicitly specifies a close-up. Continue from the supplied start frame when present, without resetting identities, clothing or the setting.\n")
            append(end)
        }
        val h=header.find(normalized)
        if(h==null) {
            // Keep official multimodal prompt format and action sections intact.
            return normalized.trimEnd()+"\n\n"+block
        }
        val start=h.range.last+1
        val stop=next.find(normalized,start)?.range?.first ?: normalized.length
        val retained=generated.replace(normalized.substring(start,stop),"")
            .lineSequence().filter{it.trim() !in generic}.joinToString("\n").trim()
        return normalized.substring(0,h.range.first)+"retention_analysis:\n"+
            (if(retained.isNotBlank())retained+"\n\n" else "")+block+"\n\n"+normalized.substring(stop)
    }
}
