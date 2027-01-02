extends RefCounted
# Deterministic authoring assistant. It describes discrete scene states, not
# an animation engine. Unsupported prose remains in the original H3 action.
const PoseText=preload("res://pose_text_scope.gd")

static func _parts(text: String) -> Array[String]:
    var re=RegEx.new()
    re.compile("(?i)\\s+(?:and\\s+then|then)\\s+|[;!?\\n]+|(?<![0-9])\\.|\\.(?![0-9])")
    var result: Array[String]=[]
    for part in re.sub(text,";",true).split(";",false):
        var clean=part.strip_edges().trim_prefix(",").strip_edges().trim_suffix(",").strip_edges()
        if not clean.is_empty():result.append(clean)
    return result

static func aliases(row: Dictionary) -> Array[String]:
    var result: Array[String]=[]
    for name in [row.get("code",""),row.get("subject",""),row.get("label","")]:
        var value=str(name).strip_edges().to_lower()
        if not value.is_empty() and value not in result:result.append(value)
    if row.get("preset")=="slim_woman":result.append("woman")
    elif row.get("preset") in ["slim_man","muscular_man"]:result.append("man")
    return result

static func _prefix(text: String,actors: Array) -> Dictionary:
    var lower=text.to_lower()
    var best=0
    var ids: Array[String]=[]
    for actor in actors:
        for alias in aliases(actor):
            for prefix in [alias,"the "+alias]:
                if not lower.begins_with(prefix+" "):continue
                if prefix.length()>best:best=prefix.length();ids=[str(actor.id)]
                elif prefix.length()==best and str(actor.id) not in ids:ids.append(str(actor.id))
    if ids.size()>1:return {"error":"Ambiguous actor name."}
    if ids.size()==1:return {"id":ids[0],"text":text.substr(best).strip_edges()}
    # A gendered pronoun can independently address the only matching actor.
    if lower.begins_with("he ") or lower.begins_with("she "):
        var id=PoseText.leading_actor(text,actors)
        if not id.is_empty():return {"id":id,"text":text.substr(text.find(" ")+1).strip_edges()}
    return {}

static func clauses(action: String,camera: String,actors: Array,selected: String="") -> Array[Dictionary]:
    var result: Array[Dictionary]=[]
    var current=selected if actors.any(func(a):return a.id==selected) else (str(actors[0].id) if actors.size()==1 else "")
    for part in _parts(PoseText.actor_parts(action,actors)):
        var line=part.to_lower()
        if PoseText.words(line).contains(" do not ") or PoseText.words(line).contains(" never ") or PoseText.words(line).contains(" must not "):
            result.append({"raw":part,"error":"Negative instruction retained for H3."});continue
        if line.begins_with("camera ") or line.begins_with("the camera "):
            result.append({"raw":part,"camera":true,"text":line.trim_prefix("the ").trim_prefix("camera ").strip_edges()});continue
        var shared=PoseText.shared_command(part,actors)
        if not shared.is_empty():
            for id in shared.ids:
                result.append({"raw":part,"actor_id":id,"text":str(shared.command).to_lower().strip_edges()})
            current=""
            continue
        var addressed=part
        var colon=match_text("(?i)^s[0-9]+:",addressed)
        if colon!=null:addressed=addressed.left(colon.get_end()-1)+" "+addressed.substr(colon.get_end()).strip_edges()
        var prefix=_prefix(addressed,actors)
        if prefix.has("error"):result.append({"raw":part,"error":prefix.error});continue
        var command=part
        if prefix.has("id"):current=prefix.id;command=prefix.text
        else:
            var unknown=RegEx.new();unknown.compile("(?i)^s[0-9]+\\b")
            if unknown.search(part)!=null:
                result.append({"raw":part,"error":"Unknown actor address."});current="";continue
            # Unscoped text mentioning multiple people is not a command for
            # whichever actor happened to be selected.
            if not PoseText.mentions(part,actors).is_empty() and current.is_empty():
                result.append({"raw":part,"error":"Specify the acting subject first."});continue
        if current.is_empty():result.append({"raw":part,"error":"Select or name the acting subject."});continue
        # A following pronoun inherits the explicitly scoped actor, not
        # another actor inferred from an object or target mention.
        for pronoun in ["he ","she ","they "]:
            if command.to_lower().begins_with(pronoun):command=command.substr(pronoun.length());break
        result.append({"raw":part,"actor_id":current,"text":command.to_lower().strip_edges()})
    for part in _parts(camera):
        result.append({"raw":"Camera: "+part,"camera":true,"text":part.to_lower().trim_prefix("the camera ").trim_prefix("camera ").strip_edges()})
    return result

static func target(text: String,rows: Array,exclude: String="") -> String:
    var words=PoseText.words(text)
    var explicit: Array[String]=[]
    var generic: Array[String]=[]
    for row in rows:
        if row.id==exclude:continue
        for alias in aliases(row):
            if words.contains(PoseText.words(alias)) and row.id not in explicit:explicit.append(row.id)
        var preset=str(row.get("preset",""))
        if row.get("kind")=="prop" and preset not in ["","Custom","Photo object"] and words.contains(PoseText.words(preset)) and row.id not in generic:
            generic.append(row.id)
    if explicit.size()==1:return explicit[0]
    if explicit.size()>1:return ""
    return generic[0] if generic.size()==1 else ""

static func match_text(pattern: String,text: String) -> RegExMatch:
    var r=RegEx.new()
    r.compile(pattern)
    return r.search(text)

# Parse only authored boundary states, never advance the opening through
# a later movement just because that movement contains a recognizable pose.
# Keep the complete original action for H3. Explicit subject addressing
# takes precedence over a pronoun or an unscoped single-actor statement.
static func boundary_states(text: String,actors: Array,ending: bool=false) -> Array[Dictionary]:
    var output: Array[Dictionary]=[]
    text=PoseText.actor_parts(text,actors)
    var phase=RegEx.new()
    phase.compile("(?i)(?:,?\\s+)(and then|then|finally|at the end(?: of (?:the )?shot)?|by the end(?: of (?:the )?shot)?)\\b")
    text=phase.sub(text,"; $1",true)
    var current=""
    var late=false
    var finished={}
    var boundaries=RegEx.new()
    boundaries.compile("[;!?\\n]+|(?<![0-9])\\.|\\.(?![0-9])")
    for part in boundaries.sub(text,";",true).split(";",false):
        var command=part.to_lower().strip_edges()
        if command.begins_with("then ") or command.begins_with("finally ") or command.begins_with("at the end") or command.begins_with("by the end"):
            late=true
        var end_prefix=match_text("^(?:finally|at the end(?: of (?:the )?shot)?|by the end(?: of (?:the )?shot)?|then)[,: ]+",command)
        if end_prefix!=null:command=command.substr(end_prefix.get_end())
        var initial=match_text("^(?:initially|at (?:the )?(?:start|beginning)(?: of (?:the )?shot)?|opening pose)[,: ]+",command)
        if initial!=null:
            late=false
            command=command.substr(initial.get_end())
        var subject_colon=match_text("^s[0-9]+:",command)
        if subject_colon!=null:command=command.left(subject_colon.get_end()-1)+" "+command.substr(subject_colon.get_end()).strip_edges()
        var prefix=_prefix(command,actors)
        if prefix.has("error"):
            current=""
            continue
        if prefix.has("id"):
            current=prefix.id
            command=prefix.text
        elif match_text("^s[0-9]+\\b",command)!=null:
            current=""
            continue
        elif actors.size()==1:
            current=actors[0].id
        elif match_text("^(?:he|she|they|his|her|their)\\b",command)==null:
            # Unaddressed environment/action prose must never target
            # whichever mannequin happened to be selected.
            current=""
        if current.is_empty():continue
        for pronoun in ["he ","she ","they "]:
            if command.begins_with(pronoun):command=command.substr(pronoun.length());break
        var negation=match_text("\\b(?:not|never|without)\\b",command)
        if negation!=null:continue
        var mark=match_text("^(?:(?:starts?|begins?) (?:out )?(?:with |by )?|(?:ends?|finishes?) (?:up )?(?:with |by )?)",command)
        var explicit=initial!=null or end_prefix!=null
        var at_end=late
        if mark!=null:
            at_end=mark.get_string().begins_with("end") or mark.get_string().begins_with("finish")
            explicit=true
            command=command.substr(mark.get_end()).strip_edges()
        command=command.trim_prefix("is ").trim_prefix("are ").trim_prefix("already ")
        var state=match_text("^(?:sit(?:s|ting)?|lie(?:s)?|lying|lay(?:s|ing)?|reclin(?:e|es|ing)|kneel(?:s|ing)?|stand(?:s|ing)?|face(?:s)?|facing|rest(?:s|ing)?|(?:both |left |right )?(?:arms?|legs?|elbows?|knees?) (?:are |is )?(?:raised|lifted|extended|bent|spread|straight)|hold(?:s|ing)?)\\b",command)
        # Actions that clearly belong after the start close that actor's
        # implicit boundary. Later clauses need an explicit time marker.
        # Explicit opening/end markers may describe a limb using an active
        # verb. Do not promote the same unmarked action into an opening pose.
        var explicit_limb=explicit and match_text("^(?:rais(?:e|es|ing)|lift(?:s|ing)?|bend(?:s|ing)?|extend(?:s|ing)?|straighten(?:s|ing)?|flex(?:es|ing)?)\\b",command)!=null
        if state==null and not explicit_limb:
            if not late:finished[current]=true
            continue
        if ending:
            if not at_end:continue
        elif at_end or (finished.has(current) and not explicit):continue
        output.append({"actor_id":current,"text":command})
    return output

# Sample a limited number of meaningful changes, with all intermediate
# instruction text retained in the editable action. No hidden shot splits.
static func sample(states: Array,slots: int=3) -> Array[Dictionary]:
    var result: Array[Dictionary]=[]
    if states.is_empty() or slots<1:return result
    var count=mini(slots,states.size())
    var cursor=0
    for i in range(count):
        var end=ceili(float((i+1)*states.size())/count)-1
        var notes: Array[String]=[]
        for j in range(cursor,end+1):notes.append(str(states[j].note))
        result.append({"frame":roundi(float((i+1)*55)/count),"scene":states[end].scene.duplicate(true),"note":"; ".join(notes)})
        cursor=end+1
    return result

# Preview only, never generate the motion itself. Rotations use shortest
# quaternion arcs between authored keys; a full revolution needs extra keys.
# Identity, clothing, contact ownership and scene membership are discrete.
static func _rotation_between(a: Array,b: Array,t: float) -> Array:
    var q=Basis.from_euler(Vector3(a[0],a[1],a[2])*PI/180.0).get_rotation_quaternion()
    var end=Basis.from_euler(Vector3(b[0],b[1],b[2])*PI/180.0).get_rotation_quaternion()
    var angles=Basis(q.slerp(end,t)).get_euler()*180.0/PI
    return [angles.x,angles.y,angles.z]

static func _position_between(a: Array,b: Array,t: float) -> Array:
    var p=Vector3(a[0],a[1],a[2]).lerp(Vector3(b[0],b[1],b[2]),t)
    return [p.x,p.y,p.z]

static func interpolate_scene(left: Dictionary,right: Dictionary,fraction: float,ease: String="linear") -> Dictionary:
    if fraction<=0:return left.duplicate(true)
    if fraction>=1:return right.duplicate(true)
    var t=clampf(fraction,0,1)
    match ease:
        "ease_in":t=t*t
        "ease_out":t=1.0-(1.0-t)*(1.0-t)
        "ease_in_out":t=t*t*(3.0-2.0*t)
        "hold":return left.duplicate(true)
    var result=left.duplicate(true)
    var end_rows={}
    for row in right.get("items",[]):end_rows[row.id]=row
    for row in result.get("items",[]):
        var end=end_rows.get(row.id,{})
        if end.is_empty() or row.kind!=end.kind or row.preset!=end.preset or row.get("reference")!=end.get("reference") or row.get("asset")!=end.get("asset"):continue
        if not row.get("joint_pins",{}).is_empty():continue
        var same_contact=true
        for field in ["support","grip","wearable","drawer_binding"]:
            if row.get(field)!=end.get(field):same_contact=false;break
        if not same_contact:continue
        if row.has("position") and end.has("position"):row.position=_position_between(row.position,end.position,t)
        if row.has("rotation") and end.has("rotation"):row.rotation=_rotation_between(row.rotation,end.rotation,t)
        if row.has("scale") and end.has("scale"):row.scale=lerpf(float(row.scale),float(end.scale),t)
        if row.kind!="actor":continue
        for name in row.get("bones",{}):
            if row.get("locked_joints",{}).has(name) or end.get("locked_joints",{}).has(name):continue
            var a=row.bones[name]
            var b=end.get("bones",{}).get(name,[])
            if a.size()!=7 or b.size()!=7:continue
            var qa=Quaternion(a[0],a[1],a[2],a[3]).normalized()
            var qb=Quaternion(b[0],b[1],b[2],b[3]).normalized()
            var q=qa.slerp(qb,t)
            var p=Vector3(a[4],a[5],a[6]).lerp(Vector3(b[4],b[5],b[6]),t)
            row.bones[name]=[q.x,q.y,q.z,q.w,p.x,p.y,p.z]
    var cam=result.get("shot_camera",{})
    var to=right.get("shot_camera",{})
    if not cam.is_empty() and not to.is_empty() and cam.get("track",[])==to.get("track",[]):
        cam.position=_position_between(cam.position,to.position,t)
        cam.rotation=_rotation_between(cam.rotation,to.rotation,t)
        cam.fov=lerpf(float(cam.fov),float(to.fov),t)
    return result
