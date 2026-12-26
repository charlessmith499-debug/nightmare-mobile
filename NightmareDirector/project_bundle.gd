extends RefCounted
## Portable Director v3 project interchange. NOT the strict legacy Director.SharedReference.1 zip.
## New Nightmare importer must read this manifest to bind each boundary guide.
static func _add_asset(path: String, mapping: Dictionary, assets: Dictionary) -> bool:
    if path=="":return true
    if mapping.has(path):return true
    var f=FileAccess.open(path,FileAccess.READ)
    if f==null or f.get_length()==0 or f.get_length()>200000000:return false
    var bytes=f.get_buffer(f.get_length());f.close()
    var h=HashingContext.new();h.start(HashingContext.HASH_SHA256);h.update(bytes)
    var hash=h.finish().hex_encode()
    var name="Assets/"+hash+"."+path.get_extension().to_lower()
    mapping[path]=name
    if not assets.has(name):assets[name]={"bytes":bytes.size(),"sha256":hash,"source":path}
    return true

static func _map_scene(scene: Dictionary, mapping: Dictionary, assets: Dictionary) -> bool:
    var bg=str(scene.get("background",""))
    if not _add_asset(bg,mapping,assets):return false
    if bg!="":scene.background=mapping[bg]
    for item in scene.items:
        for key in ["reference","asset"]:
            var path=str(item.get(key,""))
            if not _add_asset(path,mapping,assets):return false
            if path!="":item[key]=mapping[path]
    return true

static func _zip_entry(zip: ZIPPacker, name: String, bytes: PackedByteArray) -> bool:
    if zip.start_file(name)!=OK:return false
    var e=zip.write_file(bytes)
    var end=zip.close_file()
    return e==OK and end==OK

static func _node(id: String,kind: String,x: int,y: int,params: Dictionary,inputs: Dictionary) -> Dictionary:
    return {"id":id,"type":kind,"x":x,"y":y,"params":params,"inputs":inputs}
static func _workflow(timeline, mapped: Dictionary, soundtrack: String, mapping: Dictionary) -> Dictionary:
    # This graph follows the recovered node types/port names, but v3 import must resolve archive-relative URIs.
    var chars=timeline.characters()
    var first=mapped.shots[0]
    var paths={"reference":"","reference_character_2":"","reference_pose":first.start_guide,"reference_environment":first.start.get("background","")}
    if chars.size()>0:paths.reference=mapping.get(chars[0].get("reference",""),chars[0].get("reference",""))
    if chars.size()>1:paths.reference_character_2=mapping.get(chars[1].get("reference",""),chars[1].get("reference",""))
    # Every referenced identity must resolve to a bundled asset; never leave
    # an absolute Android source path in a portable H3 workflow.
    for port in ["reference","reference_character_2"]:
        if paths[port]!="" and not str(paths[port]).begins_with("Assets/"):
            paths[port]=""
    var nodes=[]
    var bind={}
    var missing=[]
    for port in paths:
        if paths[port]!="":
            nodes.append(_node(port,"core.image",0,nodes.size()*300,{"uri":paths[port]},{}))
            bind[port]=port+":image"
        else:missing.append(port)
    nodes.append(_node("description","core.prompt",0,1200,{"prompt":timeline.compile_prompt(),"negative":""},{}))
    bind["prompt"]="description:prompt"
    # Resolution, duration and frame rate belong to the phone's live H3
    # configuration. Never silently override them with Director defaults.
    var render_params={"soundtrack_wav":soundtrack if soundtrack.get_extension().to_lower()=="wav" else ""}
    nodes.append(_node("render","h3.sample",650,160,render_params,bind))
    nodes.append(_node("output","core.output",1100,160,{},{"media":"render:video"}))
    return {"format":2,"nodes":nodes,"requires":[],"director_binding":{"timeline":"Workflow/timeline.json","resolve_archive_paths":true,"use_current_h3_render_settings":true,"required_phone_settings":["width","height","frames","fps"],"missing_reference_ports":missing,"actor_count":chars.size(),"requires_more_than_two_identity_ports":chars.size()>2,"soundtrack":soundtrack}}
static func write(path: String, timeline, scene: Dictionary, soundtrack: String) -> String:
    if timeline.shots.is_empty():return "Export failed: add at least one shot first."
    var identity_errors=timeline.identity_issues()
    if not identity_errors.is_empty():
        return "Export failed: conflicting actor "+str(identity_errors[0].actor_id)+" "+str(identity_errors[0].field)+". Resolve identity before export."
    var dialogue_errors=timeline.dialogue_issues()
    if not dialogue_errors.is_empty():
        return "Export failed: shot %d has %s. Correct its speaker mapping first." % [dialogue_errors[0].shot,dialogue_errors[0].reason]
    var data=timeline.wire_dict()
    var mapping={};var assets={}
    var current=scene.duplicate(true)
    if not _map_scene(current,mapping,assets):return "Export failed: missing scene asset."
    # Character identity references are stored on the timeline, not necessarily
    # among the scene items. Bundle them explicitly before writing the H3 graph.
    for character in timeline.characters():
        var identity=str(character.get("reference",""))
        if identity!="" and not _add_asset(identity,mapping,assets):
            return "Export failed: character reference image missing."
    for shot in data.shots:
        for side in ["start","end"]:
            if not _map_scene(shot[side],mapping,assets):return "Export failed: shot asset missing."
            var key=side+"_guide"
            var guide=str(shot[key])
            if not _add_asset(guide,mapping,assets):return "Export failed: guide image missing."
            if guide!="":shot[key]=mapping[guide]
        for keyframe in shot.keyframes:
            if not _map_scene(keyframe.scene,mapping,assets):return "Export failed: keyframe scene asset missing."
            var guide=str(keyframe.guide)
            if not _add_asset(guide,mapping,assets):return "Export failed: keyframe guide missing."
            if guide!="":keyframe.guide=mapping[guide]
    if not _add_asset(soundtrack,mapping,assets):return "Export failed: soundtrack missing."
    var public_assets={}
    for name in assets:public_assets[name]={"bytes":assets[name].bytes,"sha256":assets[name].sha256}
    var missing_guides=[]
    for i in range(data.shots.size()):
        var shot=data.shots[i]
        if shot.start_guide=="":missing_guides.append({"shot":i+1,"frame":0})
        if shot.end_guide=="":missing_guides.append({"shot":i+1,"frame":55})
        for keyframe in shot.keyframes:
            if keyframe.guide=="":missing_guides.append({"shot":i+1,"frame":int(keyframe.frame)})
    var abi=timeline.abi114_report()
    # An exported render package must be consumable, not merely a valid ZIP.
    # Keep incomplete work in the editable project save; refuse unusable H3 exports.
    if not missing_guides.is_empty():
        return "Export failed: %d missing shot guide images. Capture every start, end and keyframe guide first." % missing_guides.size()
    if not abi.overflow_shots.is_empty():
        return "Export failed: H3 supports at most 4 guides per shot. Reduce guides in shots %s." % str(abi.overflow_shots)
    var manifest={"abi114_guide_report":abi,"missing_guide_images":missing_guides,"workflow":"Workflow/shot.json","schema":1,"profile":"Director.ShotGuides.1","model":"MiniMax H3 Reference","render_settings_source":"phone_current_h3","required_phone_settings":["width","height","frames","fps"],"guide_frames_per_part":56,"shared_boundary_guide_frames":1,"total_guide_frames":timeline.frame_count(),"shots":data.shots.size(),"prompt":"Workflow/prompt.txt","timeline":"Workflow/timeline.json","scene":"Metadata/scene.json","soundtrack":mapping.get(soundtrack,""),"assets":public_assets}
    var destination=ProjectSettings.globalize_path(path)
    var tmp=destination+".tmp"
    var zip=ZIPPacker.new()
    if zip.open(tmp)!=OK:return "Export failed: cannot open destination."
    var ok=true
    for name in assets:
        if not _zip_entry(zip,name,FileAccess.get_file_as_bytes(assets[name].source)):ok=false;break
    if ok:ok=_zip_entry(zip,"Metadata/manifest.json",JSON.stringify(manifest,"  ").to_utf8_buffer())
    if ok:ok=_zip_entry(zip,"Metadata/scene.json",JSON.stringify(current,"  ").to_utf8_buffer())
    if ok:ok=_zip_entry(zip,"Workflow/timeline.json",JSON.stringify(data,"  ").to_utf8_buffer())
    if ok:ok=_zip_entry(zip,"Workflow/prompt.txt",timeline.compile_prompt().to_utf8_buffer())
    if ok:ok=_zip_entry(zip,"Workflow/shot.json",JSON.stringify(_workflow(timeline,data,mapping.get(soundtrack,""),mapping),"  ").to_utf8_buffer())
    var end=zip.close()
    if not ok or end!=OK:
        DirAccess.remove_absolute(tmp);return "Export failed: ZIP incomplete."
    if DirAccess.rename_absolute(tmp,destination)!=OK:
        DirAccess.remove_absolute(tmp);return "Export failed: cannot commit destination."
    return "Director project exported. Per-shot H3 importer required."+(" Missing rendered guides: "+str(missing_guides.size())+"." if not missing_guides.is_empty() else "")+(" ABI114 guide limit exceeded in shots "+str(abi.overflow_shots)+"; split or edit explicitly before H3 render." if not abi.overflow_shots.is_empty() else "")
