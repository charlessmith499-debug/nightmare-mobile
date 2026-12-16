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
        val normalized=generated.replace(prompt.replace("\r\n","\n").replace('\r','\n'), "")
        val block=buildString {
            append(begin).append('\n').append(guide.trim()).append('\n')
            if(twoCharacters)append("S1 and S2 are distinct recurring subjects. Never exchange their identities, appearances or assigned roles. Additional subjects are allowed only when requested by the user.\\n")
            append("Keep each referenced subject's distinguishing features, proportions, appearance and unchanged attributes consistent. For people this includes facial features, hairstyle, clothing and accessories. Pose and environment guides do not introduce subjects. When the shot calls for subjects to be visible, preserve the intended framing, scale and contact; honor requested tighter compositions. Continue from the supplied start frame when present. For intentional changes explicitly requested by the shot, honor the action and resulting visible state rather than restoring original reference attributes. Carry completed changes forward; do not repeat a completed action or reintroduce a removed item unless explicitly requested. References establish identity and unchanged attributes, not a reset of the current scene. For close-ups preserve recognizable features and natural detail at the requested scale.\\n")
            append("Use the scene explicitly described by the user. Character and pose references supply no background, architecture, lighting or weather unless the user explicitly assigns them that role. Preserve the requested period, materials, fixture shapes, light sources, weather and setting across continuation shots; do not substitute a generic modern equivalent for a specified historical object or replace any explicitly specified design with a generic alternative. If a dedicated environment reference is present, use it only for compatible scene details, not for people or clothing. Preserve the identity of scene objects, not their screen position; allow parallax, moving weather and intentional camera changes. Honor explicit scene or lighting changes in the current shot.\n")
            append(end)
        }
        val h=header.find(normalized)
        if(h==null) {
            // Keep official multimodal prompt format and action sections intact.
            return normalized.trimEnd()+"\n\n"+block
        }
        val start=h.range.last+1
        val stop=next.find(normalized,start)?.range?.first ?: normalized.length
        val retained=normalized.substring(start,stop)
            .lineSequence().filter{it.trim() !in generic}.joinToString("\n").trim()
        return normalized.substring(0,h.range.first)+"retention_analysis:\n"+
            (if(retained.isNotBlank())retained+"\n\n" else "")+block+"\n\n"+normalized.substring(stop)
    }
}
