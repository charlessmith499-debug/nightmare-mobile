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
    if response.get("type")!="SHOT_COMPLETE" or response.get("version")!=VERSION or response.get("project_id")!=manifest.get("project_id") or not valid_revision(response.get("revision")):return false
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

# Build the dependency graph from the currently edited timeline. The first
# shot has no predecessor, even when its authored transition is continuous.
static func _timeline_dependencies(manifest: Dictionary, timeline: Dictionary) -> Array[String]:
    var deps: Array[String]=[]
    var shots=timeline.get("shots",[])
    if not shots is Array or shots.size()!=manifest.shots.size():return deps
    for i in range(shots.size()):
        if not shots[i] is Dictionary:return []
        var transition=shots[i].get("transition","continuous")
        if transition not in ["cut","continuous"]:return []
        deps.append("" if i==0 or transition=="cut" else manifest.shots[i-1].shot_id)
    return deps

static func dependencies_match(manifest: Dictionary, timeline: Dictionary) -> bool:
    if not validate_manifest(manifest):return false
    var deps=_timeline_dependencies(manifest,timeline)
    if deps.is_empty():return false
    for i in range(deps.size()):
        if manifest.shots[i].depends_on!=deps[i]:return false
    return true

# A correction invalidates the selected shot and continuous dependents only.
# Follow the union of old/new dependency edges so changing a scene cut cannot
# accidentally retain a clip that was rendered against the previous boundary.
# Do not mutate anything when an affected revision is still generating.
static func revision_scope(manifest: Dictionary, timeline: Dictionary, index: int) -> Array[int]:
    if not validate_manifest(manifest) or index<0 or index>=manifest.shots.size():return []
    var deps=_timeline_dependencies(manifest,timeline)
    if deps.is_empty():return []
    var scope: Array[int]=[index]
    for j in range(index+1,manifest.shots.size()):
        var previous=manifest.shots[j-1].shot_id
        if manifest.shots[j].depends_on!=previous and deps[j]!=previous:break
        scope.append(j)
    for j in range(manifest.shots.size()):
        var record=manifest.shots[j]
        if j in scope:
            if record.status=="generating" or int(record.revision)>=2147483647:return []
        elif record.depends_on!=deps[j]:
            # An unrelated changed transition must receive its own correction.
            return []
    return scope

static func revise_shot(manifest: Dictionary, index: int, timeline: Dictionary={}) -> bool:
    if timeline.is_empty():
        # Compatibility for callers that only revise existing dependency edges.
        if not validate_manifest(manifest):return false
        timeline={"shots":[]}
        for record in manifest.shots:
            timeline.shots.append({"transition":"cut" if record.depends_on=="" else "continuous"})
    var scope=revision_scope(manifest,timeline,index)
    if scope.is_empty():return false
    var deps=_timeline_dependencies(manifest,timeline)
    for i in scope:
        var record=manifest.shots[i]
        var history=record.get("history",[]).duplicate(true)
        # Preserve the complete prior result and source revision. The original
        # request and returned image/clip files are immutable and are not deleted.
        history.append({"revision":int(record.revision),"status":record.status,
            "clip_uri":record.clip_uri,"ending_frames":record.ending_frames.duplicate(true),
            "depends_on":record.depends_on,"result_revision":int(record.result_revision)})
        record.history=history
        record.revision=int(record.revision)+1
        record.status="pending"
        record.clip_uri=""
        record.ending_frames=[]
        record.result_revision=0
        record.depends_on=deps[i]
    manifest.assembly_status="pending"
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

# JSON.parse_string represents numeric values as floats even when written as
# integer literals. Accept only exact integers in the bridge's Int range.
static func _whole_number(value: Variant, minimum: int, maximum: int) -> bool:
    if value is int:
        return value >= minimum and value <= maximum
    if value is float:
        return is_finite(value) and value == floor(value) and value >= minimum and value <= maximum
    return false

static func valid_revision(value: Variant) -> bool:
    return _whole_number(value,1,2147483647)

# Deep Variant equality distinguishes integer and floating-point container
# values even when the same JSON request was just written and read. Compare
# both sides in the persisted wire representation, not their in-memory types.
static func same_wire_payload(left: Variant, right: Variant) -> bool:
    if not left is Dictionary or not right is Dictionary:return false
    var a=JSON.parse_string(JSON.stringify(left))
    var b=JSON.parse_string(JSON.stringify(right))
    return a is Dictionary and b is Dictionary and a==b

static func _read_manifest(path: String) -> Dictionary:
    if not FileAccess.file_exists(path):return {}
    var parser=JSON.new()
    if parser.parse(FileAccess.get_file_as_string(path))!=OK:return {}
    var parsed=parser.data
    if not parsed is Dictionary or not validate_manifest(parsed):return {}
    # Normalize the JSON number representation before revision comparisons,
    # filename formatting, subsequent increments and protocol generation.
    parsed.version=int(parsed.version)
    for record in parsed.shots:
        record.index=int(record.index)
        record.revision=int(record.revision)
        record.result_revision=int(record.result_revision)
        for archived in record.get("history",[]):
            archived.revision=int(archived.revision)
            archived.result_revision=int(archived.result_revision)
    return parsed

static func save_manifest(manifest: Dictionary, path: String) -> bool:
    if not validate_manifest(manifest):return false
    var tmp=path+".tmp"
    var file=FileAccess.open(tmp,FileAccess.WRITE)
    if file==null:return false
    file.store_string(JSON.stringify(manifest,"  "))
    file.flush()
    file.close()
    # Check the persisted temporary copy before rotating any known-good state.
    if _read_manifest(tmp).is_empty():return false
    var absolute=ProjectSettings.globalize_path(path)
    var temp_absolute=ProjectSettings.globalize_path(tmp)
    var dir=DirAccess.open(absolute.get_base_dir())
    if dir==null:return false
    var filename=absolute.get_file()
    var backup=filename+".bak"
    if dir.file_exists(filename):
        if not _read_manifest(path).is_empty():
            # Until this rename succeeds, the primary remains recoverable.
            if dir.file_exists(backup) and dir.remove(backup)!=OK:return false
            if dir.rename(filename,backup)!=OK:return false
        else:
            # Never replace a good backup with a broken primary. Preserve
            # invalid bytes separately for diagnosis rather than deleting them.
            var corrupt=filename+".corrupt"
            var suffix=1
            while dir.file_exists(corrupt):
                corrupt=filename+".corrupt."+str(suffix)
                suffix+=1
            if dir.rename(filename,corrupt)!=OK:return false
    # On failure, retain the last valid backup. load_manifest can recover
    # without requiring the primary file to exist.
    if dir.rename(temp_absolute.get_file(),filename)!=OK:return false
    return true

static func load_manifest(path: String) -> Dictionary:
    var primary=_read_manifest(path)
    if not primary.is_empty():return primary
    return _read_manifest(path+".bak")

static func validate_manifest(manifest: Dictionary) -> bool:
    if manifest.get("protocol")!="Nightmare.DirectorShotExchange" or not _whole_number(manifest.get("version"),VERSION,VERSION):return false
    if not manifest.get("project_id") is String or manifest.project_id.is_empty():return false
    if not manifest.get("shots") is Array or manifest.shots.is_empty():return false
    var ids={}
    var previous_id=""
    for i in range(manifest.shots.size()):
        var record=manifest.shots[i]
        if not record is Dictionary:return false
        var id=record.get("shot_id","")
        if not id is String or id.is_empty() or ids.has(id):return false
        ids[id]=true
        if not _whole_number(record.get("index"),i,i):return false
        if not valid_revision(record.get("revision")):return false
        if not _whole_number(record.get("result_revision"),0,int(record.revision)):return false
        if not record.get("status") in STATES:return false
        if not record.get("clip_uri") is String or not record.get("ending_frames") is Array:return false
        if not record.get("depends_on") is String:return false
        if record.depends_on!="" and (i==0 or record.depends_on!=previous_id):return false
        for frame in record.ending_frames:
            if not frame is String or frame.is_empty():return false
        if record.status in ["completed","approved","needs_review"]:
            if record.clip_uri.is_empty() or record.ending_frames.is_empty() or record.result_revision!=record.revision:return false
        var history=record.get("history",[])
        if not history is Array:return false
        var last_revision=0
        for archived in history:
            if not archived is Dictionary or not valid_revision(archived.get("revision")):return false
            var archived_revision=int(archived.revision)
            if archived_revision<=last_revision or archived_revision>=int(record.revision):return false
            if not _whole_number(archived.get("result_revision"),0,archived_revision):return false
            if not archived.get("status") in STATES or archived.status=="generating":return false
            if not archived.get("clip_uri") is String or not archived.get("ending_frames") is Array or not archived.get("depends_on") is String:return false
            for frame in archived.ending_frames:
                if not frame is String or frame.is_empty():return false
            if archived.status in ["completed","approved","needs_review"]:
                if archived.clip_uri.is_empty() or archived.ending_frames.is_empty() or archived.result_revision!=archived.revision:return false
            last_revision=archived_revision
        previous_id=id
    return true
