extends RefCounted
const PART_FRAMES=56
const FPS=24
const FacePose=preload("res://facial_pose.gd")
const ContactPose=preload("res://contact_pose.gd")
const Appearance=preload("res://actor_appearance.gd")
const Studio=preload("res://studio_environment.gd")
var shots: Array[Dictionary]=[]
var actor_order: Array[String]=[]
var original_pasted_text=""
var source_workflow: Dictionary={}
var prompt_sections={"subject_definitions":"","summary":"","retention_analysis":"","detailed_description":"","overall_soundscape":"","non_diegetic_music":""}
var music=""
var summary="One continuous sequence. Follow the numbered shots in order."
var ambience="None unless specified in an individual shot."
# Older scene snapshots may omit the shot camera. Present fields must be
# complete and finite; a malformed camera is never an implicit fallback.
static func valid_shot_camera(scene: Variant) -> bool:
    if not scene is Dictionary:return false
    if not scene.has("shot_camera"):return true
    var shot=scene.shot_camera
    if not shot is Dictionary:return false
    for key in ["position","rotation"]:
        var values=shot.get(key)
        if not values is Array or values.size()!=3:return false
        for value in values:
            if (not value is int and not value is float) or not is_finite(float(value)) or absf(float(value))>360.0:return false
    if shot.has("track"):
        if not shot.track is Array or shot.track.is_empty() or not scene.get("items") is Array:return false
        var actors={}
        for item in scene.items:
            if item is Dictionary and item.get("kind") in ["actor","prop"]:actors[item.get("id")]=true
        for id in shot.track:
            if not id is String or not actors.has(id):return false
            actors.erase(id)
    var fov=shot.get("fov")
    return (fov is int or fov is float) and is_finite(float(fov)) and float(fov)>=10.0 and float(fov)<=120.0

func valid_capture(scene: Dictionary) -> bool:
    return FacePose.valid_scene(scene) and ContactPose.valid_scene(scene) and Appearance.valid_scene(scene) and valid_shot_camera(scene) and Studio.valid_scene(scene)

func append_shot(scene: Dictionary, new_scene=false) -> int:
    if shots.size()>=1000 or not valid_capture(scene):return -1
    var start=scene.duplicate(true) if shots.is_empty() or new_scene else shots.back().end.duplicate(true)
    var guide="" if shots.is_empty() or new_scene else shots.back().end_guide
    shots.append({"start":start,"end":start.duplicate(true),"action":"","camera":"","dialogue":"","sound":"","start_guide":guide,"end_guide":"","transition":"cut" if new_scene and not shots.is_empty() else "continuous","keyframes":[]})
    return shots.size()-1
# A shot owns its poses, text, timed keys and guides. A move may never repair
# continuity by replacing any of them with a new neighbour's ending pose.
func plan_move(source: int,destination: int) -> Array[Dictionary]:
    if source<0 or source>=shots.size() or destination<0 or destination>=shots.size() or source==destination:return []
    var ordered: Array[Dictionary]=shots.duplicate()
    var moved=ordered.pop_at(source)
    ordered.insert(destination,moved)
    if source==0 or destination==0:
        # A continuation cannot become an independent project opening
        # without an explicit scene cut from the user.
        if ordered[0].transition!="cut":return []
        # The original opening was independent, even if its implicit first
        # transition was continuous. Keep it independent away from slot zero.
        var old_start=destination if source==0 else 1
        ordered[old_start]=ordered[old_start].duplicate()
        ordered[old_start].transition="cut"
        ordered[0]=ordered[0].duplicate()
        ordered[0].transition="continuous"
    for i in range(maxi(1,mini(source,destination)),mini(shots.size(),maxi(source,destination)+2)):
        if ordered[i].transition!="continuous":continue
        if ordered[i].start!=ordered[i-1].end or ordered[i].start_guide!=ordered[i-1].end_guide:return []
    return ordered

func move_shot(source: int,destination: int) -> bool:
    var ordered=plan_move(source,destination)
    if ordered.is_empty():return false
    # Numbered actor references in raw prompts cannot be renumbered when
    # the order in which actors first appear changes.
    var ids: Array[String]=[]
    for actor in characters():ids.append(actor.id)
    actor_order=ids
    shots=ordered
    return true

func frame_count() -> int:
    return 0 if shots.is_empty() else 1+shots.size()*(PART_FRAMES-1)
func set_boundary(i: int, side: String, scene: Dictionary, guide="") -> bool:
    if i<0 or i>=shots.size() or not side in ["start","end"] or (side=="start" and i>0 and shots[i].transition=="continuous") or not valid_capture(scene):return false
    shots[i][side]=scene.duplicate(true)
    shots[i][side+"_guide"]=guide
    if side=="end" and i+1<shots.size() and shots[i+1].transition=="continuous":
        shots[i+1].start=scene.duplicate(true)
        shots[i+1].start_guide=guide
    return true
func set_keyframe(i: int,frame: int,scene: Dictionary,guide="",note="") -> bool:
    if i<0 or i>=shots.size() or frame<=0 or frame>=PART_FRAMES-1 or not valid_capture(scene):return false
    var entry={"frame":frame,"scene":scene.duplicate(true),"guide":guide,"note":note}
    var keys=shots[i].keyframes
    for j in range(keys.size()):
        if int(keys[j].frame)==frame:keys[j]=entry;return true
    keys.append(entry)
    keys.sort_custom(func(a,b):return a.frame<b.frame)
    return true
func get_keyframe(i: int,frame: int) -> Dictionary:
    if i<0 or i>=shots.size():return {}
    for k in shots[i].keyframes:
        if int(k.frame)==frame:return k
    return {}
# Only fill untouched draft captures; a manually saved end (even identical
# to the start), keyframe, guide or prior generated plan is protected.
func can_generate_movement(i: int) -> bool:
    if i<0 or i>=shots.size():return false
    var shot=shots[i]
    return shot.keyframes.is_empty() and shot.end_guide.is_empty() and shot.start==shot.end and not shot.get("end_authored",false) and not shot.has("movement_plan")

func plan_generated_movement(i: int,samples: Array,skipped: Array=[]) -> Dictionary:
    if not can_generate_movement(i):return {"error":"Existing authored poses are protected."}
    if samples.is_empty() or samples.size()>3:return {"error":"A shot supports at most three new timed poses including the ending pose."}
    var replacement=shots.duplicate(true)
    var shot=replacement[i]
    var last=0
    for sample in samples:
        if not sample is Dictionary or not sample.get("frame") is int or sample.frame<=last or sample.frame>55 or not sample.get("scene") is Dictionary or not valid_capture(sample.scene) or not sample.get("note") is String:return {"error":"Invalid generated pose."}
        last=sample.frame
        if sample.frame==55:
            shot.end=sample.scene.duplicate(true)
            shot.end_guide=""
        else:shot.keyframes.append({"frame":sample.frame,"scene":sample.scene.duplicate(true),"guide":"","note":sample.note})
    if last!=55:return {"error":"Generated poses must include the ending state."}
    shot.movement_plan={"render_only":skipped.duplicate(),"end_note":str(samples.back().note)}
    var affected: Array[int]=[i]
    # Inherit only through untouched drafts. At the first edited continuous
    # shot change its required inherited start, preserving every manual end
    # and intermediate key; explicit cuts are independent.
    for j in range(i+1,replacement.size()):
        var next=replacement[j]
        if next.transition=="cut":break
        var pristine=can_generate_movement(j)
        next.start=replacement[j-1].end.duplicate(true)
        next.start_guide=""
        affected.append(j)
        if not pristine:break
        next.end=next.start.duplicate(true)
        next.end_guide=""
    return {"shots":replacement,"affected":affected}

func to_dict() -> Dictionary:
    var saved={"schema":1,"shots":shots.duplicate(true),"music":music,"original_pasted_text":original_pasted_text,"prompt_sections":prompt_sections.duplicate(true),"summary":summary,"ambience":ambience}
    if not actor_order.is_empty():saved.actor_order=actor_order.duplicate()
    if not source_workflow.is_empty():saved.source_workflow=source_workflow.duplicate(true)
    return saved
func from_dict(data: Dictionary) -> bool:
    if data.get("schema")!=1 or not data.get("shots") is Array or data.shots.size()>1000:return false
    var source=data.get("source_workflow",{})
    if not preload("res://phone_workflow.gd").valid_source(source):return false
    var replacement: Array[Dictionary]=[]
    for s in data.shots:
        if not s is Dictionary:return false
        for k in ["start","end"]:
            if not FacePose.valid_scene(s.get(k)) or not ContactPose.valid_scene(s.get(k)) or not Appearance.valid_scene(s.get(k)) or not valid_shot_camera(s.get(k)) or not Studio.valid_scene(s.get(k)):return false
        for k in ["action","camera","dialogue","sound","start_guide","end_guide"]:
            if not s.get(k) is String:return false
        var copy=s.duplicate(true)
        # Portable H3 exports carry compiled dialogue in the legacy wire
        # field and the original editable text separately. Restore the latter
        # so reopening an export cannot duplicate mapped dialogue lines.
        if copy.has("action_legacy"):
            if not copy.action_legacy is String:return false
            copy.action=copy.action_legacy
            copy.erase("action_legacy")
        if copy.has("dialogue_legacy"):
            if not copy.dialogue_legacy is String:return false
            copy.dialogue=copy.dialogue_legacy
            copy.erase("dialogue_legacy")
        if copy.has("dialogue_lines"):
            if not _dialogue_shape_valid(copy.dialogue_lines):return false
            if copy.dialogue_lines.is_empty():copy.erase("dialogue_lines")
        if copy.has("end_authored") and not copy.end_authored is bool:return false
        if copy.has("movement_plan"):
            if not copy.movement_plan is Dictionary or not copy.movement_plan.get("render_only") is Array:return false
            for entry in copy.movement_plan.render_only:
                if not entry is String:return false
            if copy.movement_plan.has("end_note") and not copy.movement_plan.end_note is String:return false
        copy["transition"]=copy.get("transition","continuous")
        copy["keyframes"]=copy.get("keyframes",[])
        if copy.transition not in ["continuous","cut"] or not copy.keyframes is Array:return false
        if not replacement.is_empty() and copy.transition=="continuous" and replacement.back().end!=copy.start:return false
        var last=0
        for k in copy.keyframes:
            if not k is Dictionary or not FacePose.valid_scene(k.get("scene")) or not ContactPose.valid_scene(k.get("scene")) or not Appearance.valid_scene(k.get("scene")) or not valid_shot_camera(k.get("scene")) or not Studio.valid_scene(k.get("scene")) or not k.get("guide") is String or not k.get("note") is String:return false
            var frame=k.get("frame")
            if not (frame is int or frame is float) or not is_finite(float(frame)) or frame!=floor(frame):return false
            if frame<=last or frame>=PART_FRAMES-1:return false
            k.frame=int(frame)
            last=k.frame
        replacement.append(copy)
    var ids: Array[String]=[]
    var seen={}
    if not data.get("actor_order",[]) is Array:return false
    for id in data.get("actor_order",[]):
        if not id is String or id.is_empty() or seen.has(id):return false
        seen[id]=true
        ids.append(id)
    actor_order=ids
    source_workflow=source.duplicate(true)
    shots=replacement
    original_pasted_text=str(data.get("original_pasted_text",""));
    var saved_sections=data.get("prompt_sections",{})
    if saved_sections is Dictionary:
        for key in prompt_sections:
            if saved_sections.get(key) is String:prompt_sections[key]=saved_sections[key]
    music=str(data.get("music",""));summary=str(data.get("summary",summary));ambience=str(data.get("ambience",ambience))
    return true
func clean(s: String) -> String:
    return s.strip_edges().replace("[","(").replace("]",")")
func characters() -> Array[Dictionary]:
    var out: Array[Dictionary]=[]
    var seen={}
    for shot in shots:
        var states=[shot.start,shot.end]
        for k in shot.keyframes:states.append(k.scene)
        for state in states:
            for item in state.items:
                if item.get("kind")!="actor":continue
                if not seen.has(item.id):
                    seen[item.id]=out.size();out.append(item.duplicate(true))
                else:
                    var previous=out[seen[item.id]]
                    for field in ["subject","reference"]:
                        if previous.get(field,"")=="" and item.get(field,"")!="":previous[field]=item[field]
    if actor_order.is_empty():return out
    var ordered: Array[Dictionary]=[]
    for id in actor_order:
        if seen.has(id):
            ordered.append(out[seen[id]])
            seen.erase(id)
    for actor in out:
        if seen.has(actor.id):ordered.append(actor)
    return ordered
# Identity is stable by actor ID, independent of pose, display name and
# wardrobe. Legacy conflicts remain editable but block H3 export/transfer.
func identity_issues() -> Array[Dictionary]:
    var known={}
    var issues: Array[Dictionary]=[]
    for index in range(shots.size()):
        var shot=shots[index]
        var states=[shot.start,shot.end]
        for key in shot.keyframes:states.append(key.scene)
        for state in states:
            for actor in state.items:
                if actor.get("kind")!="actor":continue
                var id=str(actor.get("id",""))
                if id.is_empty():continue
                if not known.has(id):known[id]={}
                for field in ["preset","reference"]:
                    var value=str(actor.get(field,""))
                    if value.is_empty():continue
                    if not known[id].has(field):known[id][field]=value
                    elif known[id][field]!=value:
                        var issue={"actor_id":id,"shot":index+1,"field":field}
                        if issue not in issues:issues.append(issue)
                for role in actor.get("photo_views",{}):
                    var field="photo_"+str(role)
                    var value=actor.photo_views[role]
                    if not known[id].has(field):known[id][field]=value
                    elif known[id][field]!=value:
                        var issue={"actor_id":id,"shot":index+1,"field":field}
                        if issue not in issues:issues.append(issue)
    return issues

func set_actor_reference(actor_id: String,path: String,points: Array=[],atlas: Variant=null,views: Variant=null,manual_face: Variant=null) -> bool:
    if actor_id.is_empty() or not Appearance.valid_reference(path):return false
    if views!=null and not Appearance.valid_photo_views(views,path):return false
    # Identity changes cannot retain the previous person's geometry.
    for shot in shots:
        var states=[shot.start,shot.end]
        for key in shot.keyframes:states.append(key.scene)
        for state in states:
            for actor in state.items:
                if actor.get("kind")=="actor" and actor.get("id")==actor_id and actor.has("scan_asset") and (actor.get("reference","")!=path or (views!=null and actor.get("photo_views",{})!=views)):
                    set_actor_scan(actor_id,"")
                    break
    var found=false
    for shot in shots:
        var boundaries=[{"scene":shot.start,"owner":shot,"key":"start_guide"},{"scene":shot.end,"owner":shot,"key":"end_guide"}]
        for key in shot.keyframes:boundaries.append({"scene":key.scene,"owner":key,"key":"guide"})
        for boundary in boundaries:
            for actor in boundary.scene.items:
                if actor.get("kind")=="actor" and actor.get("id")==actor_id:
                    var before=actor.duplicate(true)
                    if actor.get("reference","")!=path:
                        actor.erase("manual_face_fit")
                    if actor.get("reference","")!=path and views==null:
                        actor.erase("photo_views")
                        if atlas==null:actor.erase("asset")
                    actor.reference=path
                    if points.is_empty():actor.erase("photo_points")
                    else:actor.photo_points=points.duplicate()
                    if atlas!=null:actor.asset=atlas
                    if views!=null:
                        if views.is_empty():actor.erase("photo_views")
                        else:actor.photo_views=views.duplicate(true)
                    if manual_face!=null:
                        if manual_face and path!="":actor.manual_face_fit=true
                        else:actor.erase("manual_face_fit")
                    # Reference identity metadata alone does not change a
                    # pose-guide image. Invalidate only a changed visible
                    # face registration or photographic atlas.
                    if actor.get("photo_points",[])!=before.get("photo_points",[]) or actor.get("asset","")!=before.get("asset",""):boundary.owner[boundary.key]=""
                    found=true
    return found

# Identity corrections apply to each editable pose of this actor, never
# another actor and never wardrobe, face expression, contacts or bones.
# Display mode alone is not part of the H3 pose-guide appearance.
func set_actor_personalization(actor_id: String,fit: Dictionary,mode: String) -> bool:
    if actor_id.is_empty() or not Appearance.Fit.valid(fit) or mode not in Appearance.Fit.MODES:return false
    var packed=Appearance.Fit.packed(fit)
    var found=false
    for shot in shots:
        var boundaries=[{"scene":shot.start,"owner":shot,"key":"start_guide"},{"scene":shot.end,"owner":shot,"key":"end_guide"}]
        for key in shot.keyframes:boundaries.append({"scene":key.scene,"owner":key,"key":"guide"})
        for boundary in boundaries:
            for actor in boundary.scene.items:
                if actor.get("kind")!="actor" or actor.get("id")!=actor_id:continue
                if actor.get("appearance_fit",{})!=packed:
                    if packed.is_empty():actor.erase("appearance_fit")
                    else:actor.appearance_fit=packed.duplicate(true)
                    boundary.owner[boundary.key]=""
                if mode=="photo":actor.erase("appearance_mode")
                else:actor.appearance_mode=mode
                found=true
    return found

# A changed reconstructed surface invalidates the corresponding rendered
# pose guidance, including the shared boundary of continuous shots.
func set_actor_scan(actor_id: String,path: String) -> bool:
    var found=false
    for shot in shots:
        var boundaries=[{"scene":shot.start,"owner":shot,"key":"start_guide"},{"scene":shot.end,"owner":shot,"key":"end_guide"}]
        for key in shot.keyframes:boundaries.append({"scene":key.scene,"owner":key,"key":"guide"})
        for boundary in boundaries:
            for actor in boundary.scene.items:
                if actor.get("kind")!="actor" or actor.get("id")!=actor_id:continue
                if not path.is_empty() and not Appearance.valid_scan(path,actor.get("photo_views",{}),actor.get("reference","")):continue
                if actor.get("scan_asset","")!=path:
                    if path.is_empty():actor.erase("scan_asset")
                    else:actor.scan_asset=path
                    boundary.owner[boundary.key]=""
                found=true
    return found

func wardrobe_notes_for_shot(index: int,actor_list: Variant=null) -> String:
    if index<0 or index>=shots.size():return ""
    var shot=shots[index]
    var states=[{"scene":shot.start,"at":"Opening pose"}]
    for key in shot.keyframes:states.append({"scene":key.scene,"at":"Director guide frame %d of 55" % int(key.frame)})
    states.append({"scene":shot.end,"at":"Ending pose"})
    var active={}
    for state in states:
        for item in state.scene.items:
            if item.get("kind")=="actor" and not Appearance.packed_wardrobe(item.get("wardrobe",{})).is_empty():active[item.id]=true
    if active.is_empty():return ""
    var labels={}
    for actor in shot_speakers(index,actor_list):labels[actor.actor_id]=actor.code+" ("+actor.name+")"
    var prior={}
    var notes: Array[String]=[]
    for state in states:
        var present={}
        for item in state.scene.items:
            var id=item.get("id","")
            if item.get("kind")!="actor" or not active.has(id):continue
            present[id]=true
            var outfit=Appearance.packed_wardrobe(item.get("wardrobe",{}))
            if not prior.has(id) or prior[id]!=outfit:
                var desc=Appearance.describe(outfit)
                if not prior.has(id) and outfit.is_empty():desc="use clothing defined by this actor's identity reference; preserve face, hair and body proportions"
                notes.append("%s: %s — %s." % [state.at,labels.get(id,id),desc])
            prior[id]=outfit
        for id in prior.keys():
            if not present.has(id):prior.erase(id)
    return "\n".join(notes)

# Dialogue is an independent shot property. Stable actor IDs, not names or
# positions in the viewport, identify the speaker; names may be duplicated.
func _dialogue_shape_valid(lines: Variant) -> bool:
    if not lines is Array or lines.size()>32:return false
    for line in lines:
        if not line is Dictionary:return false
        if not line.get("actor_id") is String or line.actor_id.strip_edges().is_empty():return false
        if not line.get("text") is String or line.text.strip_edges().is_empty() or line.text.length()>2048:return false
    return true

func shot_speakers(index: int, actor_list: Variant=null) -> Array[Dictionary]:
    var out: Array[Dictionary]=[]
    if index<0 or index>=shots.size():return out
    var shot=shots[index]
    var states=[shot.start,shot.end]
    for k in shot.keyframes:states.append(k.scene)
    var present={}
    for state in states:
        for item in state.items:
            if item is Dictionary and item.get("kind")=="actor":
                present[str(item.get("id",""))]=true
    var actors=characters() if actor_list==null else actor_list
    for i in range(actors.size()):
        var actor=actors[i]
        var id=str(actor.get("id",""))
        if id.is_empty() or not present.has(id):continue
        var name=str(actor.get("subject","")).strip_edges()
        if name.is_empty():name=str(actor.get("label","")).strip_edges()
        if name.is_empty():name="Actor "+str(i+1)
        out.append({"actor_id":id,"code":"S"+str(i+1),"name":name,
            "label":"S%d · %s" % [i+1,name]})
    return out

func set_dialogue_lines(index: int, lines: Array) -> bool:
    if index<0 or index>=shots.size() or not _dialogue_shape_valid(lines):return false
    var available={}
    for speaker in shot_speakers(index):available[speaker.actor_id]=true
    var clean_lines=[]
    for line in lines:
        if not available.has(line.actor_id):return false
        clean_lines.append({"actor_id":line.actor_id,"text":line.text.strip_edges()})
    # Keep old projects/wire requests byte-equivalent when no mapping is used.
    if clean_lines.is_empty():shots[index].erase("dialogue_lines")
    else:shots[index].dialogue_lines=clean_lines
    return true

func dialogue_issues() -> Array[Dictionary]:
    var errors: Array[Dictionary]=[]
    var actor_list=characters()
    for i in range(shots.size()):
        var lines=shots[i].get("dialogue_lines",[])
        if not _dialogue_shape_valid(lines):
            errors.append({"shot":i+1,"reason":"invalid mapped dialogue"})
            continue
        if lines.is_empty():continue
        var available={}
        for speaker in shot_speakers(i,actor_list):available[speaker.actor_id]=true
        for line in lines:
            if not available.has(line.actor_id):
                errors.append({"shot":i+1,"reason":"speaker not present in shot: "+line.actor_id})
    return errors

func dialogue_for_shot(index: int, actor_list: Variant=null) -> String:
    if index<0 or index>=shots.size():return ""
    var shot=shots[index]
    var lines=shot.get("dialogue_lines",[])
    if not _dialogue_shape_valid(lines) or lines.is_empty():return shot.dialogue
    var labels={}
    for speaker in shot_speakers(index,actor_list):labels[speaker.actor_id]=speaker
    var out: Array[String]=[]
    for line in lines:
        var speaker=labels.get(line.actor_id,{})
        var label="UNRESOLVED SPEAKER ("+line.actor_id+")" if speaker.is_empty() else speaker.code+" ("+speaker.name+")"
        out.append(label+" says: "+line.text)
    if not shot.dialogue.strip_edges().is_empty():
        out.append("Additional dialogue text: "+shot.dialogue.strip_edges())
    return "\n".join(out)

# Face intent is attached to the actual actor in each stored pose. Carry
# changes (including a return to neutral) in guide-frame order and resolve
# stable actor IDs to the same S-numbering as reference images and dialogue.
func face_notes_for_shot(index: int, actor_list: Variant=null) -> String:
    if index<0 or index>=shots.size():return ""
    var shot=shots[index]
    var states=[{"scene":shot.start,"at":"Opening pose"}]
    for key in shot.keyframes:
        states.append({"scene":key.scene,"at":"Director guide frame %d of 55" % int(key.frame)})
    states.append({"scene":shot.end,"at":"Ending pose"})
    var active={}
    for state in states:
        for item in state.scene.items:
            if item.get("kind")=="actor" and not FacePose.packed(item.get("face",{})).is_empty():
                active[item.id]=true
    if active.is_empty():return ""
    var labels={}
    for actor in shot_speakers(index,actor_list):labels[actor.actor_id]=actor.code+" ("+actor.name+")"
    var prior={}
    var notes: Array[String]=[]
    for state in states:
        var present={}
        for item in state.scene.items:
            var id=item.get("id","")
            if item.get("kind")!="actor" or not active.has(id):continue
            present[id]=true
            var pose=FacePose.expanded(item.get("face",{}))
            if not prior.has(id) or prior[id]!=pose:
                notes.append("%s: %s — %s." % [state.at,labels.get(id,id),FacePose.describe(pose)])
            prior[id]=pose
        # Reappearing subjects receive an explicit facial state again.
        for id in prior.keys():
            if not present.has(id):prior.erase(id)
    return "\n".join(notes)

# Convert stored locks to explicit actor/prop instructions without modifying
# editable action text. Legacy unlocked support metadata stays unchanged.
func contact_notes_for_shot(index: int,actor_list: Variant=null) -> String:
    if index<0 or index>=shots.size():return ""
    var shot=shots[index]
    var states=[{"scene":shot.start,"at":"Opening pose"}]
    for key in shot.keyframes:states.append({"scene":key.scene,"at":"Director guide frame %d of 55" % int(key.frame)})
    states.append({"scene":shot.end,"at":"Ending pose"})
    var active=false
    for state in states:
        for item in state.scene.items:
            if ContactPose.bound(item) or item.has("drawer") or item.has("prop_style") or ContactPose.locked_support(item.get("support",{})):active=true
    if not active:return ""
    var labels={}
    for actor in shot_speakers(index,actor_list):labels[actor.actor_id]=actor.code+" ("+actor.name+")"
    var prior={}
    var notes: Array[String]=[]
    for state in states:
        var props={}
        for item in state.scene.items:
            if item.get("kind")=="prop":props[item.id]=str(item.get("label",item.get("preset","object")))
        var current={}
        for item in state.scene.items:
            if item.get("kind")=="prop" and item.has("grip"):
                var g=item.grip
                var actor=str(labels.get(g.actor_id,g.actor_id))
                var prop=str(props.get(item.id,item.id))
                current["grip:"+item.id]={"id":[g.actor_id,g.hand],"hold":actor+" holds "+prop+" in the "+g.hand+" hand; maintain hand-to-prop contact","release":actor+" releases "+prop+" from the "+g.hand+" hand"}
                if g.has("secondary"):
                    var hand=g.secondary.hand
                    current["second:"+item.id]={"id":[g.actor_id,hand],"hold":actor+" also grips "+prop+" with the "+hand+" hand; maintain both grip points","release":actor+" releases the second hand from "+prop}
            elif item.has("wearable"):
                var w=item.wearable
                var actor=str(labels.get(w.actor_id,w.actor_id))
                var prop=str(props.get(item.id,item.id))
                var region=ContactPose.region_label(w.region)
                current["wear:"+item.id]={"id":[w.actor_id,w.region],"hold":actor+" wears "+prop+" attached to the "+region+"; retain its fit","release":actor+" removes "+prop+" from the "+region}
            elif item.has("drawer_binding"):
                var parent=str(props.get(item.drawer_binding.parent_id,item.drawer_binding.parent_id))
                var prop=str(props.get(item.id,item.id))
                current["inside:"+item.id]={"id":item.drawer_binding.parent_id,"hold":prop+" is inside the drawer of "+parent+" and moves with it","release":prop+" is removed from the drawer of "+parent}
            elif item.get("kind")=="actor" and ContactPose.locked_support(item.get("support",{})):
                var support=item.support
                var actor=str(labels.get(item.id,item.id))
                var prop=str(props.get(support.id,support.id))
                current["support:"+item.id]={"id":[support.id,support.mode],"hold":actor+(" lies on " if support.mode=="lying" else " sits on ")+prop+"; retain pelvis contact with the support","release":actor+" leaves contact with "+prop}
        for item in state.scene.items:
            if item.has("drawer"):
                var key="drawer:"+item.id
                var opening=int(round(float(item.drawer.opening)*100))
                current[key]={"id":opening,"hold":"Drawer of "+str(props.get(item.id,item.id))+(" is closed" if opening==0 else " is open %d%% along its sliding track" % opening),"release":""}
            if item.has("prop_style"):
                var style=item.prop_style
                current["style:"+item.id]={"id":style.duplicate(true),"hold":str(props.get(item.id,item.id))+(" is visible with object tint #"+style.color if style.visible else " is hidden; do not render it"),"release":""}
        for k in prior:
            if (not current.has(k) or current[k].id!=prior[k].id) and not str(prior[k].release).is_empty():notes.append("%s: %s." % [state.at,prior[k].release])
        for k in current:
            if not prior.has(k) or current[k].id!=prior[k].id:notes.append("%s: %s." % [state.at,current[k].hold])
        prior=current
    return "\n".join(notes)

# Translate saved, editable states to the existing action string. H3 owns
# interpolation, gait, contact transitions and rendering, not the editor.
func movement_notes_for_shot(index: int,actor_list: Variant=null) -> String:
    if index<0 or index>=shots.size():return ""
    var shot=shots[index]
    if not shot.has("movement_plan"):return ""
    var labels={}
    for actor in shot_speakers(index,actor_list):labels[actor.actor_id]=actor.code+" ("+actor.name+")"
    var states=[]
    for key in shot.keyframes:states.append({"scene":key.scene,"at":"Guide frame %d of 55" % int(key.frame),"note":key.note})
    states.append({"scene":shot.end,"at":"Ending pose","note":shot.movement_plan.get("end_note","")})
    var previous=shot.start
    var notes: Array[String]=[]
    for state in states:
        if not state.note.strip_edges().is_empty():notes.append(state.at+": "+state.note+".")
        var prior={}
        for item in previous.items:prior[item.id]=item
        for item in state.scene.items:
            if not prior.has(item.id):continue
            var before=prior[item.id]
            # Attached objects follow the already-authored contact, not a
            # second independent travel command.
            if item.kind=="prop" and ContactPose.bound(item):continue
            if not ContactPose.valid_point(item.get("position")) or not ContactPose.valid_point(before.get("position")):continue
            var delta=ContactPose.point(item.position)-ContactPose.point(before.position)
            var label=str(labels.get(item.id,item.get("label",item.id)))
            if delta.length()>.025:
                var parts: Array[String]=[]
                var camera_basis=Basis.from_euler(ContactPose.point(previous.get("shot_camera",{}).get("rotation",[0,0,0]))*PI/180.0)
                var right=Vector3(camera_basis.x.x,0,camera_basis.x.z).normalized()
                var toward=Vector3(-right.z,0,right.x)
                var horizontal=delta.dot(right)
                var depth=delta.dot(toward)
                if absf(horizontal)>.025:parts.append("%.2f m toward frame %s" % [absf(horizontal),"right" if horizontal>0 else "left"])
                if absf(delta.y)>.025:parts.append("%.2f m %s" % [absf(delta.y),"up" if delta.y>0 else "down"])
                if absf(depth)>.025:parts.append("%.2f m %s the preceding camera" % [absf(depth),"toward" if depth>0 else "away from"])
                notes.append(state.at+": "+label+" reaches the authored position ("+", ".join(parts)+" from the previous pose).")
            if item.kind=="actor" and item.has("rotation") and before.has("rotation"):
                var turn=wrapf(float(item.rotation[1])-float(before.rotation[1]),-180,180)
                if absf(turn)>3:notes.append(state.at+": "+label+" turns %.0f° %s to the authored facing." % [absf(turn),"right" if turn>0 else "left"])
        var cam=state.scene.get("shot_camera",{})
        var old=previous.get("shot_camera",{})
        if not cam.is_empty() and not old.is_empty():
            var distance=ContactPose.point(cam.position).distance_to(ContactPose.point(old.position))
            var angle=Basis.from_euler(ContactPose.point(cam.rotation)*PI/180.0).get_rotation_quaternion().angle_to(Basis.from_euler(ContactPose.point(old.rotation)*PI/180.0).get_rotation_quaternion())
            if distance>.025 or angle>.035 or absf(float(cam.fov)-float(old.fov))>.5 or cam.get("track",[])!=old.get("track",[]):
                notes.append(state.at+": interpolate the authored camera position, orientation and %.0f° field of view; maintain intended framing." % float(cam.fov))
        previous=state.scene
    return "
".join(notes)

func action_for_shot(index: int,actor_list: Variant=null) -> String:
    if index<0 or index>=shots.size():return ""
    var face=face_notes_for_shot(index,actor_list)
    var contact=contact_notes_for_shot(index,actor_list)
    var wardrobe=wardrobe_notes_for_shot(index,actor_list)
    var movement=movement_notes_for_shot(index,actor_list)
    if face.is_empty() and contact.is_empty() and wardrobe.is_empty() and movement.is_empty():return shots[index].action
    var action=shots[index].action.strip_edges()
    if not face.is_empty():action+="\n\nFacial movement, in order:\n"+face
    if not contact.is_empty():action+="\n\nObject contact, in order:\n"+contact
    if not wardrobe.is_empty():action+="\n\nClothing changes, in order:\n"+wardrobe
    if not movement.is_empty():action+="\n\nAuthored movement targets (H3 renders the transitions):\n"+movement
    return action.strip_edges()

# Only the render/bridge representation compiles dialogue and facial intent
# into existing phone-readable strings. Editable save/load keeps raw text.
func wire_dict() -> Dictionary:
    var wire=to_dict()
    # The original phone graph is editable-project metadata, not a render request.
    wire.erase("source_workflow")
    var actor_list=null
    for i in range(wire.shots.size()):
        var states=[wire.shots[i].start,wire.shots[i].end]
        for key in wire.shots[i].keyframes:states.append(key.scene)
        for state in states:
            for item in state.items:
                item.erase("scan_asset")
                item.erase("appearance_mode")
        var action=action_for_shot(i,actor_list)
        if action!=wire.shots[i].action:
            if actor_list==null:actor_list=characters()
            wire.shots[i].action_legacy=wire.shots[i].action
            wire.shots[i].action=action
        var lines=wire.shots[i].get("dialogue_lines",[])
        if lines is Array and not lines.is_empty():
            if actor_list==null:actor_list=characters()
            wire.shots[i].dialogue_legacy=wire.shots[i].dialogue
            wire.shots[i].dialogue=dialogue_for_shot(i,actor_list)
    return wire

func compile_prompt() -> String:
    var out="subject_definitions:\n"
    var chars=characters()
    for i in range(chars.size()):
        var actor=chars[i]
        var name=clean(str(actor.get("subject","")))
        if name.is_empty():name="Actor "+str(i+1)
        out+="S%d is %s. Preserve identity, hair and proportions from the assigned character reference. Keep reference clothing except explicitly authored clothing changes.\n" % [i+1,name]
    if not str(prompt_sections.subject_definitions).strip_edges().is_empty():out="subject_definitions:\n"+str(prompt_sections.subject_definitions).strip_edges()+"\n"
    out+="\nsummary:\n"+clean(summary)+"\n\nretention_analysis:\n"+(clean(str(prompt_sections.retention_analysis)) if not str(prompt_sections.retention_analysis).strip_edges().is_empty() else "Character references define identity and default clothing; explicit timed wardrobe instructions override clothing only. Pose guides define body position and object contact only, not appearance. Environment reference defines setting. Keep subjects distinct.")+"\n\ndetailed_description:\nComplete each numbered shot before starting the next. In continuous shots preserve prior ending positions, physical contacts, camera orientation and movement direction. Only change scene at explicitly marked scene cuts. Do not repeat completed actions.\n"
    for i in range(shots.size()):
        var shot=shots[i]
        out+="\n[Shot %d]\n%s\n" % [i+1,clean(action_for_shot(i,chars))]
        if shot.transition=="cut":out+="Begin the specified new scene with its own environment, object placement and camera.\n"
        for k in shot.keyframes:
            if not k.note.strip_edges().is_empty():out+="At local frame %d: %s\n" % [int(k.frame),clean(k.note)]
        if not shot.camera.strip_edges().is_empty():out+="Camera: "+clean(shot.camera)+"\n"
        var dialogue=dialogue_for_shot(i,chars)
        if not dialogue.strip_edges().is_empty():out+="Dialogue: "+clean(dialogue)+"\n"
        if not shot.sound.strip_edges().is_empty():out+="Sound: "+clean(shot.sound)+"\n"
    out+="\noverall_soundscape:\n"+clean(ambience)+"\n\nnon_diegetic_music:\n"
    out+="None." if music.strip_edges().is_empty() else clean(music)+" Keep one continuous soundtrack across all numbered shots; do not restart it."
    return out

## Legacy archive field name. Only actual staged native slots determine readiness.
## A continuous start is sourced from the prior clip but still occupies a slot.
func abi114_report(motion_context=false) -> Dictionary:
    var rows=[]
    var overflow=[]
    for i in range(shots.size()):
        var shot=shots[i]
        var continuation=i>0 and shot.transition=="continuous"
        var timed=shot.keyframes.size()+2
        var history=2 if motion_context and continuation else 0
        var count=timed+history
        rows.append({"shot":i+1,"timed_guides":timed,"motion_history":history,"total":count})
        if count>4:overflow.append(i+1)
    return {"max_guides":4,"motion_context":motion_context,"shots":rows,"overflow_shots":overflow}

## Import a preplanned spin sequence as consecutive shots. This is atomic:
## the timeline is unchanged if the plan, snapshots or guide budget fail.
## Guide images are deliberately blank until rendered and reviewed.
func append_choreography(preview: Dictionary, partition: Dictionary, action_prefix: String="Coordinated spin", initial_scene: Dictionary={}) -> Dictionary:
    if preview.has("error") or partition.has("error"):
        return {"error":"Choreography preview or partition failed."}
    var keys=preview.get("keyframes",[])
    var groups=partition.get("groups",[])
    if not keys is Array or not groups is Array or keys.is_empty() or groups.is_empty():
        return {"error":"No choreography frames or shot groups."}
    if shots.size()+groups.size()>1000:
        return {"error":"Shot limit exceeded."}
    var cursor=0
    for group in groups:
        if not group is Dictionary or not group.get("phases") is Array:
            return {"error":"Invalid shot group."}
        if int(group.get("start_phase_index",-1))!=cursor:
            return {"error":"Choreography phases are out of sequence."}
        if bool(group.get("continuous",false))!=(cursor>0):
            return {"error":"Invalid choreography continuity flag."}
        var count=group.phases.size()
        if count<1 or cursor+count>keys.size():
            return {"error":"Missing choreography keyframes."}
        if int(group.get("end_phase_index",-1))!=cursor+count-1:
            return {"error":"Choreography group endpoint mismatch."}
        if int(group.get("total_guides",999))>4:
            return {"error":"Guide budget exceeded."}
        for j in range(cursor,cursor+count):
            if not keys[j] is Dictionary or not keys[j].get("scene") is Dictionary or not keys[j].scene.get("items") is Array:
                return {"error":"Invalid choreography snapshot."}
        cursor+=count
    if cursor!=keys.size():return {"error":"Unassigned choreography phases."}
    if not initial_scene.get("items") is Array:
        return {"error":"An explicit original starting scene is required for choreography."}
    if not shots.is_empty() and shots.back().end!=initial_scene:
        return {"error":"Choreography start does not match previous shot end. Align the scene before planning."}
    var backup=shots.duplicate(true)
    cursor=0
    for group in groups:
        var count=group.phases.size()
        var scene=initial_scene if cursor==0 and not initial_scene.is_empty() else keys[cursor].scene
        var index=append_shot(scene,shots.is_empty())
        if index<0:
            shots=backup
            return {"error":"Could not append choreography shot."}
        var shot=shots[index]
        shot.action=action_prefix+": "+str(group.phases[0].get("note",""))+" Through "+str(group.phases[count-1].get("note",""))
        # The last sample becomes the end boundary; all earlier samples
        # are interior keyframes, respecting the 4-guide ABI budget.
        var final_scene=keys[cursor+count-1].scene
        if not set_boundary(index,"end",final_scene):
            shots=backup
            return {"error":"Could not set choreography shot boundary."}
        for local in range(count-1):
            var frame=int(floor(float(local+1)*float(PART_FRAMES-1)/float(count)))
            if not set_keyframe(index,frame,keys[cursor+local].scene,"",str(keys[cursor+local].get("note",""))):
                shots=backup
                return {"error":"Could not save choreography keyframe."}
        cursor+=count
    var report=abi114_report(bool(partition.get("motion_context",false)))
    if not report.overflow_shots.is_empty():
        shots=backup
        return {"error":"Choreography exceeds the four available H3 guide slots."}
    return {"added_shots":groups.size(),"total_phases":cursor,"warning":"Pose guides require rendering and physical-contact review."}

## Mirror DirectorShotArchive.renderPlanForH3: author on 0..55 and map once
## to the selected native duration. Diagnose collapsed/colliding poses before
## leasing a shot that the phone cannot decode into distinct timed guides.
static func phone_guide_frame(frame: int, phone_frames: int) -> int:
    return floori(float(frame*(phone_frames-1)+27)/55.0)

func duration_issues(phone_frames: int, indices: Variant=null) -> Array[Dictionary]:
    var issues: Array[Dictionary]=[]
    if phone_frames<2:return issues # no phone duration selected
    for i in range(shots.size()):
        if indices!=null and i not in indices:continue
        var previous=0
        for key in shots[i].keyframes:
            var target=phone_guide_frame(int(key.frame),phone_frames)
            if target<=previous or target>=phone_frames-1:
                issues.append({"shot":i+1,"frame":int(key.frame),"phone_frame":target})
            previous=target
    return issues

## Report required pose-guide images at the selected phone's actual resolution.
## null indices means all shots; an empty array means no pending shots.
## A continuous opening is supplied by the previous generated ending frame.
func guide_readiness_report(motion_context: bool=false, expected_size: Vector2i=Vector2i.ZERO, indices: Variant=null) -> Dictionary:
    var budget=abi114_report(motion_context)
    var overflow=[]
    for number in budget.overflow_shots:
        if indices==null or number-1 in indices:overflow.append(number)
    var missing=[]
    var tasks=[]
    for i in range(shots.size()):
        if indices!=null and i not in indices:continue
        var shot=shots[i]
        var continuation=i>0 and shot.transition=="continuous"
        var absent=[]
        if not continuation and not guide_matches_size(str(shot.start_guide),expected_size):
            absent.append("start")
            tasks.append({"shot":i,"side":"start","scene":shot.start})
        for j in range(shot.keyframes.size()):
            var key=shot.keyframes[j]
            if not guide_matches_size(str(key.get("guide","")),expected_size):
                absent.append("frame "+str(key.frame))
                tasks.append({"shot":i,"side":"key","key_index":j,"scene":key.scene})
        if not guide_matches_size(str(shot.end_guide),expected_size):
            absent.append("end")
            tasks.append({"shot":i,"side":"end","scene":shot.end})
        if not absent.is_empty():
            missing.append({"shot":i+1,"missing":absent})
    return {"ready":missing.is_empty() and overflow.is_empty(),"missing_guides":missing,"overflow_shots":overflow,"tasks":tasks}

## Read only the bounded PNG header during calendar checks, not every full
## image on the UI thread. Native staging still validates the actual pixels.
## Vector2i.ZERO permits any valid dimensions for offline authoring.
static func guide_matches_size(path: String, expected_size: Vector2i=Vector2i.ZERO) -> bool:
    if path.strip_edges().is_empty():return false
    var file=FileAccess.open(path,FileAccess.READ)
    if file==null or file.get_length()<45:return false
    if file.get_buffer(8)!=PackedByteArray([137,80,78,71,13,10,26,10]):return false
    file.big_endian=true
    if file.get_32()!=13 or file.get_buffer(4)!=PackedByteArray([73,72,68,82]):return false
    var width=file.get_32()
    var height=file.get_32()
    if width<1 or height<1 or width>4096 or height>4096:return false
    return expected_size==Vector2i.ZERO or expected_size==Vector2i(width,height)
