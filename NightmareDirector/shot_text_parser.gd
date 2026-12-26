extends RefCounted
## Text-only shot parsing. Share numbering and transition validation with H3.
const H3=preload("res://h3_prompt_import.gd")

static func parse(source: String) -> Dictionary:
    var entries=H3.numbered_shots(source)
    var error=H3.numbering_error(entries)
    if error!="":return {"shots":[],"preamble":"","error":error}
    var shots: Array[Dictionary]=[]
    var preamble: Array[String]=[]
    if entries.is_empty():
        if not source.strip_edges().is_empty():
            shots.append({"action":source.strip_edges(),"camera":"","dialogue":"","sound":"","transition":"continuous"})
    else:
        for line in source.replace("\r\n","\n").replace("\r","\n").split("\n"):
            var lower=line.strip_edges().to_lower()
            if (lower.begins_with("[shot ") and lower.ends_with("]")) or (lower.begins_with("shot ") and lower.ends_with(":")):break
            preamble.append(line)
        for entry in entries:
            # The compiled H3 prompt expresses cuts as prose.
            if not entry.provided.transition:
                for line in entry.action.split("\n"):
                    if line.to_lower().begins_with("begin the specified new scene"):entry.transition="cut"
            shots.append({"action":entry.action,"camera":entry.camera,"dialogue":entry.dialogue,"sound":entry.sound,"transition":entry.transition})
    return {"shots":shots,"preamble":"\n".join(preamble)}
