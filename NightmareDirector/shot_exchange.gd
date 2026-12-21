extends RefCounted
## Director/Mobile protocol draft. Transport-independent; Mobile must implement matching handlers.
const VERSION=1
const STATES=["pending","generating","completed","approved","needs_review","failed"]

static func new_manifest(project_id: String, timeline: Dictionary) -> Dictionary:
    var entries=[]
    for i in range(timeline.get("shots",[]).size()):
        entries.append({"shot_id":"shot_%04d" % (i+1),"index":i,"revision":1,"status":"pending","clip_uri":"","ending_frames":[],"depends_on":"" if i==0 or timeline.shots[i].get("transition","continuous")=="cut" else "shot_%04d" % i,"result_revision":0})
    return {"protocol":"Nightmare.DirectorShotExchange","version":VERSION,"project_id":project_id,"shots":entries,"soundtrack_uri":"","assembly_status":"pending"}

static func shot_ready(manifest: Dictionary, timeline: Dictionary, index: int, references: Dictionary) -> Dictionary:
    if index<0 or index>=manifest.get("shots",[]).size() or index>=timeline.get("shots",[]).size():return {}
    var record=manifest.shots[index]
    var shot=timeline.shots[index]
    return {"type":"SHOT_READY","version":VERSION,"project_id":manifest.project_id,"shot_id":record.shot_id,"revision":record.revision,"index":index,"shot":shot.duplicate(true),"references":references.duplicate(true),"depends_on":record.depends_on,"previous_ending_frames":manifest.shots[index-1].ending_frames.duplicate(true) if record.depends_on!="" else []}

static func accept_complete(manifest: Dictionary, response: Dictionary) -> bool:
    if response.get("type")!="SHOT_COMPLETE" or response.get("version")!=VERSION or response.get("project_id")!=manifest.get("project_id"):return false
    for record in manifest.get("shots",[]):
        if record.shot_id!=response.get("shot_id"):continue
        if record.revision!=response.get("revision") or record.status not in ["generating","completed"]:return false
        if record.status=="completed":
            return record.clip_uri==response.get("clip_uri") and record.ending_frames==response.get("ending_frames")
        var uri=response.get("clip_uri","")
        var frames=response.get("ending_frames",[])
        if not uri is String or uri.is_empty() or not frames is Array or frames.is_empty():return false
        for frame in frames:
            if not frame is String or frame.is_empty():return false
        record.clip_uri=uri
        record.ending_frames=frames.duplicate(true)
        record.result_revision=record.revision
        record.status="completed"
        return true
    return false

static func revise_shot(manifest: Dictionary, index: int) -> bool:
    if index<0 or index>=manifest.get("shots",[]).size():return false
    var record=manifest.shots[index]
    record.revision+=1
    record.status="pending"
    record.clip_uri=""
    record.ending_frames=[]
    for j in range(index+1,manifest.shots.size()):
        if manifest.shots[j].depends_on==manifest.shots[j-1].shot_id:
            if manifest.shots[j].status in ["completed","approved"]:manifest.shots[j].status="needs_review"
        else:break
    return true

static func assemble_request(manifest: Dictionary) -> Dictionary:
    var clips=[]
    for record in manifest.get("shots",[]):
        if record.status!="approved" or record.clip_uri=="" or record.result_revision!=record.revision:return {}
        clips.append({"shot_id":record.shot_id,"revision":record.revision,"clip_uri":record.clip_uri})
    if clips.is_empty():return {}
    return {"type":"PROJECT_ASSEMBLE","version":VERSION,"project_id":manifest.project_id,"clips":clips,"soundtrack_uri":manifest.get("soundtrack_uri","")}

static func approve_shot(manifest: Dictionary, index: int) -> bool:
    if index<0 or index>=manifest.get("shots",[]).size():return false
    var record=manifest.shots[index]
    if record.status!="completed" or record.result_revision!=record.revision or record.clip_uri=="" or record.ending_frames.is_empty():return false
    record.status="approved"
    return true

static func mark_generating(manifest: Dictionary, index: int) -> bool:
    if index<0 or index>=manifest.get("shots",[]).size():return false
    var record=manifest.shots[index]
    if record.status!="pending":return false
    if record.depends_on!="":
        if index==0:return false
        var previous=manifest.shots[index-1]
        if previous.shot_id!=record.depends_on or previous.status!="approved" or previous.ending_frames.is_empty():return false
    record.status="generating"
    return true

static func save_manifest(manifest: Dictionary, path: String) -> bool:
    if not validate_manifest(manifest):return false
    var tmp=path+".tmp"
    var file=FileAccess.open(tmp,FileAccess.WRITE)
    if file==null:return false
    file.store_string(JSON.stringify(manifest,"  "))
    file.flush()
    file.close()
    var absolute=ProjectSettings.globalize_path(path)
    var temp_absolute=ProjectSettings.globalize_path(tmp)
    var dir=DirAccess.open(absolute.get_base_dir())
    if dir==null:return false
    var filename=absolute.get_file()
    var backup=filename+".bak"
    if dir.file_exists(backup):dir.remove(backup)
    if dir.file_exists(filename):
        if dir.rename(filename,backup)!=OK:return false
    if dir.rename(temp_absolute.get_file(),filename)!=OK:
        if dir.file_exists(backup):dir.rename(backup,filename)
        return false
    return true

static func load_manifest(path: String) -> Dictionary:
    if not FileAccess.file_exists(path):return {}
    var parsed=JSON.parse_string(FileAccess.get_file_as_string(path))
    if not parsed is Dictionary or not validate_manifest(parsed):return {}
    return parsed

static func validate_manifest(manifest: Dictionary) -> bool:
    if manifest.get("protocol")!="Nightmare.DirectorShotExchange" or manifest.get("version")!=VERSION:return false
    if not manifest.get("project_id") is String or manifest.project_id.is_empty():return false
    if not manifest.get("shots") is Array or manifest.shots.is_empty():return false
    var ids={}
    for record in manifest.shots:
        if not record is Dictionary:return false
        var id=record.get("shot_id","")
        if not id is String or id.is_empty() or ids.has(id):return false
        ids[id]=true
        if not record.get("revision") is int or record.revision<1:return false
        if not record.get("status") in STATES:return false
        if not record.get("ending_frames") is Array:return false
    return true
