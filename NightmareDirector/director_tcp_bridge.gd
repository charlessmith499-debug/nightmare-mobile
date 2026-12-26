extends RefCounted
## Transport over an Android Wi-Fi Direct group only. Pairing is managed by the native plugin.
## Messages: {"token":"...","type":"PULL"} -> QUEUED or EMPTY
## {"token":"...","type":"SHOT_COMPLETE","result":{...},"images":[{"name":"...png","base64":"..."}]} -> RECEIVED
const Exchange=preload("res://shot_exchange.gd")
const Media=preload("res://director_media_transfer.gd")
const PROTOCOL_VERSION = 1
var compatibility_error=""
const PORT = 47651
const MAX_MESSAGE = 64 * 1024 * 1024
const MAX_IMAGE = 6 * 1024 * 1024
var server: TCPServer = TCPServer.new()
var peer: StreamPeerTCP
var buffer: PackedByteArray = PackedByteArray()
var secret = ""
var incoming_dir = ""
var outgoing_dir = ""
var processed_dir = ""
const LEASE_SECONDS = 120
const MAX_FRAMES = 8
var leases: Dictionary = {}

func start(token: String, incoming: String, outgoing: String, bind_address: String, processed: String="") -> int:
    if token.length() < 16 or bind_address.is_empty():return ERR_INVALID_PARAMETER
    if server.is_listening():stop()
    # A new connection session must not inherit outstanding shot leases.
    leases.clear()
    control_reports.clear()
    secret=token
    incoming_dir=incoming
    outgoing_dir=outgoing
    processed_dir=processed
    DirAccess.make_dir_recursive_absolute(ProjectSettings.globalize_path(incoming_dir))
    var saved_path=incoming_dir.path_join("bridge_control_state.json")
    control_state={}
    if FileAccess.file_exists(saved_path):
        var saved=JSON.parse_string(FileAccess.get_file_as_string(saved_path))
        if saved is Dictionary:control_state=saved
    # The Wi-Fi Direct listener must never silently bind to every interface.
    # Bind address comes from the native Android group-owner address.
    if not bind_address.is_valid_ip_address():
        secret=""
        control_state={}
        return ERR_INVALID_PARAMETER
    var listen_error=server.listen(PORT, bind_address)
    if listen_error!=OK:
        secret=""
        control_state={}
    return listen_error

func stop() -> void:
    if peer != null:peer.disconnect_from_host()
    peer=null
    server.stop()
    buffer.clear()
    leases.clear()
    control_reports.clear()
    secret=""

func poll() -> void:
    if not server.is_listening():return
    if peer == null and server.is_connection_available():
        peer=server.take_connection()
        control_reports.clear()
        buffer.clear()
    if peer == null:return
    peer.poll()
    if peer.get_status()!=StreamPeerTCP.STATUS_CONNECTED:
        peer=null
        buffer.clear()
        return
    var available=peer.get_available_bytes()
    if available>0:
        if available+buffer.size()>MAX_MESSAGE:
            _reply({"type":"ERROR","reason":"message too large"})
            peer.disconnect_from_host()
            peer=null
            buffer.clear()
            return
        var received=peer.get_data(available)
        if received[0]!=OK:return
        buffer.append_array(received[1])
    var newline=buffer.find(10)
    while newline>=0:
        if newline>MAX_MESSAGE:
            _reply({"type":"ERROR","reason":"message too large"})
            peer.disconnect_from_host()
            peer=null
            buffer.clear()
            return
        var line=buffer.slice(0,newline).get_string_from_utf8()
        buffer=buffer.slice(newline+1)
        var message=JSON.parse_string(line)
        if not message is Dictionary or message.get("token","")!=secret:
            _reply({"type":"ERROR","reason":"unauthorized or malformed"})
            # Do not allow an unauthenticated peer to monopolize the bridge.
            peer.disconnect_from_host()
            peer=null
            buffer.clear()
            return
        elif message.get("bridge_version")!=PROTOCOL_VERSION:
            compatibility_error="Incompatible phone bridge version. Update both apps and pair again."
            _reply({"type":"ERROR","reason":compatibility_error})
            peer.disconnect_from_host()
            peer=null
            buffer.clear()
            return
        compatibility_error=""
        if message.get("type")=="PULL":
            _pull()
        elif message.get("type")=="ASSET_CHUNK":
            _asset_chunk(message.get("payload"))
        elif message.get("type")=="SHOT_COMPLETE":
            _receive(message)
        elif message.get("type")=="RENDER_STATUS":
            _receive_control_state(message, "RENDER_STATUS")
        elif message.get("type")=="H3_SETTINGS":
            _receive_control_state(message, "H3_SETTINGS")
        else:
            _reply({"type":"ERROR","reason":"unsupported message"})
        newline=buffer.find(10)

func _reply(payload: Dictionary) -> void:
    if peer!=null and peer.get_status()==StreamPeerTCP.STATUS_CONNECTED:
        peer.put_data((JSON.stringify(payload)+"\n").to_utf8_buffer())

## Persist small, authenticated phone-originated state messages for the Director UI.
## This is additive to the legacy shot protocol; no phone command is assumed.
const MAX_CONTROL_BYTES = 32 * 1024
var control_state: Dictionary = {}
const MAX_STATUS_PROJECTS = 32
const STATUS_FRESH_MS = 30000
# Monotonic receipt times belong to this socket only; never persisted.
var control_reports: Dictionary = {}

func _ascii_token(value: Variant, alphabet: String, limit: int) -> bool:
    if not value is String or value.is_empty() or value.length()>limit:return false
    for ch in value:
        if not alphabet.contains(ch):return false
    return true

func _valid_render_status(payload: Variant) -> bool:
    if not payload is Dictionary:return false
    var alphabet="ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-"
    var progress=payload.get("progress_percent")
    return _ascii_token(payload.get("project_id"),alphabet,128) and _ascii_token(payload.get("shot_id"),alphabet,128) and _ascii_token(payload.get("status"),"abcdefghijklmnopqrstuvwxyz_",40) and _valid_revision(payload.get("revision")) and (progress is int or progress is float) and is_finite(float(progress)) and float(progress)>=0 and float(progress)<=100 and float(progress)==floor(float(progress))

func _valid_h3_settings(payload: Variant) -> bool:
    if not payload is Dictionary:return false
    for key in ["width","height","frames"]:
        if not _valid_revision(payload.get(key)):return false
    var fps=payload.get("fps")
    return (fps is int or fps is float) and is_finite(float(fps)) and float(fps)>0.0

func phone_settings() -> Dictionary:
    var saved=control_state.get("H3_SETTINGS",{})
    return saved.duplicate(true) if _valid_h3_settings(saved) else {}

func phone_settings_unavailable() -> bool:
    var saved=control_state.get("H3_SETTINGS",{})
    return saved is Dictionary and saved.size()==1 and saved.get("available") is bool and not saved.available

func render_status_for(project: String) -> Dictionary:
    var reports=control_state.get("RENDER_STATUS_BY_PROJECT",{})
    var saved=reports.get(project,{}) if reports is Dictionary else {}
    return saved.duplicate(true) if _valid_render_status(saved) and saved.project_id==project else {}

func matching_render_status(project: String, manifest: Dictionary) -> Dictionary:
    if manifest.get("project_id")!=project:return {}
    var report=render_status_for(project)
    if report.is_empty():return {}
    for record in manifest.get("shots",[]):
        if record is Dictionary and record.get("shot_id")==report.shot_id and record.get("revision")==report.revision:
            return report
    return {}

func is_control_live(kind: String, project: String="") -> bool:
    if peer==null or peer.get_status()!=StreamPeerTCP.STATUS_CONNECTED:return false
    var key=kind+":"+project
    if not control_reports.has(key):return false
    return kind=="H3_SETTINGS" or Time.get_ticks_msec()-int(control_reports[key])<=STATUS_FRESH_MS

func _receive_control_state(message: Dictionary, kind: String) -> void:
    var payload=message.get("payload")
    if not payload is Dictionary:
        _reply({"type":"ERROR","reason":"invalid control payload"})
        return
    var raw=JSON.stringify(payload).to_utf8_buffer()
    if raw.size()>MAX_CONTROL_BYTES:
        _reply({"type":"ERROR","reason":"control payload too large"})
        return
    var state=control_state.duplicate(true)
    var project=""
    var evicted=""
    if kind=="RENDER_STATUS":
        if not _valid_render_status(payload):
            _reply({"type":"ERROR","reason":"invalid render status identity, revision or progress"})
            return
        project=payload.project_id
        # Media readiness is a claim about a specific leased shot, never a
        # generic heartbeat. Do not display it for an unqueued or stale shot.
        if payload.status=="media_ready" and not _result_matches_outgoing(
            project,str(payload.shot_id),int(payload.revision)
        ):
            _reply({"type":"ERROR","reason":"media readiness does not match a queued shot"})
            return
        var previous=render_status_for(project)
        if not previous.is_empty() and previous.shot_id==payload.shot_id and previous.revision>payload.revision:
            _reply({"type":"ERROR","reason":"stale render status revision"})
            return
        var reports=state.get("RENDER_STATUS_BY_PROJECT",{})
        if not reports is Dictionary:reports={}
        # Store only bounded, validated fields; telemetry cannot commit a shot.
        reports.erase(project)
        if reports.size()>=MAX_STATUS_PROJECTS:
            evicted=reports.keys().front()
            reports.erase(evicted)
        reports[project]={"project_id":project,"shot_id":payload.shot_id,"revision":int(payload.revision),"status":payload.status,"progress_percent":int(payload.progress_percent)}
        state.erase("RENDER_STATUS") # Unversioned legacy reports are not authoritative.
        state["RENDER_STATUS_BY_PROJECT"]=reports
    elif kind=="H3_SETTINGS":
        if payload.size()==1 and payload.get("available") is bool and not payload.available:
            state[kind]={"available":false}
        elif not payload.has("available") and _valid_h3_settings(payload):
            state[kind]={"width":int(payload.width),"height":int(payload.height),"frames":int(payload.frames),"fps":float(payload.fps)}
        else:
            _reply({"type":"ERROR","reason":"invalid H3 settings"})
            return
    else:
        _reply({"type":"ERROR","reason":"unsupported control payload"})
        return
    var destination=incoming_dir.path_join("bridge_control_state.json")
    var temp=destination+".part"
    if not _write_bytes(temp,JSON.stringify(state).to_utf8_buffer()) or not _rename_file(temp,destination):
        _reply({"type":"ERROR","reason":"control state persistence failed"})
        return
    control_state=state
    if not evicted.is_empty():control_reports.erase("RENDER_STATUS:"+evicted)
    control_reports[kind+":"+project]=Time.get_ticks_msec()
    _reply({"type":"ACK","for":kind})

# The editor moves consumed receipts out of the inbox. They remain authoritative
# for retries after a lost acknowledgement or a restart during queue cleanup.
func _receipt(project: String, shot: String, revision: int) -> String:
    var name="bridge_%s_%s_r%d.json" % [project,shot,revision]
    if processed_dir!="" and FileAccess.file_exists(processed_dir.path_join(name)):
        return processed_dir.path_join(name)
    return incoming_dir.path_join(name)

func _pull() -> void:
    var dir=DirAccess.open(outgoing_dir)
    if dir==null:
        _reply({"type":"EMPTY"})
        return
    var files=dir.get_files()
    files.sort()
    for name in files:
        if not name.ends_with(".json"):continue
        var now=Time.get_unix_time_from_system()
        if leases.has(name) and now-float(leases[name])<LEASE_SECONDS:continue
        var parsed=JSON.parse_string(FileAccess.get_file_as_string(outgoing_dir.path_join(name)))
        if not parsed is Dictionary:continue
        # Only deliver validated render and final-assembly requests.
        # Assembly is a distinct protocol message, not a SHOT_READY payload.
        if not _safe_id(str(parsed.get("project_id",""))):continue
        var message_type=str(parsed.get("type",""))
        if message_type=="SHOT_READY":
            if not _safe_id(str(parsed.get("shot_id",""))):continue
            if not _valid_revision(parsed.get("revision")):continue
            if FileAccess.file_exists(_receipt(str(parsed.project_id),str(parsed.shot_id),int(parsed.revision))):continue
            if not parsed.get("shot") is Dictionary:continue
            if not parsed.get("references") is Dictionary:continue
        elif message_type=="PROJECT_ASSEMBLE":
            var clips=parsed.get("clips")
            if not clips is Array or clips.is_empty() or clips.size()>256:continue
            if not parsed.get("soundtrack_uri","") is String:continue
            var valid_clips=true
            var seen_shots={}
            for clip in clips:
                if not clip is Dictionary:
                    valid_clips=false
                    break
                var clip_id=str(clip.get("shot_id",""))
                if not _safe_id(clip_id) or seen_shots.has(clip_id) or not _valid_revision(clip.get("revision")) or not clip.get("clip_uri") is String or str(clip.clip_uri).is_empty():
                    valid_clips=false
                    break
                seen_shots[clip_id]=true
            if not valid_clips:continue
        else:
            continue
        var queued_reply={"type":"QUEUED","filename":name,"payload":parsed}
        if (JSON.stringify(queued_reply)+"\n").to_utf8_buffer().size()>1048576:
            _reply({"type":"ERROR","reason":"queued payload too large"})
            return
        leases[name]=now
        _reply(queued_reply)
        return
    _reply({"type":"EMPTY"})

## Only an exact, still-queued shot revision may authorize a content hash.
func _asset_chunk(request: Variant) -> void:
    var error={"type":"ERROR","reason":"media unavailable or invalid request"}
    if not request is Dictionary or not _ascii_token(request.get("project_id"),"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-",128) or not _ascii_token(request.get("shot_id"),"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-",128) or not _valid_revision(request.get("revision")) or not Media.sha_valid(request.get("sha256")):
        _reply(error)
        return
    var dir=DirAccess.open(outgoing_dir)
    if dir!=null:
        for filename in dir.get_files():
            if not filename.ends_with(".json"):continue
            var queued=JSON.parse_string(FileAccess.get_file_as_string(outgoing_dir.path_join(filename)))
            if not queued is Dictionary or queued.get("type")!="SHOT_READY" or queued.get("project_id")!=request.project_id or queued.get("shot_id")!=request.shot_id or not _valid_revision(queued.get("revision")) or queued.revision!=request.revision:continue
            var result=Media.chunk(queued.get("media_manifest"),request.sha256,request.get("offset"),outgoing_dir.path_join("media"))
            if not result.is_empty():
                result.merge({"type":"ASSET_CHUNK","project_id":request.project_id,"shot_id":request.shot_id,"revision":request.revision})
                leases[filename]=Time.get_unix_time_from_system()
                _reply(result)
                return
    _reply(error)

## A result is committed only after every frame is safely staged. Retries are
## idempotent; a conflicting retry cannot replace a previous shot or frame.
func _receive(message: Dictionary) -> void:
    var result=message.get("result")
    var images=message.get("images",[])
    if not result is Dictionary or result.get("type")!="SHOT_COMPLETE" or not images is Array or images.is_empty() or images.size()>MAX_FRAMES:
        _reply({"type":"ERROR","reason":"invalid result"})
        return
    # Never acknowledge a result that the checkpoint consumer must reject.
    if result.get("version")!=Exchange.VERSION or not result.get("clip_uri") is String or result.clip_uri.strip_edges().is_empty() or not result.get("project_id") is String or not result.get("shot_id") is String:
        _reply({"type":"ERROR","reason":"incompatible result version, identity or missing clip"})
        return
    var project=str(result.get("project_id",""))
    var shot=str(result.get("shot_id",""))
    var revision=result.get("revision",0)
    if not _safe_id(project) or not _safe_id(shot) or not _valid_revision(revision):
        _reply({"type":"ERROR","reason":"invalid shot identity"})
        return
    var destination=_receipt(project,shot,revision)
    if not FileAccess.file_exists(destination) and not _result_matches_outgoing(project,shot,revision):
        _reply({"type":"ERROR","reason":"shot not queued or revision is stale"})
        return
    var frames=result.get("ending_frames",[])
    if not frames is Array or frames.size()!=images.size():
        _reply({"type":"ERROR","reason":"frame count mismatch"})
        return
    var staged=[]
    var unique_names={}
    for i in range(images.size()):
        var entry=images[i]
        if not entry is Dictionary or not entry.get("name") is String or not entry.get("base64") is String:
            _reply({"type":"ERROR","reason":"invalid image"})
            return
        var name: String=entry.name
        if name!=frames[i] or not _safe_id(name) or unique_names.has(name) or name.get_extension().to_lower() not in ["png","jpg","jpeg","webp"]:
            _reply({"type":"ERROR","reason":"invalid or duplicate frame filename"})
            return
        unique_names[name]=true
        if entry.base64.length()>MAX_IMAGE*2:
            _reply({"type":"ERROR","reason":"image too large"})
            return
        var bytes=Marshalls.base64_to_raw(entry.base64)
        if bytes.is_empty() or bytes.size()>MAX_IMAGE:
            _reply({"type":"ERROR","reason":"invalid image data"})
            return
        var img=Image.new()
        var ext=name.get_extension().to_lower()
        var err=img.load_png_from_buffer(bytes) if ext=="png" else img.load_jpg_from_buffer(bytes) if ext in ["jpg","jpeg"] else img.load_webp_from_buffer(bytes)
        if err!=OK:
            _reply({"type":"ERROR","reason":"image decode failed"})
            return
        var stored="%s_%s_r%d_%03d.%s" % [project,shot,revision,i,ext]
        staged.append({"name":stored,"bytes":bytes})
    var updated=result.duplicate(true)
    var stored_names=[]
    for entry in staged:stored_names.append(entry.name)
    updated["ending_frames"]=stored_names
    var asset_dir=incoming_dir.path_join("assets")
    if DirAccess.make_dir_recursive_absolute(ProjectSettings.globalize_path(asset_dir))!=OK:
        _reply({"type":"ERROR","reason":"storage unavailable"})
        return
    if FileAccess.file_exists(destination):
        var previous=JSON.parse_string(FileAccess.get_file_as_string(destination))
        if not previous is Dictionary or previous!=updated:
            _reply({"type":"ERROR","reason":"conflicting result already committed"})
            return
        for entry in staged:
            var existing=asset_dir.path_join(entry.name)
            if not FileAccess.file_exists(existing) or FileAccess.get_file_as_bytes(existing)!=entry.bytes:
                _reply({"type":"ERROR","reason":"conflicting or missing stored frame"})
                return
        _remove_matching_outgoing(project,shot,revision)
        _reply({"type":"RECEIVED","project_id":project,"shot_id":shot,"revision":revision,"duplicate":true})
        return
    # Stage files under private names. A dropped connection leaves no accepted
    # result; a retry can safely finish without touching another shot's frames.
    for entry in staged:
        var target=asset_dir.path_join(entry.name)
        if FileAccess.file_exists(target):
            if FileAccess.get_file_as_bytes(target)!=entry.bytes:
                _reply({"type":"ERROR","reason":"conflicting staged frame"})
                return
            continue
        var temp=target+".part"
        if not _write_bytes(temp,entry.bytes):
            _reply({"type":"ERROR","reason":"frame staging failed"})
            return
        if not _rename_file(temp,target):
            _reply({"type":"ERROR","reason":"frame commit failed"})
            return
    var temp_result=destination+".part"
    if not _write_bytes(temp_result,JSON.stringify(updated).to_utf8_buffer()) or not _rename_file(temp_result,destination):
        _reply({"type":"ERROR","reason":"result commit failed"})
        return
    # The result and all images are durable before the outgoing instruction is removed.
    _remove_matching_outgoing(project,shot,revision)
    _reply({"type":"RECEIVED","project_id":project,"shot_id":shot,"revision":revision})

func _valid_revision(value: Variant) -> bool:
    # Godot JSON parsing represents numeric JSON revisions as floating-point values.
    # Accept only finite, positive, exactly integral numbers; reject strings and fractions.
    return (value is int or value is float) and is_finite(float(value)) and float(value)>=1.0 and float(value)==floor(float(value)) and float(value)<=2147483647.0

func _safe_id(value: String) -> bool:
    return not value.is_empty() and value==value.get_file() and value.is_valid_filename() and not value.contains("..") and not value.contains("/") and not value.contains("\\")

func _write_bytes(path: String, bytes: PackedByteArray) -> bool:
    var f=FileAccess.open(path,FileAccess.WRITE)
    if f==null:return false
    f.store_buffer(bytes)
    f.flush()
    var complete=f.get_error()==OK and f.get_length()==bytes.size()
    f.close()
    return complete

func _rename_file(source: String, destination: String) -> bool:
    var dir=DirAccess.open(source.get_base_dir())
    return dir!=null and dir.rename(source.get_file(),destination.get_file())==OK

func _result_matches_outgoing(project: String, shot: String, revision: int) -> bool:
    var directory=DirAccess.open(outgoing_dir)
    if directory==null:return false
    for filename in directory.get_files():
        if not filename.ends_with(".json"):continue
        var queued=JSON.parse_string(FileAccess.get_file_as_string(outgoing_dir.path_join(filename)))
        if queued is Dictionary and queued.get("type")=="SHOT_READY" and str(queued.get("project_id",""))==project and str(queued.get("shot_id",""))==shot and _valid_revision(queued.get("revision")) and int(queued.get("revision"))==revision:
            return true
    return false

func _remove_matching_outgoing(project: String, shot: String, revision: int) -> void:
    var directory=DirAccess.open(outgoing_dir)
    if directory==null:return
    for filename in directory.get_files():
        if not filename.ends_with(".json"):continue
        var queued=JSON.parse_string(FileAccess.get_file_as_string(outgoing_dir.path_join(filename)))
        if queued is Dictionary and queued.get("type")=="SHOT_READY" and str(queued.get("project_id",""))==project and str(queued.get("shot_id",""))==shot and queued.get("revision",0)==revision:
            if directory.remove(filename)==OK:leases.erase(filename)
