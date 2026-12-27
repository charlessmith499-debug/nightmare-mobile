extends RefCounted
# Only durable state decides what may advance. No receipt, user setting, ABI
# number or persisted status can authorize a native render by itself.
const Exchange=preload("res://shot_exchange.gd")
const NATIVE_BLOCK="Render blocked. This build cannot verify Director-guided H3 generation on the phone."

static func blocked(reason: String) -> Dictionary:
    return {"action":"blocked","reason":reason}

static func verified_output(record: Dictionary) -> bool:
    if not record.has("clip_path"):return false
    if not FileAccess.file_exists(record.clip_path) or FileAccess.get_sha256(record.clip_path)!=record.clip_sha256:return false
    var hashes=record.get("ending_sha256",[])
    if not hashes is Array or hashes.is_empty() or hashes.size()!=record.ending_frames.size():return false
    for frame in record.ending_frames:
        if frame.get_base_dir()!=record.clip_path.get_base_dir() or frame.contains("..") or frame.contains("\\"):return false
        if not FileAccess.file_exists(frame) or Image.new().load(frame)!=OK:return false
    return Exchange.ending_hashes(record.ending_frames)==hashes

# Return a candidate for atomic persistence, never mutate the live checkpoint.
# Only the editor may dispatch, using its existing immutable request writer.
static func plan(manifest: Dictionary,wire: Dictionary,block_reason: String) -> Dictionary:
    if block_reason!="":return blocked(block_reason)
    if not Exchange.dependencies_match(manifest,wire):
        return blocked("Timeline changed. Revise the checkpoint before resuming.")
    if manifest.get("schedule","")!="running":return {"action":"idle"}
    if manifest.get("assembly_status")=="queued":return {"action":"idle"}
    var next=manifest.duplicate(true)
    var active=-1
    for i in range(next.shots.size()):
        if next.shots[i].status=="generating":
            if active>=0:return blocked("Multiple active shots require recovery.")
            active=i
    for i in range(next.shots.size()):
        var record=next.shots[i]
        match record.status:
            "approved":
                continue
            "completed":
                if not verified_output(record) or not Exchange.approve_shot(next,i):
                    return blocked("Shot %d needs a verified clip and ending frames." % (i+1))
            "generating":
                return {"action":"wait","index":i}
            "pending":
                if active>=0:return blocked("Another shot is active. Check the queue before resuming.")
                if i>0 and record.depends_on!="" and not verified_output(next.shots[i-1]):
                    return blocked("Previous shot media missing or changed.")
                return {"action":"dispatch","index":i,"checkpoint":next}
            _:
                return blocked("Correct shot %d before resuming." % (i+1))
    for record in next.shots:
        if not verified_output(record):return blocked("Restore missing or damaged shot media before assembly.")
    var request=Exchange.assemble_request(next)
    if request.is_empty():return blocked("Assembly requires all shot revisions.")
    next.assembly_status="queued"
    next.assembly_id=Exchange.assembly_key(request)
    next.schedule="idle"
    return {"action":"assemble","request":request,"checkpoint":next}
