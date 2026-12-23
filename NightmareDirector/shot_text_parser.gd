extends RefCounted
## Text-only shot parsing. Does not alter mannequin poses or generate guide images.
static func parse(source: String) -> Dictionary:
    var lines=source.replace("\r\n","\n").replace("\r","\n").split("\n")
    var shots: Array[Dictionary]=[]
    var preamble: Array[String]=[]
    var current: Dictionary={}
    var section=""
    for line in lines:
        var trimmed=line.strip_edges()
        var lower=trimmed.to_lower()
        var marker=false
        if lower.begins_with("[shot ") and trimmed.ends_with("]"):
            var number=trimmed.substr(6,trimmed.length()-7)
            marker=number.is_valid_int() and int(number)>0
        elif lower.begins_with("shot ") and trimmed.ends_with(":"):
            var number=trimmed.substr(5,trimmed.length()-6)
            marker=number.is_valid_int() and int(number)>0
        if marker:
            if not current.is_empty():shots.append(current)
            current={"action":"","camera":"","dialogue":"","sound":"","transition":"continuous"}
            section="action"
            continue
        if current.is_empty():
            preamble.append(line)
            continue
        if lower.begins_with("camera:"):
            section="camera";trimmed=trimmed.substr(7).strip_edges()
        elif lower.begins_with("dialogue:"):
            section="dialogue";trimmed=trimmed.substr(9).strip_edges()
        elif lower.begins_with("sound:"):
            section="sound";trimmed=trimmed.substr(6).strip_edges()
        elif lower.begins_with("transition:"):
            if "cut" in lower:current.transition="cut"
            section="action";continue
        elif lower.begins_with("begin the specified new scene"):
            current.transition="cut"
        if not trimmed.is_empty():
            if not current[section].is_empty():current[section]+="\n"
            current[section]+=trimmed
    if not current.is_empty():shots.append(current)
    if shots.is_empty() and not source.strip_edges().is_empty():
        shots.append({"action":source.strip_edges(),"camera":"","dialogue":"","sound":"","transition":"continuous"})
        preamble.clear()
    return {"shots":shots,"preamble":"\n".join(preamble)}
