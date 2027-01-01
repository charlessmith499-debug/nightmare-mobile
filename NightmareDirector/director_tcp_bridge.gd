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
var peer_authenticated = false
var peer_opened_ms = 0
const PAIR_TIMEOUT_MS = 5000
var incoming_dir = ""
var outgoing_dir = ""
var processed_dir = ""
const LEASE_SECONDS = 120
const MAX_FRAMES = 8
var leases: Dictionary = {}
# Snapshot each immutable soundtrack once; chunk requests never rehash 200 MB.
var assembly_audio_snapshots: Dictionary = {}

func start(token: String, incoming: String, outgoing: String, bind_address: String, processed: String="") -> int:
    if token.length() < 16 or bind_address.is_empty():return ERR_INVALID_PARAMETER
    if server.is_listening():stop()
    # A new connection session must not inherit outstanding shot leases.
    leases.clear()
    assembly_audio_snapshots.clear()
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
    peer_authenticated=false
    server.stop()
    buffer.clear()
    leases.clear()
    assembly_audio_snapshots.clear()
    control_reports.clear()
    secret=""

func poll() -> void:
    if not server.is_listening():return
    if peer == null and server.is_connection_available():
        peer=server.take_connection()
        peer_authenticated=false
        peer_opened_ms=Time.get_ticks_msec()
        control_reports.clear()
        buffer.clear()
    if peer == null:return
    peer.poll()
    if peer.get_status()!=StreamPeerTCP.STATUS_CONNECTED:
        peer=null
        buffer.clear()
        return
    if not peer_authenticated and Time.get_ticks_msec()-peer_opened_ms>PAIR_TIMEOUT_MS:
        peer.disconnect_from_host()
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
        # Pairing is a mutual challenge: neither proof contains the pairing
        # secret. Existing per-message authentication remains required for
        # every subsequent transfer and control operation.
        if message is Dictionary and message.get("type")=="PAIR" and message.get("bridge_version")==PROTOCOL_VERSION:
            var nonce=message.get("nonce")
            var proof=message.get("proof")
            if _ascii_token(nonce,"0123456789abcdef",64) and nonce.length()==64 and _ascii_token(proof,"0123456789abcdef",64) and proof.length()==64 and Crypto.new().constant_time_compare(proof.hex_decode(),_pair_proof("phone",nonce)):
                _mark_authenticated()
                _reply({"type":"ACK","for":"PAIR","nonce":nonce,"proof":_pair_proof("tablet",nonce).hex_encode()})
                newline=buffer.find(10)
                continue
        if not message is Dictionary or message.get("token","")!=secret or message.get("type")=="PAIR":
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
        _mark_authenticated()
        if message.get("type")=="PULL":
            _pull()
        elif message.get("type")=="ASSET_CHUNK":
            _asset_chunk(message.get("payload"))
        elif message.get("type")=="SHOT_PACKAGE_VALIDATED":
            _reply(_ack_scene_package(message.get("payload")))
        elif message.get("type")=="ASSEMBLY_AUDIO_CHUNK":
            _reply(_assembly_audio_chunk(message.get("payload")))
        elif message.get("type")=="FRAME_CHUNK":
            _reply(_return_chunk(message.get("payload")))
        elif message.get("type")=="PROJECT_COMPLETE":
            _reply(_finish_assembly(message.get("payload")))
        elif message.get("type")=="SHOT_COMPLETE":
            _receive(message)
        elif message.get("type")=="RENDER_STATUS":
            _receive_control_state(message, "RENDER_STATUS")
        elif message.get("type")=="PHONE_WORKFLOW":
            _reply(_receive_phone_workflow(message.get("payload")))
        elif message.get("type")=="WORKFLOW_BEGIN":
            _reply(_workflow_begin(message.get("payload")))
        elif message.get("type")=="WORKFLOW_CHUNK":
            _reply(_workflow_chunk(message.get("payload")))
        elif message.get("type")=="WORKFLOW_COMMIT":
            _reply(_workflow_commit(message.get("payload")))
        elif message.get("type")=="H3_SETTINGS":
            _receive_control_state(message, "H3_SETTINGS")
        elif message.get("type")=="SHOT_LEASE_STATE":
            _reply(_shot_lease_state(message.get("payload")))
        elif message.get("type")=="CANCEL_POLL":
            _reply(_poll_cancellation())
        elif message.get("type")=="SHOT_CANCEL_ACK":
            _reply(_ack_cancellation(message.get("payload")))
        else:
            _reply({"type":"ERROR","reason":"unsupported message"})
        newline=buffer.find(10)

func _mark_authenticated() -> void:
    if peer_authenticated:return
    # A lease throttles repeated pulls on one live socket, not a durable
    # acknowledgement. On the next authenticated connection reoffer the
    # immutable queue entry; receipts still suppress completed work.
    leases.clear()
    peer_authenticated=true

func _pair_proof(role: String,nonce: String) -> PackedByteArray:
    return Crypto.new().hmac_digest(HashingContext.HASH_SHA256,secret.to_utf8_buffer(),("nightmare-director-pair-v1:"+role+":"+nonce).to_utf8_buffer())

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
    return int(payload.width)>=256 and int(payload.width)<=4096 and int(payload.width)%32==0 and int(payload.height)>=256 and int(payload.height)<=4096 and int(payload.height)%32==0 and int(payload.frames)<=1000 and (fps is int or fps is float) and is_finite(float(fps)) and float(fps)>0.0 and float(fps)<=240.0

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
        if payload.status=="media_ready":
            var queued=_matching_outgoing(project,str(payload.shot_id),int(payload.revision))
            if queued.is_empty() or (queued.has("scene_package") and not _scene_package_validated(queued)):
                _reply({"type":"ERROR","reason":"media readiness does not match a validated queued shot"})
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
    if kind=="RENDER_STATUS":
        _reply({"type":"ACK","for":kind,"project_id":project,
            "shot_id":payload.shot_id,"revision":int(payload.revision),
            "cancel_requested":_lease_state(project,payload.shot_id,int(payload.revision))=="cancel_requested"})
    else:
        _reply({"type":"ACK","for":kind})

# The editor moves consumed receipts out of the inbox. They remain authoritative
# for retries after a lost acknowledgement or a restart during queue cleanup.
func _receipt(project: String, shot: String, revision: int) -> String:
    var name="bridge_%s_%s_r%d.json" % [project,shot,revision]
    if processed_dir!="" and FileAccess.file_exists(processed_dir.path_join(name)):
        return processed_dir.path_join(name)
    return incoming_dir.path_join(name)

# A request is written only by the tablet UI. The phone may acknowledge it
# only after its generation owner is idle. The same receipt slot as completion
# serializes these terminal outcomes; a completed result can win the race.
func _cancel_path(project: String,shot: String,revision: int) -> String:
    return outgoing_dir.path_join(Exchange.cancellation_name(project,shot,revision))

func _valid_lease_identity(value: Variant) -> bool:
    return value is Dictionary and _ascii_token(value.get("project_id"),"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-",128) and _ascii_token(value.get("shot_id"),"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-",128) and _valid_revision(value.get("revision"))

func _cancel_requested(project: String,shot: String,revision: int) -> bool:
    var path=_cancel_path(project,shot,revision)
    if not FileAccess.file_exists(path):return false
    var request=JSON.parse_string(FileAccess.get_file_as_string(path))
    return _valid_lease_identity(request) and request.get("type")=="SHOT_CANCEL_REQUEST" and request.get("version")==Exchange.VERSION and request.project_id==project and request.shot_id==shot and request.revision==revision

func _lease_state(project: String,shot: String,revision: int) -> String:
    var path=_receipt(project,shot,revision)
    if FileAccess.file_exists(path):
        var result=JSON.parse_string(FileAccess.get_file_as_string(path))
        if not _valid_lease_identity(result) or result.get("version")!=Exchange.VERSION or result.project_id!=project or result.shot_id!=shot or result.revision!=revision:return "unknown"
        if result.get("type")=="SHOT_CANCELLED":return "cancelled"
        if result.get("type")=="SHOT_COMPLETE":return "completed"
        return "unknown"
    if _cancel_requested(project,shot,revision):return "cancel_requested"
    return "active" if _result_matches_outgoing(project,shot,revision) else "unknown"

func _shot_lease_state(payload: Variant) -> Dictionary:
    if not _valid_lease_identity(payload):return {"type":"ERROR","reason":"invalid shot lease identity"}
    return {"type":"ACK","for":"SHOT_LEASE_STATE","project_id":payload.project_id,"shot_id":payload.shot_id,
        "revision":int(payload.revision),"state":_lease_state(payload.project_id,payload.shot_id,int(payload.revision))}

func _poll_cancellation() -> Dictionary:
    var dir=DirAccess.open(outgoing_dir)
    if dir==null:return {"type":"EMPTY"}
    for name in dir.get_files():
        if not name.begins_with("CANCEL_REQUEST_") or not name.ends_with(".json"):continue
        var request=JSON.parse_string(FileAccess.get_file_as_string(outgoing_dir.path_join(name)))
        if not _valid_lease_identity(request):continue
        if name!=Exchange.cancellation_name(request.project_id,request.shot_id,int(request.revision)):continue
        if _lease_state(request.project_id,request.shot_id,int(request.revision)) in ["cancel_requested","cancelled"]:
            return {"type":"QUEUED","payload":request}
    return {"type":"EMPTY"}

func _ack_cancellation(payload: Variant) -> Dictionary:
    var error={"type":"ERROR","reason":"cancellation not requested or receipt could not be committed"}
    if not _valid_lease_identity(payload):return error
    var project: String=payload.project_id
    var shot: String=payload.shot_id
    var revision=int(payload.revision)
    var state=_lease_state(project,shot,revision)
    if state=="cancel_requested":
        var destination=_receipt(project,shot,revision)
        var receipt={"type":"SHOT_CANCELLED","version":Exchange.VERSION,"project_id":project,"shot_id":shot,"revision":revision}
        var temporary=destination+".part"
        if not _write_bytes(temporary,JSON.stringify(receipt).to_utf8_buffer()) or not _rename_file(temporary,destination):return error
        state="cancelled"
    if state not in ["cancelled","completed"]:return error
    if state=="cancelled":
        _remove_matching_outgoing(project,shot,revision)
        # Do not ACK until the old request is no longer deliverable.
        if _result_matches_outgoing(project,shot,revision):return error
        for i in range(MAX_FRAMES+1):
            var slot=_frame_slot(project,shot,revision,i)
            for path in [slot,slot+".meta"]:
                if FileAccess.file_exists(path):DirAccess.remove_absolute(ProjectSettings.globalize_path(path))
    _remove_cancellation_marker(project,shot,revision)
    return {"type":"ACK","for":"SHOT_CANCEL_ACK","project_id":project,"shot_id":shot,"revision":revision,"state":state}

func _remove_cancellation_marker(project: String,shot: String,revision: int) -> void:
    var marker=_cancel_path(project,shot,revision)
    if FileAccess.file_exists(marker):DirAccess.remove_absolute(ProjectSettings.globalize_path(marker))

# The film stays on the phone. This receipt records its verified digest,
# never a tablet-local file or a URI to download.
func _finish_assembly(payload: Variant) -> Dictionary:
    var error={"type":"ERROR","reason":"invalid or stale assembly result"}
    if not payload is Dictionary or not Media.sha_valid(payload.get("assembly_id")) or not Media.sha_valid(payload.get("sha256")) or not Media.integer(payload.get("bytes"),12,9007199254740991):return error
    var project=payload.get("project_id")
    if not _ascii_token(project,"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-",128):return error
    var key=payload.assembly_id
    var name="PROJECT_ASSEMBLE_%s.json" % key
    var queue=outgoing_dir.path_join(name)
    var path=incoming_dir.path_join("PROJECT_COMPLETE_%s.json" % key)
    var receipt={"type":"PROJECT_COMPLETE","project_id":project,"assembly_id":key,"sha256":payload.sha256,"bytes":int(payload.bytes)}
    if FileAccess.file_exists(path):
        if not Exchange.same_wire_payload(JSON.parse_string(FileAccess.get_file_as_string(path)),receipt):return error
    else:
        if not FileAccess.file_exists(queue):return error
        var source=JSON.parse_string(FileAccess.get_file_as_string(queue))
        if not source is Dictionary or source.get("type")!="PROJECT_ASSEMBLE" or source.get("project_id")!=project or JSON.stringify(source).sha256_text()!=key:return error
        var file=FileAccess.open(path+".part",FileAccess.WRITE)
        if file==null:return error
        file.store_string(JSON.stringify(receipt))
        file.flush()
        if file.get_error()!=OK:return error
        file.close()
        if DirAccess.rename_absolute(ProjectSettings.globalize_path(path+".part"),ProjectSettings.globalize_path(path))!=OK:return error
    if FileAccess.file_exists(queue):DirAccess.remove_absolute(ProjectSettings.globalize_path(queue))
    leases.erase(name)
    receipt.type="RECEIVED"
    return receipt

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
            if _cancel_requested(str(parsed.project_id),str(parsed.shot_id),int(parsed.revision)):continue
            if not parsed.get("shot") is Dictionary:continue
            if not parsed.get("references") is Dictionary:continue
        elif message_type=="PROJECT_ASSEMBLE":
            if FileAccess.file_exists(incoming_dir.path_join("PROJECT_COMPLETE_%s.json" % JSON.stringify(parsed).sha256_text())):continue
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

## Serve only the soundtrack bound to an immutable, queued assembly.
## Never accept a path supplied by the phone. A reconnect can resume by hash.
func _assembly_audio_chunk(request: Variant) -> Dictionary:
    var error={"type":"ERROR","reason":"assembly soundtrack unavailable"}
    if not request is Dictionary or not _ascii_token(request.get("project_id"),"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-",128) or not Media.sha_valid(request.get("assembly_id")) or not Media.sha_valid(request.get("sha256")) or not Media.integer(request.get("offset"),0,Media.MAX_ASSET_BYTES-1):return error
    var name="PROJECT_ASSEMBLE_%s.json" % request.assembly_id
    var path=outgoing_dir.path_join(name)
    if not FileAccess.file_exists(path):return error
    var queued=JSON.parse_string(FileAccess.get_file_as_string(path))
    if not queued is Dictionary or queued.get("type")!="PROJECT_ASSEMBLE" or queued.get("project_id")!=request.project_id or JSON.stringify(queued).sha256_text()!=request.assembly_id or queued.get("soundtrack_sha256")!=request.sha256:return error
    var source=queued.get("soundtrack_uri","")
    if not source is String or not source.begins_with("user://") or source.contains("..") or source.contains("\\") or not source.get_extension().to_lower() in ["wav","mp3","ogg","m4a"]:return error
    # Copy into a private immutable content-addressed snapshot before serving.
    # This prevents mixed chunks when the user replaces music mid-transfer and
    # avoids a full-file SHA-256 pass on every 32 KiB network request.
    var snapshot=outgoing_dir.path_join("assembly-audio-"+request.sha256+".bin")
    if not assembly_audio_snapshots.has(request.sha256):
        if DirAccess.make_dir_recursive_absolute(ProjectSettings.globalize_path(outgoing_dir))!=OK:return error
        # Resume from the verified spool after reconnect or tablet restart even
        # if the original imported music was moved or replaced in the editor.
        if not FileAccess.file_exists(snapshot):
            var source_file=FileAccess.open(source,FileAccess.READ)
            if source_file==null:return error
            var source_size=source_file.get_length()
            source_file.close()
            if source_size<1 or source_size>Media.MAX_ASSET_BYTES:return error
            var temp=snapshot+".part"
            if DirAccess.copy_absolute(ProjectSettings.globalize_path(source),ProjectSettings.globalize_path(temp))!=OK:return error
            if FileAccess.get_sha256(temp)!=request.sha256:
                DirAccess.remove_absolute(ProjectSettings.globalize_path(temp))
                return error
            if DirAccess.rename_absolute(ProjectSettings.globalize_path(temp),ProjectSettings.globalize_path(snapshot))!=OK:return error
        if FileAccess.get_sha256(snapshot)!=request.sha256:
            DirAccess.remove_absolute(ProjectSettings.globalize_path(snapshot))
            return error
        assembly_audio_snapshots[request.sha256]=snapshot
    var file=FileAccess.open(snapshot,FileAccess.READ)
    if file==null:return error
    var size=file.get_length()
    var offset=int(request.offset)
    if size<1 or size>Media.MAX_ASSET_BYTES or offset>=size or offset%Media.CHUNK_BYTES!=0:return error
    file.seek(offset)
    var bytes=file.get_buffer(mini(Media.CHUNK_BYTES,size-offset))
    if bytes.is_empty():return error
    return {"type":"ASSEMBLY_AUDIO_CHUNK","project_id":request.project_id,"assembly_id":request.assembly_id,"sha256":request.sha256,"bytes":size,"offset":offset,"eof":offset+bytes.size()==size,"base64":Marshalls.raw_to_base64(bytes)}

# The receipt is independent of transient render telemetry and survives
# reconnect/restart. It authorizes one exact immutable package, never a newer
# edited revision. It is written before acknowledging the phone.
func _scene_package_receipt(queued: Dictionary) -> String:
    var key=JSON.stringify([queued.project_id,queued.shot_id,int(queued.revision)]).sha256_text()
    return outgoing_dir.path_join("package_receipts").path_join(key+".sha256")

func _scene_package_validated(queued: Dictionary) -> bool:
    var hash=Media.package_hash(queued)
    var path=_scene_package_receipt(queued)
    return not hash.is_empty() and FileAccess.file_exists(path) and FileAccess.get_file_as_string(path)==hash

func _ack_scene_package(request: Variant) -> Dictionary:
    var error={"type":"ERROR","reason":"invalid or stale scene package acknowledgement"}
    if not _valid_lease_identity(request) or not Media.sha_valid(request.get("sha256")):return error
    if _lease_state(request.project_id,request.shot_id,int(request.revision))!="active":return error
    var queued=_matching_outgoing(request.project_id,request.shot_id,int(request.revision),true)
    if queued.is_empty() or Media.package_hash(queued)!=request.sha256:return error
    var path=_scene_package_receipt(queued)
    if FileAccess.file_exists(path):
        if not _scene_package_validated(queued):return error
    else:
        if DirAccess.make_dir_recursive_absolute(ProjectSettings.globalize_path(path.get_base_dir()))!=OK:return error
        if not _write_bytes(path+".part",request.sha256.to_utf8_buffer()) or not _rename_file(path+".part",path):return error
    return {"type":"ACK","for":"SHOT_PACKAGE_VALIDATED","project_id":request.project_id,"shot_id":request.shot_id,"revision":int(request.revision),"sha256":request.sha256}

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
            # A completed revision must not authorize further asset downloads.
            if FileAccess.file_exists(_receipt(str(request.project_id),str(request.shot_id),int(request.revision))):
                continue
            var result=Media.chunk(queued.get("media_manifest"),request.sha256,request.get("offset"),outgoing_dir.path_join("media"))
            if not result.is_empty():
                result.merge({"type":"ASSET_CHUNK","project_id":request.project_id,"shot_id":request.shot_id,"revision":request.revision})
                leases[filename]=Time.get_unix_time_from_system()
                _reply(result)
                return
    _reply(error)

# A fixed slot per queued frame bounds interrupted uploads. Neither filenames
# nor cache paths come from the sender. Replayed chunks must match disk bytes.
func _frame_slot(project: String,shot: String,revision: int,index: int) -> String:
    return incoming_dir.path_join("uploads").path_join(JSON.stringify([project,shot,revision,index]).sha256_text()+".part")

func _clip_path(project: String,shot: String,revision: int) -> String:
    return incoming_dir.get_base_dir().path_join("assets").path_join(project).path_join(shot).path_join("r%d" % revision).path_join("clip.mp4")

func _return_chunk(payload: Variant) -> Dictionary:
    var error={"type":"ERROR","reason":"invalid or stale ending frame chunk"}
    if not payload is Dictionary:return error
    for key in ["project_id","shot_id"]:
        if not _ascii_token(payload.get(key),"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-",128):return error
    if not _valid_revision(payload.get("revision")) or not Media.integer(payload.get("index"),0,MAX_FRAMES) or not Media.integer(payload.get("bytes"),1,Media.MAX_ASSET_BYTES if payload.index==MAX_FRAMES else MAX_IMAGE) or not Media.sha_valid(payload.get("sha256")):return error
    var size=int(payload.bytes)
    if not Media.integer(payload.get("offset"),0,size-1) or int(payload.offset)%Media.CHUNK_BYTES!=0:return error
    var offset=int(payload.offset)
    var count=mini(size-offset,Media.CHUNK_BYTES)
    if not payload.get("base64") is String or payload.base64.length()!=ceili(count/3.0)*4:return error
    var data=Marshalls.base64_to_raw(payload.base64)
    if data.size()!=count:return error
    var project=payload.project_id
    var shot=payload.shot_id
    var revision=int(payload.revision)
    var index=int(payload.index)
    var path=_frame_slot(project,shot,revision,index)
    var next_offset=size
    var receipt=_receipt(project,shot,revision)
    if FileAccess.file_exists(receipt):
        # An acknowledgement can be lost after the queue entry is removed.
        # Compare only against this exact revision's committed frame.
        var saved=JSON.parse_string(FileAccess.get_file_as_string(receipt))
        if not saved is Dictionary or saved.get("project_id")!=project or saved.get("shot_id")!=shot or saved.get("revision")!=revision or not saved.get("ending_frames") is Array or (index!=MAX_FRAMES and index>=saved.ending_frames.size()):return error
        path=_clip_path(project,shot,revision) if index==MAX_FRAMES else incoming_dir.path_join("assets/%s_%s_r%d_%03d.png" % [project,shot,revision,index])
        if not FileAccess.file_exists(path) or FileAccess.get_sha256(path)!=payload.sha256:return error
    else:
        if _matching_outgoing(project,shot,revision,true).is_empty():return error
        if DirAccess.make_dir_recursive_absolute(ProjectSettings.globalize_path(path.get_base_dir()))!=OK:return error
        # Bind an interrupted upload to one exact digest and length. An
        # interrupted sidecar write must never authorize a stale prefix.
        var meta=path+".meta"
        var descriptor="%s:%d" % [payload.sha256,size]
        if FileAccess.file_exists(path):
            if not FileAccess.file_exists(meta) or FileAccess.get_file_as_string(meta)!=descriptor:return error
        elif offset!=0 or not _write_bytes(meta,descriptor.to_utf8_buffer()):
            return error
        var file=FileAccess.open(path,FileAccess.READ_WRITE if FileAccess.file_exists(path) else FileAccess.WRITE_READ)
        if file==null or offset>file.get_length():return error
        file.seek(offset)
        if offset<file.get_length():
            if file.get_length()<offset+count:
                if file.resize(offset)!=OK:return error
            elif file.get_buffer(count)!=data:return error
        if file.get_length()==offset:
            file.seek(offset)
            file.store_buffer(data)
            file.flush()
            if file.get_error()!=OK or file.get_length()!=offset+count:return error
        var length=file.get_length()
        file.close()
        next_offset=length if length==size else length-length%Media.CHUNK_BYTES
        if length>size or (length==size and FileAccess.get_sha256(path)!=payload.sha256):
            DirAccess.remove_absolute(ProjectSettings.globalize_path(path))
            return error
    return {"type":"ACK","for":"FRAME_CHUNK","project_id":project,"shot_id":shot,"revision":revision,"index":index,"sha256":payload.sha256,"next_offset":next_offset}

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
    if _lease_state(project,shot,int(revision))=="cancelled":
        _reply({"type":"ERROR","reason":"shot revision was cancelled"})
        return
    if not FileAccess.file_exists(destination):
        var queued=_matching_outgoing(project,shot,revision)
        if queued.is_empty():
            _reply({"type":"ERROR","reason":"shot not queued or revision is stale"})
            return
        if queued.has("scene_package") and not _scene_package_validated(queued):
            _reply({"type":"ERROR","reason":"shot package not validated"})
            return
        if queued.get("require_clip",false) and not result.has("clip_media"):
            _reply({"type":"ERROR","reason":"scheduled shot requires verified clip bytes"})
            return
    var frames=result.get("ending_frames",[])
    if not frames is Array or frames.size()!=images.size():
        _reply({"type":"ERROR","reason":"frame count mismatch"})
        return
    var staged=[]
    var unique_names={}
    for i in range(images.size()):
        var entry=images[i]
        if not entry is Dictionary or not entry.get("name") is String:
            _reply({"type":"ERROR","reason":"invalid image"})
            return
        var name: String=entry.name
        if name!=frames[i] or not _safe_id(name) or unique_names.has(name) or name.get_extension().to_lower() not in ["png","jpg","jpeg","webp"]:
            _reply({"type":"ERROR","reason":"invalid or duplicate frame filename"})
            return
        unique_names[name]=true
        var bytes=PackedByteArray()
        if entry.has("sha256"):
            if entry.has("base64") or name.get_extension()!="png" or not Media.sha_valid(entry.sha256) or not Media.integer(entry.get("bytes"),1,MAX_IMAGE):
                _reply({"type":"ERROR","reason":"invalid frame descriptor"})
                return
            var path=_frame_slot(project,shot,revision,i)
            if FileAccess.file_exists(destination):
                path=incoming_dir.path_join("assets/%s_%s_r%d_%03d.png" % [project,shot,revision,i])
            if not FileAccess.file_exists(path) or FileAccess.get_sha256(path)!=entry.sha256:
                _reply({"type":"ERROR","reason":"incomplete frame or hash mismatch"})
                return
            bytes=FileAccess.get_file_as_bytes(path)
            if bytes.size()!=entry.bytes:
                _reply({"type":"ERROR","reason":"frame size mismatch"})
                return
        elif entry.get("base64") is String and entry.base64.length()<=MAX_IMAGE*2:
            bytes=Marshalls.base64_to_raw(entry.base64)
        if bytes.is_empty() or bytes.size()>MAX_IMAGE:
            _reply({"type":"ERROR","reason":"invalid image data"})
            return
        var img=Image.new()
        var ext=name.get_extension().to_lower()
        var err=img.load_png_from_buffer(bytes) if ext=="png" else img.load_jpg_from_buffer(bytes) if ext in ["jpg","jpeg"] else img.load_webp_from_buffer(bytes)
        if err!=OK:
            if entry.has("sha256") and not FileAccess.file_exists(destination):
                DirAccess.remove_absolute(ProjectSettings.globalize_path(_frame_slot(project,shot,revision,i)))
            _reply({"type":"ERROR","reason":"image decode failed"})
            return
        var stored="%s_%s_r%d_%03d.%s" % [project,shot,revision,i,ext]
        staged.append({"name":stored,"bytes":bytes})
    var updated=result.duplicate(true)
    # Never persist a phone-supplied filesystem path as a verified tablet file.
    if result.has("clip_path") or result.has("clip_sha256"):
        _reply({"type":"ERROR","reason":"unexpected local clip fields"})
        return
    if result.has("clip_media"):
        var clip=result.clip_media
        if not clip is Dictionary or not Media.integer(clip.get("bytes"),12,Media.MAX_ASSET_BYTES) or not Media.sha_valid(clip.get("sha256")) or not _ascii_token(project,"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-",128) or not _ascii_token(shot,"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-",128):
            _reply({"type":"ERROR","reason":"invalid clip descriptor"})
            return
        var target_clip=_clip_path(project,shot,revision)
        var pending_clip=_frame_slot(project,shot,revision,MAX_FRAMES)
        var source_clip=target_clip if FileAccess.file_exists(target_clip) else pending_clip
        if not FileAccess.file_exists(source_clip) or FileAccess.get_sha256(source_clip)!=clip.sha256:
            _reply({"type":"ERROR","reason":"missing or corrupt MP4"})
            return
        if not Media.valid_video(source_clip,int(clip.bytes)):
            if source_clip==pending_clip:
                var file=FileAccess.open(source_clip,FileAccess.READ)
                if file!=null and file.get_length()==clip.bytes:
                    file.close()
                    DirAccess.remove_absolute(ProjectSettings.globalize_path(source_clip))
            _reply({"type":"ERROR","reason":"invalid MP4 layout or length"})
            return
        if source_clip!=target_clip:
            if FileAccess.file_exists(destination) or DirAccess.make_dir_recursive_absolute(ProjectSettings.globalize_path(target_clip.get_base_dir()))!=OK or DirAccess.rename_absolute(ProjectSettings.globalize_path(source_clip),ProjectSettings.globalize_path(target_clip))!=OK:
                _reply({"type":"ERROR","reason":"clip staging failed"})
                return
        updated.clip_path=target_clip
        updated.clip_sha256=clip.sha256
    var stored_names=[]
    updated.ending_sha256=[]
    for entry in staged:
        stored_names.append(entry.name)
        var hash=HashingContext.new()
        hash.start(HashingContext.HASH_SHA256)
        hash.update(entry.bytes)
        updated.ending_sha256.append(hash.finish().hex_encode())
    updated["ending_frames"]=stored_names
    var asset_dir=incoming_dir.path_join("assets")
    if DirAccess.make_dir_recursive_absolute(ProjectSettings.globalize_path(asset_dir))!=OK:
        _reply({"type":"ERROR","reason":"storage unavailable"})
        return
    if FileAccess.file_exists(destination):
        var previous=JSON.parse_string(FileAccess.get_file_as_string(destination))
        # A receipt written before frame digests still has to match every
        # original field and the stored bytes checked below.
        if previous is Dictionary and not previous.has("ending_sha256"):
            updated.erase("ending_sha256")
        if not previous is Dictionary or previous!=updated:
            _reply({"type":"ERROR","reason":"conflicting result already committed"})
            return
        for entry in staged:
            var existing=asset_dir.path_join(entry.name)
            if not FileAccess.file_exists(existing) or FileAccess.get_file_as_bytes(existing)!=entry.bytes:
                _reply({"type":"ERROR","reason":"conflicting or missing stored frame"})
                return
        _remove_matching_outgoing(project,shot,revision)
        _remove_cancellation_marker(project,shot,int(revision))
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
    for i in range(MAX_FRAMES+1):
        var slot=_frame_slot(project,shot,revision,i)
        if FileAccess.file_exists(slot):DirAccess.remove_absolute(ProjectSettings.globalize_path(slot))
        if FileAccess.file_exists(slot+".meta"):DirAccess.remove_absolute(ProjectSettings.globalize_path(slot+".meta"))
    # The result and all images are durable before the outgoing instruction is removed.
    _remove_matching_outgoing(project,shot,revision)
    _remove_cancellation_marker(project,shot,int(revision))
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
    return not _matching_outgoing(project,shot,revision).is_empty()

func _matching_outgoing(project: String, shot: String, revision: int, renew: bool=false) -> Dictionary:
    var directory=DirAccess.open(outgoing_dir)
    if directory==null:return {}
    for filename in directory.get_files():
        if not filename.ends_with(".json"):continue
        var queued=JSON.parse_string(FileAccess.get_file_as_string(outgoing_dir.path_join(filename)))
        if queued is Dictionary and queued.get("type")=="SHOT_READY" and str(queued.get("project_id",""))==project and str(queued.get("shot_id",""))==shot and _valid_revision(queued.get("revision")) and int(queued.get("revision"))==revision:
            if renew:leases[filename]=Time.get_unix_time_from_system()
            return queued
    return {}

func _remove_matching_outgoing(project: String, shot: String, revision: int) -> void:
    var directory=DirAccess.open(outgoing_dir)
    if directory==null:return
    for filename in directory.get_files():
        if not filename.ends_with(".json"):continue
        var queued=JSON.parse_string(FileAccess.get_file_as_string(outgoing_dir.path_join(filename)))
        if queued is Dictionary and queued.get("type")=="SHOT_READY" and str(queued.get("project_id",""))==project and str(queued.get("shot_id",""))==shot and queued.get("revision",0)==revision:
            if directory.remove(filename)==OK:leases.erase(filename)

# Large workflow/photo transfers use the same bounded chunk size as shot
# media. A private partial file and descriptor survive socket loss; only the
# complete hash-verified and semantically validated envelope becomes visible
# to Receive. The one-message legacy handler remains available.
const WORKFLOW_MAX_BYTES=24*1024*1024
const WORKFLOW_MAX_PARTS=8

func _workflow_descriptor(payload: Variant) -> Dictionary:
    if not payload is Dictionary or not _ascii_token(payload.get("id"),"0123456789abcdef",32) or payload.id.length()!=32 or not Media.sha_valid(payload.get("sha256")) or not Media.integer(payload.get("bytes"),1,WORKFLOW_MAX_BYTES):return {}
    return {"id":payload.id,"sha256":payload.sha256,"bytes":int(payload.bytes)}

func _workflow_final(d: Dictionary) -> int:
    var name="PHONE_WORKFLOW_"+d.id+".json"
    var paths=[incoming_dir.path_join(name)]
    if not processed_dir.is_empty():paths.append(processed_dir.path_join(name))
    for path in paths:
        if FileAccess.file_exists(path):
            return 1 if FileAccess.get_sha256(path)==d.sha256 else -1
    return 0

func _workflow_partial(d: Dictionary) -> String:
    return incoming_dir.path_join("workflow_parts").path_join(d.id+".part")

func _workflow_ack(kind: String,d: Dictionary,offset: int,complete: bool=false) -> Dictionary:
    return {"type":"ACK","for":kind,"id":d.id,"sha256":d.sha256,"bytes":d.bytes,"next_offset":offset,"complete":complete}

func _workflow_error(reason: String) -> Dictionary:
    return {"type":"ERROR","reason":reason}

func _workflow_begin(payload: Variant) -> Dictionary:
    var d=_workflow_descriptor(payload)
    if d.is_empty():return _workflow_error("Invalid workflow descriptor")
    var committed=_workflow_final(d)
    if committed==1:return _workflow_ack("WORKFLOW_BEGIN",d,d.bytes,true)
    if committed<0:return _workflow_error("Workflow transfer ID already used")
    var path=_workflow_partial(d)
    var folder=path.get_base_dir()
    if DirAccess.make_dir_recursive_absolute(ProjectSettings.globalize_path(folder))!=OK:return _workflow_error("Could not create workflow staging")
    var descriptor="%s:%d" % [d.sha256,d.bytes]
    var meta=path+".meta"
    if FileAccess.file_exists(meta):
        if FileAccess.get_file_as_string(meta)!=descriptor:return _workflow_error("Workflow transfer ID already staged")
    else:
        # Bound retained incomplete uploads; discard abandoned partials only
        # after seven days, never a committed project or active transfer.
        var count=0
        var dir=DirAccess.open(folder)
        if dir==null:return _workflow_error("Could not open workflow staging")
        for name in dir.get_files():
            if not name.ends_with(".part.meta"):continue
            var staged=folder.path_join(name)
            if Time.get_unix_time_from_system()-FileAccess.get_modified_time(staged)>604800:
                DirAccess.remove_absolute(ProjectSettings.globalize_path(staged.trim_suffix(".meta")))
                DirAccess.remove_absolute(ProjectSettings.globalize_path(staged))
            else:count+=1
        if count>=WORKFLOW_MAX_PARTS:return _workflow_error("Too many incomplete workflow transfers")
        if not _write_bytes(meta,descriptor.to_utf8_buffer()):return _workflow_error("Could not stage workflow descriptor")
    if not FileAccess.file_exists(path):return _workflow_ack("WORKFLOW_BEGIN",d,0)
    var file=FileAccess.open(path,FileAccess.READ_WRITE)
    if file==null:return _workflow_error("Could not resume workflow staging")
    var length=file.get_length()
    if length>d.bytes or (length==d.bytes and FileAccess.get_sha256(path)!=d.sha256):
        if file.resize(0)!=OK:return _workflow_error("Could not reset damaged workflow staging")
        length=0
    var offset=length if length==d.bytes else length-length%Media.CHUNK_BYTES
    if length!=offset and file.resize(offset)!=OK:return _workflow_error("Could not recover interrupted workflow chunk")
    file.close()
    return _workflow_ack("WORKFLOW_BEGIN",d,offset)

func _workflow_chunk(payload: Variant) -> Dictionary:
    var d=_workflow_descriptor(payload)
    if d.is_empty() or not Media.integer(payload.get("offset"),0,int(d.get("bytes",1))-1):return _workflow_error("Invalid workflow chunk")
    var offset=int(payload.offset)
    if offset%Media.CHUNK_BYTES!=0:return _workflow_error("Invalid workflow chunk offset")
    var count=mini(Media.CHUNK_BYTES,int(d.bytes)-offset)
    if not payload.get("base64") is String or payload.base64.length()!=ceili(count/3.0)*4:return _workflow_error("Invalid workflow chunk size")
    var bytes=Marshalls.base64_to_raw(payload.base64)
    if bytes.size()!=count:return _workflow_error("Invalid workflow chunk data")
    var path=_workflow_partial(d)
    if not FileAccess.file_exists(path+".meta") or FileAccess.get_file_as_string(path+".meta")!="%s:%d" % [d.sha256,d.bytes]:return _workflow_error("Begin workflow transfer first")
    var file=FileAccess.open(path,FileAccess.READ_WRITE if FileAccess.file_exists(path) else FileAccess.WRITE_READ)
    if file==null or offset>file.get_length():return _workflow_error("Workflow chunk is out of sequence")
    file.seek(offset)
    if offset<file.get_length():
        if file.get_length()<offset+count:
            if file.resize(offset)!=OK:return _workflow_error("Could not recover incomplete chunk")
        elif file.get_buffer(count)!=bytes:return _workflow_error("Conflicting workflow chunk")
    if file.get_length()==offset:
        file.seek(offset)
        file.store_buffer(bytes)
        file.flush()
        if file.get_error()!=OK or file.get_length()!=offset+count:return _workflow_error("Could not save workflow chunk")
    var next=file.get_length()
    file.close()
    return _workflow_ack("WORKFLOW_CHUNK",d,next)

func _workflow_commit(payload: Variant) -> Dictionary:
    var d=_workflow_descriptor(payload)
    if d.is_empty():return _workflow_error("Invalid workflow descriptor")
    var committed=_workflow_final(d)
    if committed==1:return _workflow_ack("WORKFLOW_COMMIT",d,d.bytes,true)
    if committed<0:return _workflow_error("Workflow transfer ID already used")
    var path=_workflow_partial(d)
    if not FileAccess.file_exists(path+".meta") or FileAccess.get_file_as_string(path+".meta")!="%s:%d" % [d.sha256,d.bytes] or not FileAccess.file_exists(path):return _workflow_error("Workflow upload not staged")
    var file=FileAccess.open(path,FileAccess.READ)
    if file==null or file.get_length()!=d.bytes:return _workflow_error("Workflow upload incomplete")
    file.close()
    if FileAccess.get_sha256(path)!=d.sha256:
        DirAccess.remove_absolute(ProjectSettings.globalize_path(path))
        return _workflow_error("Workflow hash mismatch; retry transfer")
    var raw=FileAccess.get_file_as_string(path)
    var envelope=JSON.parse_string(raw)
    if not envelope is Dictionary or envelope.get("id")!=d.id:return _workflow_error("Invalid workflow envelope")
    var reply=_receive_phone_workflow(envelope,raw)
    if reply.get("type")!="ACK":return reply
    # Raw UTF-8 is retained on commit, allowing an exact digest comparison
    # even after the scene is opened and the envelope moves to processed.
    DirAccess.remove_absolute(ProjectSettings.globalize_path(path))
    DirAccess.remove_absolute(ProjectSettings.globalize_path(path+".meta"))
    return _workflow_ack("WORKFLOW_COMMIT",d,d.bytes,true)

# Explicit phone-originated project transfer. Persist before ACK, but never
# replace the active editor project or enqueue a render from the network.
func _receive_phone_workflow(payload: Variant, raw_content: String="") -> Dictionary:
    var importer=preload("res://phone_workflow.gd")
    if not payload is Dictionary or JSON.stringify(payload).to_utf8_buffer().size()>importer.MAX_TRANSFER_BYTES or not importer.validate_envelope(payload):
        return {"type":"ERROR","reason":"Invalid or unsupported H3 workflow transfer"}
    var filename="PHONE_WORKFLOW_"+payload.id+".json"
    var dest=incoming_dir.path_join(filename)
    var archived=processed_dir.path_join(filename) if not processed_dir.is_empty() else ""
    var content=JSON.stringify(payload) if raw_content.is_empty() else raw_content
    for existing in [dest,archived]:
        if not existing.is_empty() and FileAccess.file_exists(existing):
            if FileAccess.get_file_as_string(existing)!=content:return {"type":"ERROR","reason":"Workflow transfer ID already used"}
            return {"type":"ACK","for":"PHONE_WORKFLOW","id":payload.id}
    var temporary=dest+".tmp"
    var file=FileAccess.open(temporary,FileAccess.WRITE)
    if file==null:return {"type":"ERROR","reason":"Could not save workflow to tablet"}
    file.store_string(content)
    file.flush()
    file.close()
    if DirAccess.rename_absolute(temporary,dest)!=OK:return {"type":"ERROR","reason":"Could not commit workflow to tablet"}
    return {"type":"ACK","for":"PHONE_WORKFLOW","id":payload.id}
