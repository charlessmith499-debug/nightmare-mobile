extends RefCounted
const HEADERS=["subject_definitions","summary","retention_analysis","detailed_description","overall_soundscape","non_diegetic_music"]
static func split_sections(source: String) -> Dictionary:
    var found={}
    var current=""
    for line in source.replace("\r\n","\n").replace("\r","\n").split("\n"):
        var trimmed=line.strip_edges()
        var lower=trimmed.to_lower()
        var key=lower.trim_suffix(":")
        if lower.ends_with(":") and key in HEADERS:
            current=key
            if not found.has(key):found[key]=""
            continue
        if current!="":
            found[current]+=line+"\n"
    for key in found:found[key]=str(found[key]).strip_edges()
    return found
static func numbered_shots(description: String) -> Array[Dictionary]:
    var output: Array[Dictionary]=[]
    var current: Dictionary={}
    var section="action"
    var shot_number=0
    for line in description.replace("\r\n","\n").replace("\r","\n").split("\n"):
        var stripped=line.strip_edges()
        var lower=stripped.to_lower()
        var marker=false
        var parsed_number=0
        if lower.begins_with("[shot ") and stripped.ends_with("]"):
            var n=stripped.substr(6,stripped.length()-7)
            marker=n.is_valid_int() and int(n)>0
            if marker:parsed_number=int(n)
        elif lower.begins_with("shot ") and stripped.ends_with(":"):
            var n=stripped.substr(5,stripped.length()-6)
            marker=n.is_valid_int() and int(n)>0
            if marker:parsed_number=int(n)
        if marker:
            if not current.is_empty():output.append(current)
            shot_number=parsed_number
            current={"number":shot_number,"action":"","camera":"","dialogue":"","sound":"","transition":"continuous","invalid_transition":false,"provided":{"action":false,"camera":false,"dialogue":false,"sound":false,"transition":false}}
            section="action"
            continue
        if current.is_empty():continue
        if lower.begins_with("camera:"):
            section="camera";stripped=stripped.substr(7).strip_edges()
        elif lower.begins_with("dialogue:"):
            section="dialogue";stripped=stripped.substr(9).strip_edges()
        elif lower.begins_with("sound:"):
            section="sound";stripped=stripped.substr(6).strip_edges()
        elif lower.begins_with("transition:"):
            current.provided.transition=true
            var value=stripped.substr(11).strip_edges().to_lower()
            if value=="cut":current.transition="cut"
            elif value=="continuous":current.transition="continuous"
            else:current.invalid_transition=true
            continue
        if not stripped.is_empty():
            current.provided[section]=true
            if current[section]!="":current[section]+="\n"
            current[section]+=stripped
    if not current.is_empty():output.append(current)
    return output
static func apply(timeline, source: String, scene: Dictionary) -> Dictionary:
    var sections=split_sections(source)
    if sections.is_empty():return {"ok":false,"error":"No recognized H3 section headers."}
    var new_shots: Array[Dictionary]=[]
    if sections.has("detailed_description"):
        new_shots=numbered_shots(sections.detailed_description)
        if new_shots.size()>1000:return {"ok":false,"error":"Too many numbered shots."}
        for i in range(new_shots.size()):
            if new_shots[i].get("invalid_transition",false):
                return {"ok":false,"error":"Shot transition must be cut or continuous."}
            if int(new_shots[i].get("number",-1))!=i+1:
                return {"ok":false,"error":"Shot numbers must be sequential starting at 1, without duplicates."}
        if new_shots.is_empty() and not sections.detailed_description.strip_edges().is_empty():return {"ok":false,"error":"Detailed description needs [Shot 1] markers."}
    # Apply only explicitly supplied sections. Never wipe unrelated sections.
    for key in sections:timeline.prompt_sections[key]=sections[key]
    if sections.has("summary"):timeline.summary=sections.summary
    if sections.has("overall_soundscape"):timeline.ambience=sections.overall_soundscape
    if sections.has("non_diegetic_music"):timeline.music=sections.non_diegetic_music
    if not new_shots.is_empty():
        # Update text in matching existing shots, preserving their captured pose
        # guides, scene snapshots and keyframes. Append only additional shots.
        for i in range(new_shots.size()):
            var entry=new_shots[i]
            if i>=timeline.shots.size():
                timeline.append_shot(scene,entry.transition=="cut")
            var shot=timeline.shots[i]
            for field in ["action","camera","dialogue","sound"]:
                if entry.provided[field]:shot[field]=entry[field]
            # Continuous shots inherit the preceding end pose and guide.
            # Cuts retain their independently authored starting scene.
            if i>0 and entry.provided.transition and shot.transition!=entry.transition:
                if entry.transition=="continuous":
                    shot.start=timeline.shots[i-1].end.duplicate(true)
                    shot.start_guide=timeline.shots[i-1].end_guide
                shot.transition=entry.transition
        # Existing later shots are deliberately retained.
    if sections.size()==HEADERS.size():timeline.original_pasted_text=source
    return {"ok":true,"sections":sections.keys(),"shots":new_shots.size()}
