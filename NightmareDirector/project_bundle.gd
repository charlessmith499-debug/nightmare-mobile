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
        for key in ["reference","asset","scan_asset"]:
            var path=str(item.get(key,""))
            if not _add_asset(path,mapping,assets):return false
            if path!="":item[key]=mapping[path]
        for role in item.get("photo_views",{}):
            var path=str(item.photo_views[role])
            if not _add_asset(path,mapping,assets):return false
            item.photo_views[role]=mapping[path]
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
    for item in current.items:item.erase("scan_asset")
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

# An editable backup is intentionally a different profile from the H3 render
# interchange. It accepts empty calendars and missing guides, preserves raw
# edits, and contains actual asset bytes rather than private Android paths.
const BACKUP_PROFILE="Director.EditableBackup.1"
const BACKUP_MAX_BYTES=536870912
const BACKUP_MAX_METADATA=33554432
const BACKUP_EXTENSIONS=["png","jpg","jpeg","webp","glb","mp3","wav"]

static func _digest(bytes: PackedByteArray) -> String:
    var h=HashingContext.new()
    h.start(HashingContext.HASH_SHA256)
    h.update(bytes)
    return h.finish().hex_encode()

static func _map_backup_timeline(data: Dictionary,mapping: Dictionary,assets: Dictionary) -> bool:
    for photo in data.get("source_workflow",{}).get("photos",[]):
        if not _add_asset(photo.asset,mapping,assets):return false
        photo.asset=mapping[photo.asset]
    for shot in data.shots:
        for side in ["start","end"]:
            if not _map_scene(shot[side],mapping,assets):return false
            var key=side+"_guide"
            var guide: String=shot[key]
            if not _add_asset(guide,mapping,assets):return false
            if guide!="":shot[key]=mapping[guide]
        for frame in shot.keyframes:
            if not _map_scene(frame.scene,mapping,assets):return false
            var guide: String=frame.guide
            if not _add_asset(guide,mapping,assets):return false
            if guide!="":frame.guide=mapping[guide]
    return true

static func write_backup(path: String,project: Dictionary) -> String:
    var Timeline=preload("res://shot_timeline.gd")
    var timeline=Timeline.new()
    if project.get("schema")!=3 or not project.get("timeline") is Dictionary or not timeline.from_dict(project.timeline) or not project.get("scene") is Dictionary or not timeline.valid_capture(project.scene):return "Backup failed: invalid editable project."
    var mapped=project.duplicate(true)
    var mapping={}
    var assets={}
    if not _map_scene(mapped.scene,mapping,assets) or not _map_backup_timeline(mapped.timeline,mapping,assets):return "Backup failed: a project asset is missing."
    var soundtrack: String=mapped.get("soundtrack","")
    if not _add_asset(soundtrack,mapping,assets):return "Backup failed: soundtrack missing."
    mapped.soundtrack=mapping.get(soundtrack,"")
    var project_bytes=JSON.stringify(mapped).to_utf8_buffer()
    if project_bytes.size()>BACKUP_MAX_METADATA:return "Backup failed: project metadata exceeds 32 MB."
    var asset_entries={}
    var total=project_bytes.size()
    for name in assets:
        var asset=assets[name]
        if name.get_extension() not in BACKUP_EXTENSIONS:return "Backup failed: unsupported asset format."
        total+=int(asset.bytes)
        if total>BACKUP_MAX_BYTES:return "Backup failed: editable project exceeds 512 MB."
        asset_entries[name]={"sha256":asset.sha256,"bytes":asset.bytes}
    var manifest={"profile":BACKUP_PROFILE,"schema":1,"project":{"bytes":project_bytes.size(),"sha256":_digest(project_bytes)},"assets":asset_entries}
    var manifest_bytes=JSON.stringify(manifest).to_utf8_buffer()
    if manifest_bytes.size()>BACKUP_MAX_METADATA:return "Backup failed: asset manifest too large."
    var destination=ProjectSettings.globalize_path(path)
    var temporary=destination+".part"
    var zip=ZIPPacker.new()
    if zip.open(temporary)!=OK:return "Backup failed: cannot write ZIP."
    var ok=_zip_entry(zip,"Metadata/manifest.json",manifest_bytes) and _zip_entry(zip,"Metadata/project.json",project_bytes)
    for name in assets:
        if not ok:break
        var bytes=FileAccess.get_file_as_bytes(assets[name].source)
        ok=bytes.size()==assets[name].bytes and _digest(bytes)==assets[name].sha256 and _zip_entry(zip,name,bytes)
    var closed=zip.close()
    if not ok or closed!=OK or DirAccess.rename_absolute(temporary,destination)!=OK:
        DirAccess.remove_absolute(temporary)
        return "Backup failed: ZIP was not committed."
    return "Editable backup saved."

static func _backup_hash(value: Variant) -> bool:
    if not value is String or value.length()!=64:return false
    for c in value:
        if not "0123456789abcdef".contains(c):return false
    return true

static func _backup_size(value: Variant,maximum: int) -> bool:
    return (value is int or value is float) and is_finite(float(value)) and value==floor(value) and value>0 and value<=maximum

static func _restore_path(value: Variant,mapping: Dictionary) -> Variant:
    if not value is String:return null
    if value.is_empty():return ""
    return mapping.get(value,null)

static func _restore_scene_paths(scene: Variant,mapping: Dictionary) -> bool:
    if not scene is Dictionary or not scene.get("items") is Array:return false
    var background=_restore_path(scene.get("background",""),mapping)
    if background==null:return false
    scene.background=background
    for item in scene.items:
        if not item is Dictionary:return false
        for key in ["reference","asset","scan_asset"]:
            var path=_restore_path(item.get(key,""),mapping)
            if path==null:return false
            if item.has(key) or path!="":item[key]=path
        if not item.get("photo_views",{}) is Dictionary:return false
        for role in item.get("photo_views",{}):
            var path=_restore_path(item.photo_views[role],mapping)
            if path==null:return false
            item.photo_views[role]=path
    return true

static func _restore_project_paths(project: Variant,mapping: Dictionary) -> bool:
    if not project is Dictionary or project.get("schema")!=3 or not project.get("timeline") is Dictionary or not project.timeline.get("shots") is Array:return false
    if not _restore_scene_paths(project.get("scene"),mapping):return false
    var soundtrack=_restore_path(project.get("soundtrack",""),mapping)
    if soundtrack==null:return false
    project.soundtrack=soundtrack
    var source=project.timeline.get("source_workflow",{})
    if not preload("res://phone_workflow.gd").valid_source(source):return false
    for photo in source.get("photos",[]):
        var path=_restore_path(photo.asset,mapping)
        if path==null:return false
        photo.asset=path
    for shot in project.timeline.shots:
        if not shot is Dictionary or not shot.get("keyframes") is Array:return false
        for side in ["start","end"]:
            if not _restore_scene_paths(shot.get(side),mapping):return false
            var key=side+"_guide"
            var guide=_restore_path(shot.get(key),mapping)
            if guide==null:return false
            shot[key]=guide
        for frame in shot.keyframes:
            if not frame is Dictionary or not _restore_scene_paths(frame.get("scene"),mapping):return false
            var guide=_restore_path(frame.get("guide"),mapping)
            if guide==null:return false
            frame.guide=guide
    return true

static func _read_backup_archive(zip: ZIPReader,asset_dir: String) -> Dictionary:
    var files: Array[String]=[]
    var directories={}
    for name in zip.get_files():
        # Godot's ZIPPacker adds explicit directory records. Only these
        # archive-owned folders are allowed, and never extract directories.
        if name.ends_with("/"):
            if name not in ["Metadata/","Assets/"] or directories.has(name):return {}
            directories[name]=true
        else:files.append(name)
    if files.size()>10002:return {}
    if not "Metadata/manifest.json" in files or not "Metadata/project.json" in files:return {}
    var manifest_bytes=zip.read_file("Metadata/manifest.json")
    if manifest_bytes.size()>BACKUP_MAX_METADATA:return {}
    var manifest=JSON.parse_string(manifest_bytes.get_string_from_utf8())
    if not manifest is Dictionary or manifest.get("profile")!=BACKUP_PROFILE or manifest.get("schema")!=1 or not manifest.get("project") is Dictionary or not manifest.get("assets") is Dictionary:return {}
    var meta=manifest.project
    if not _backup_size(meta.get("bytes"),BACKUP_MAX_METADATA) or not _backup_hash(meta.get("sha256")):return {}
    var project_bytes=zip.read_file("Metadata/project.json")
    if project_bytes.size()!=meta.bytes or _digest(project_bytes)!=meta.sha256:return {}
    var project=JSON.parse_string(project_bytes.get_string_from_utf8())
    var mapping={}
    var total=int(meta.bytes)
    var expected={"Metadata/manifest.json":true,"Metadata/project.json":true}
    for name in manifest.assets:
        var descriptor=manifest.assets[name]
        if not name is String or not descriptor is Dictionary or not _backup_hash(descriptor.get("sha256")) or not _backup_size(descriptor.get("bytes"),200000000):return {}
        var ext=name.get_extension()
        if ext not in BACKUP_EXTENSIONS or name!="Assets/"+descriptor.sha256+"."+ext:return {}
        if not name in files:return {}
        total+=int(descriptor.bytes)
        if total>BACKUP_MAX_BYTES:return {}
        expected[name]=true
        mapping[name]=asset_dir.path_join(name.get_file())
    if files.size()!=expected.size():return {}
    for name in files:
        if not expected.has(name):return {}
        expected.erase(name) # duplicate names are invalid
    if not _restore_project_paths(project,mapping):return {}
    var timeline=preload("res://shot_timeline.gd").new()
    if not timeline.from_dict(project.timeline) or not timeline.valid_capture(project.scene):return {}
    if DirAccess.make_dir_recursive_absolute(ProjectSettings.globalize_path(asset_dir))!=OK:return {}
    # Extract only declared, verified content-addressed files. A pre-existing
    # asset must match the declared hash; never overwrite it with foreign data.
    for name in manifest.assets:
        var descriptor=manifest.assets[name]
        var bytes=zip.read_file(name)
        if bytes.size()!=descriptor.bytes or _digest(bytes)!=descriptor.sha256:return {}
        var destination: String=mapping[name]
        if FileAccess.file_exists(destination):
            if FileAccess.get_sha256(destination)!=descriptor.sha256:return {}
        else:
            var temporary=destination+".part"
            var f=FileAccess.open(temporary,FileAccess.WRITE)
            if f==null:return {}
            f.store_buffer(bytes);f.flush();f.close()
            if FileAccess.get_sha256(temporary)!=descriptor.sha256 or DirAccess.rename_absolute(ProjectSettings.globalize_path(temporary),ProjectSettings.globalize_path(destination))!=OK:
                DirAccess.remove_absolute(ProjectSettings.globalize_path(temporary))
                return {}
    return project

static func read_backup(path: String,asset_dir: String) -> Dictionary:
    var source=FileAccess.open(path,FileAccess.READ)
    if source==null or source.get_length()<=0 or source.get_length()>BACKUP_MAX_BYTES+2*BACKUP_MAX_METADATA:return {}
    source.close()
    var zip=ZIPReader.new()
    if zip.open(path)!=OK:return {}
    var project=_read_backup_archive(zip,asset_dir)
    zip.close()
    return project
