extends SceneTree
# Exercise the actual newline-delimited TCP bridge over loopback, without Wi-Fi hardware.
const Bridge=preload("res://director_tcp_bridge.gd")
func _initialize() -> void:
    call_deferred("_run")
func request(bridge, client: StreamPeerTCP, token: String, kind: String, payload: Dictionary) -> Dictionary:
    var message={"bridge_version":1,"token":token,"type":kind,"payload":payload}
    if kind in ["SHOT_COMPLETE","PAIR"]:message=payload
    client.put_data((JSON.stringify(message)+"\n").to_utf8_buffer())
    var response=""
    for i in range(120):
        client.poll()
        bridge.poll()
        if client.get_available_bytes()>0:
            response+=client.get_utf8_string(client.get_available_bytes())
            if response.contains("\n"):break
        await process_frame
    var parsed=JSON.parse_string(response.strip_edges())
    return parsed if parsed is Dictionary else {}

func pair(bridge,client: StreamPeerTCP,token: String) -> Dictionary:
    var nonce=Crypto.new().generate_random_bytes(32).hex_encode()
    var crypto=Crypto.new()
    var phone_proof=crypto.hmac_digest(HashingContext.HASH_SHA256,token.to_utf8_buffer(),("nightmare-director-pair-v1:phone:"+nonce).to_utf8_buffer()).hex_encode()
    var reply=await request(bridge,client,token,"PAIR",{"type":"PAIR","bridge_version":1,"nonce":nonce,"proof":phone_proof})
    if reply.get("type")=="ACK":
        assert(reply.get("for")=="PAIR" and reply.get("nonce")==nonce)
        assert(reply.get("proof")==crypto.hmac_digest(HashingContext.HASH_SHA256,token.to_utf8_buffer(),("nightmare-director-pair-v1:tablet:"+nonce).to_utf8_buffer()).hex_encode())
    return reply

func _run() -> void:
    var bridge=Bridge.new()
    var token="director-test-token-123456789"
    var suffix=Crypto.new().generate_random_bytes(8).hex_encode()
    var processed="user://processed_"+suffix
    var incoming="user://bridge_test_in_"+suffix
    var outgoing="user://bridge_test_out_"+suffix
    assert(bridge.start(token,incoming,outgoing,"not-an-ip")==ERR_INVALID_PARAMETER)
    assert(not bridge.server.is_listening())
    assert(bridge.start(token,incoming,outgoing,"127.0.0.1",processed)==OK)
    var client=StreamPeerTCP.new()
    assert(client.connect_to_host("127.0.0.1",Bridge.PORT)==OK)
    for i in range(100):
        client.poll()
        bridge.poll()
        if client.get_status()==StreamPeerTCP.STATUS_CONNECTED:break
        await process_frame
    assert(client.get_status()==StreamPeerTCP.STATUS_CONNECTED)
    assert((await pair(bridge,client,token)).get("type")=="ACK")
    assert(bridge.peer_authenticated)
    # Real phone workflow bytes go over the same authenticated socket in
    # bounded chunks. Lose the socket halfway through and resume by hash.
    var importer=preload("res://phone_workflow.gd")
    var photo=Image.create_empty(128,128,false,Image.FORMAT_RGB8)
    photo.set_data(128,128,false,Image.FORMAT_RGB8,Crypto.new().generate_random_bytes(128*128*3))
    var workflow_png=photo.save_png_to_buffer()
    var workflow={"version":1,"id":"ba".repeat(16),"name":"Workflow transfer test","graph":{"format":2,"nodes":[
        {"id":"p","type":"core.prompt","params":{"prompt":"Walk forward."},"inputs":{}},
        {"id":"ref","type":"core.image","params":{"uri":"/phone/photo.png"},"inputs":{}},
        {"id":"h3","type":"h3.sample","params":{},"inputs":{"prompt":"p:prompt","reference":"ref:image"}}]},
        "images":[{"node":"ref","base64":Marshalls.raw_to_base64(workflow_png),"sha256":importer.digest(workflow_png)}],"missing":[]}
    assert(importer.validate_envelope(workflow))
    var wire=JSON.stringify(workflow).to_utf8_buffer()
    assert(wire.size()>Bridge.Media.CHUNK_BYTES*2)
    var upload={"id":workflow.id,"sha256":importer.digest(wire),"bytes":wire.size()}
    assert((await request(bridge,client,token,"WORKFLOW_BEGIN",upload)).next_offset==0)
    var chunk=upload.duplicate()
    chunk.offset=0
    chunk.base64=Marshalls.raw_to_base64(wire.slice(0,Bridge.Media.CHUNK_BYTES))
    assert((await request(bridge,client,token,"WORKFLOW_CHUNK",chunk)).next_offset==Bridge.Media.CHUNK_BYTES)
    assert((await request(bridge,client,token,"WORKFLOW_CHUNK",chunk)).next_offset==Bridge.Media.CHUNK_BYTES)
    assert((await request(bridge,client,token,"WORKFLOW_COMMIT",upload)).type=="ERROR")
    client.disconnect_from_host()
    for i in range(120):
        bridge.poll()
        await process_frame
        if bridge.peer==null:break
    client=StreamPeerTCP.new()
    assert(client.connect_to_host("127.0.0.1",Bridge.PORT)==OK)
    for i in range(120):
        client.poll()
        bridge.poll()
        if client.get_status()==StreamPeerTCP.STATUS_CONNECTED:break
        await process_frame
    assert((await pair(bridge,client,token)).type=="ACK")
    assert((await request(bridge,client,token,"WORKFLOW_BEGIN",upload)).next_offset==Bridge.Media.CHUNK_BYTES)
    var bad_upload=upload.duplicate()
    bad_upload.sha256="0".repeat(64)
    assert((await request(bridge,client,token,"WORKFLOW_BEGIN",bad_upload)).type=="ERROR")
    for offset in range(Bridge.Media.CHUNK_BYTES,wire.size(),Bridge.Media.CHUNK_BYTES):
        chunk.offset=offset
        chunk.base64=Marshalls.raw_to_base64(wire.slice(offset,mini(offset+Bridge.Media.CHUNK_BYTES,wire.size())))
        assert((await request(bridge,client,token,"WORKFLOW_CHUNK",chunk)).next_offset==mini(offset+Bridge.Media.CHUNK_BYTES,wire.size()))
    assert((await request(bridge,client,token,"WORKFLOW_COMMIT",upload)).complete)
    var workflow_file="PHONE_WORKFLOW_"+workflow.id+".json"
    assert(FileAccess.get_file_as_bytes(incoming.path_join(workflow_file))==wire)
    assert(DirAccess.make_dir_recursive_absolute(ProjectSettings.globalize_path(processed))==OK)
    assert(DirAccess.rename_absolute(incoming.path_join(workflow_file),processed.path_join(workflow_file))==OK)
    assert((await request(bridge,client,token,"WORKFLOW_BEGIN",upload)).complete)
    assert((await request(bridge,client,token,"WORKFLOW_COMMIT",upload)).complete)
    assert(not FileAccess.file_exists(incoming.path_join(workflow_file)))
    DirAccess.remove_absolute(processed.path_join(workflow_file))
    print("DIRECTOR_RESUMABLE_WORKFLOW_TRANSFER_PASSED")
    client.put_data((JSON.stringify({"bridge_version":1,"token":token,"type":"PULL"})+"\n").to_utf8_buffer())
    var response=""
    for i in range(120):
        client.poll()
        bridge.poll()
        if client.get_available_bytes()>0:
            response+=client.get_utf8_string(client.get_available_bytes())
            if response.contains("\n"):break
        await process_frame
    assert(response.contains("\"type\":\"EMPTY\""))
    client.put_data((JSON.stringify({"bridge_version":1,"token":token,"type":"H3_SETTINGS","payload":{"width":640,"height":384,"frames":36,"fps":29.97}})+"\n").to_utf8_buffer())
    response=""
    for i in range(120):
        client.poll()
        bridge.poll()
        if client.get_available_bytes()>0:
            response+=client.get_utf8_string(client.get_available_bytes())
            if response.contains("\n"):break
        await process_frame
    if not response.contains("\"type\":\"ACK\""):
        push_error("H3_SETTINGS response: "+response)
        bridge.stop()
        quit(1)
        return
    assert(bridge.control_state.has("H3_SETTINGS"))
    assert(bridge.phone_settings().fps==29.97)
    assert(bridge.is_control_live("H3_SETTINGS"))
    var accepted_settings=bridge.phone_settings()
    for change in [{"width":255},{"width":641},{"height":0},{"height":4097},{"frames":1001},{"fps":241.0},{"fps":0.0}]:
        var invalid_settings={"width":640,"height":384,"frames":36,"fps":29.97}
        invalid_settings.merge(change,true)
        assert((await request(bridge,client,token,"H3_SETTINGS",invalid_settings)).get("type")=="ERROR")
        assert(bridge.phone_settings()==accepted_settings)
    var status={"project_id":"checkpoint_project","shot_id":"checkpoint_shot","revision":2,"status":"rendering","progress_percent":17}
    var manifest={"project_id":"checkpoint_project","shots":[{"shot_id":"checkpoint_shot","revision":2}]}
    var status_ack=await request(bridge,client,token,"RENDER_STATUS",status)
    assert(status_ack.get("type")=="ACK" and status_ack.get("for")=="RENDER_STATUS")
    assert(status_ack.get("project_id")==status.project_id and status_ack.get("shot_id")==status.shot_id)
    assert(status_ack.get("revision")==status.revision)
    assert(bridge.matching_render_status("checkpoint_project",manifest).progress_percent==17)
    assert(bridge.is_control_live("RENDER_STATUS","checkpoint_project"))
    # Incomplete, wrong types, and stale revisions cannot displace the accepted report.
    for change in [{"revision":0},{"revision":"2"},{"revision":1.5},{"revision":1},{"progress_percent":101},{"progress_percent":-1},{"progress_percent":17.5},{"progress_percent":"17"},{"project_id":12},{"shot_id":"../bad"},{"status":"bad status"}]:
        var invalid=status.duplicate(true)
        invalid.merge(change,true)
        assert((await request(bridge,client,token,"RENDER_STATUS",invalid)).get("type")=="ERROR")
        assert(bridge.render_status_for("checkpoint_project").progress_percent==17)
    var legacy=status.duplicate(true)
    legacy.erase("revision")
    assert((await request(bridge,client,token,"RENDER_STATUS",legacy)).get("type")=="ERROR")
    var other=status.duplicate(true)
    other.project_id="other_project"
    other.progress_percent=84
    assert((await request(bridge,client,token,"RENDER_STATUS",other)).get("type")=="ACK")
    assert(bridge.render_status_for("checkpoint_project").progress_percent==17)
    assert(bridge.render_status_for("other_project").progress_percent==84)
    assert(bridge.matching_render_status("other_project",manifest).is_empty())
    var revised=manifest.duplicate(true)
    revised.shots[0].revision=3
    assert(bridge.matching_render_status("checkpoint_project",revised).is_empty())
    assert((await request(bridge,client,token,"H3_SETTINGS",{"width":640.5,"height":384,"frames":36,"fps":29.97})).get("type")=="ERROR")
    assert(bridge.phone_settings().width==640)
    assert((await request(bridge,client,token,"H3_SETTINGS",{"available":"false"})).get("type")=="ERROR")
    assert((await request(bridge,client,token,"H3_SETTINGS",{"available":false,"width":640})).get("type")=="ERROR")
    assert(bridge.phone_settings().width==640)
    assert((await request(bridge,client,token,"H3_SETTINGS",{"available":false})).get("type")=="ACK")
    assert(bridge.phone_settings().is_empty() and bridge.phone_settings_unavailable())
    assert(bridge.is_control_live("H3_SETTINGS"))
    assert((await request(bridge,client,token,"H3_SETTINGS",{"width":640,"height":384,"frames":36,"fps":29.97})).get("type")=="ACK")
    assert(not bridge.phone_settings_unavailable())
    # Receipt age is session-local, never restored from persisted JSON.
    bridge.control_reports["RENDER_STATUS:checkpoint_project"]=Time.get_ticks_msec()-Bridge.STATUS_FRESH_MS-1
    assert(not bridge.is_control_live("RENDER_STATUS","checkpoint_project"))
    var truncated="user://truncated_"+suffix+".mp4"
    var movie=FileAccess.open(truncated,FileAccess.WRITE)
    movie.big_endian=true
    movie.store_32(16)
    movie.store_buffer("ftypisom0000".to_ascii_buffer())
    movie.store_32(9999)
    movie.store_buffer("mdat".to_ascii_buffer())
    movie.close()
    assert(not Bridge.Media.valid_video(truncated,24))
    DirAccess.remove_absolute(ProjectSettings.globalize_path(truncated))
    # Stage real identity, pose-guide and prop bytes for one immutable shot.
    var media=preload("res://director_media_transfer.gd")
    var media_source="user://director_assets_v3/media_test_"+suffix+".png"
    DirAccess.make_dir_recursive_absolute(ProjectSettings.globalize_path(media_source.get_base_dir()))
    var media_img=Image.create_empty(256,256,false,Image.FORMAT_RGB8)
    var media_raw=Crypto.new().generate_random_bytes(256*256*3)
    media_img.set_data(256,256,false,Image.FORMAT_RGB8,media_raw)
    assert(media_img.save_png(media_source)==OK)
    var media_bytes=FileAccess.get_file_as_bytes(media_source)
    assert(media_bytes.size()>media.CHUNK_BYTES*2)
    DirAccess.make_dir_recursive_absolute(ProjectSettings.globalize_path(outgoing))
    var assembly={"type":"PROJECT_ASSEMBLE","version":1,"project_id":"p","clips":[{"shot_id":"shot_0001","revision":3,"clip_uri":"phone://one","sha256":"a".repeat(64),"transition":"cut"}]}
    # Continuous audio belongs to the immutable assembly, not an H3 shot.
    var music_path="user://director_bridge_soundtrack_%s.wav" % suffix
    var music=PackedByteArray()
    music.resize(70000)
    for n in range(music.size()):music[n]=n%251
    var music_file=FileAccess.open(music_path,FileAccess.WRITE)
    music_file.store_buffer(music)
    music_file.close()
    assembly.soundtrack_uri=music_path
    assembly.soundtrack_sha256=FileAccess.get_sha256(music_path)
    var key=Bridge.Exchange.assembly_key(assembly)
    var assembly_path=outgoing.path_join("PROJECT_ASSEMBLE_%s.json" % key)
    var assembly_file=FileAccess.open(assembly_path,FileAccess.WRITE)
    assembly_file.store_string(JSON.stringify(assembly,"  "))
    assembly_file.close()
    var audio_identity={"project_id":"p","assembly_id":key,"sha256":assembly.soundtrack_sha256,"offset":0}
    var first_audio=await request(bridge,client,token,"ASSEMBLY_AUDIO_CHUNK",audio_identity)
    assert(first_audio.get("type")=="ASSEMBLY_AUDIO_CHUNK" and first_audio.get("bytes")==music.size())
    assert(Marshalls.base64_to_raw(first_audio.base64)==music.slice(0,Bridge.Media.CHUNK_BYTES))
    # Editing the selected music during a transfer must not splice new bytes
    # into an immutable queued soundtrack revision.
    var replaced=FileAccess.open(music_path,FileAccess.WRITE)
    replaced.store_buffer(PackedByteArray([1,2,3,4]))
    replaced.close()
    audio_identity.offset=Bridge.Media.CHUNK_BYTES
    var second_audio=await request(bridge,client,token,"ASSEMBLY_AUDIO_CHUNK",audio_identity)
    assert(second_audio.get("type")=="ASSEMBLY_AUDIO_CHUNK")
    assert(Marshalls.base64_to_raw(second_audio.base64)==music.slice(Bridge.Media.CHUNK_BYTES,Bridge.Media.CHUNK_BYTES*2))
    audio_identity.sha256="f".repeat(64)
    assert((await request(bridge,client,token,"ASSEMBLY_AUDIO_CHUNK",audio_identity)).get("type")=="ERROR")
    audio_identity.sha256=assembly.soundtrack_sha256
    audio_identity.assembly_id="e".repeat(64)
    assert((await request(bridge,client,token,"ASSEMBLY_AUDIO_CHUNK",audio_identity)).get("type")=="ERROR")
    var delivered=await request(bridge,client,token,"PULL",{})
    assert(Bridge.Exchange.same_wire_payload(delivered.payload,assembly))
    # Production downloads audio after PULL; it must not consume or release
    # the leased assembly and must still allow the exact completion receipt.
    audio_identity.assembly_id=key
    audio_identity.offset=0
    var replay_audio=await request(bridge,client,token,"ASSEMBLY_AUDIO_CHUNK",audio_identity)
    assert(replay_audio.get("type")=="ASSEMBLY_AUDIO_CHUNK")
    # Simulate a tablet restart and deleted imported source. The verified
    # content-addressed spool must still resume the original assembly.
    assert(DirAccess.remove_absolute(ProjectSettings.globalize_path(music_path))==OK)
    bridge.assembly_audio_snapshots.clear()
    audio_identity.offset=Bridge.Media.CHUNK_BYTES
    var recovered_audio=await request(bridge,client,token,"ASSEMBLY_AUDIO_CHUNK",audio_identity)
    assert(recovered_audio.get("type")=="ASSEMBLY_AUDIO_CHUNK")
    assert(Marshalls.base64_to_raw(recovered_audio.base64)==music.slice(Bridge.Media.CHUNK_BYTES,Bridge.Media.CHUNK_BYTES*2))
    assert((await request(bridge,client,token,"PULL",{})).get("type")=="EMPTY")
    var film={"assembly_id":key,"project_id":"wrong","sha256":"b".repeat(64),"bytes":2000}
    assert((await request(bridge,client,token,"PROJECT_COMPLETE",film)).type=="ERROR")
    film.project_id="p"
    assert((await request(bridge,client,token,"PROJECT_COMPLETE",film)).type=="RECEIVED")
    assert(not FileAccess.file_exists(assembly_path))
    assert((await request(bridge,client,token,"PROJECT_COMPLETE",film)).type=="RECEIVED")
    film.sha256="f".repeat(64)
    assert((await request(bridge,client,token,"PROJECT_COMPLETE",film)).type=="ERROR")
    var media_queued={"type":"SHOT_READY","project_id":"media_"+suffix,"shot_id":"shot_0001","revision":3,"references":{"characters":[{"reference":media_source}]},"shot":{"start":{"items":[]},"end":{"items":[]},"start_guide":media_source}}
    media_queued.media_manifest=media.stage(media_queued,outgoing.path_join("media"))
    assert(media.valid_manifest(media_queued.media_manifest))
    assert(media_queued.media_manifest.assets.size()==1)
    var media_asset=media_queued.media_manifest.assets[0]
    var media_queue_path=outgoing.path_join("media_request.json")
    var media_queue_file=FileAccess.open(media_queue_path,FileAccess.WRITE)
    media_queue_file.store_string(JSON.stringify(media_queued))
    media_queue_file.close()
    assert((await request(bridge,client,token,"PULL",{})).get("payload",{}).get("media_manifest",{}).assets.size()==1)
    # A verified-media status is accepted only for this exact queued revision.
    var ready={"project_id":media_queued.project_id,"shot_id":media_queued.shot_id,"revision":3,"status":"media_ready","progress_percent":0}
    var ready_ack=await request(bridge,client,token,"RENDER_STATUS",ready)
    assert(ready_ack.get("type")=="ACK" and ready_ack.get("for")=="RENDER_STATUS")
    assert(ready_ack.get("project_id")==media_queued.project_id)
    assert(ready_ack.get("shot_id")==media_queued.shot_id and ready_ack.get("revision")==3)
    assert(bridge.render_status_for(media_queued.project_id).status=="media_ready")
    for change in [{"shot_id":"other"},{"revision":2},{"revision":4},{"project_id":"other_project"}]:
        var wrong=ready.duplicate(true)
        wrong.merge(change,true)
        assert((await request(bridge,client,token,"RENDER_STATUS",wrong)).get("type")=="ERROR")
    assert(bridge.render_status_for(media_queued.project_id).revision==3)

    # The snapshot, not the original path, is used after staging.
    DirAccess.remove_absolute(ProjectSettings.globalize_path(media_source))
    assert(media.stage(media_queued,outgoing.path_join("media")).is_empty())
    var chunk_request={"project_id":media_queued.project_id,"shot_id":media_queued.shot_id,"revision":3,"sha256":media_asset.sha256,"offset":0}
    # Transfer interruption is not a lease completion. The phone can resume
    # from the next chunk on a new authenticated socket without re-staging
    # the immutable snapshot or changing its content hash.
    var first_chunk=await request(bridge,client,token,"ASSET_CHUNK",chunk_request)
    assert(first_chunk.get("type")=="ASSET_CHUNK" and first_chunk.offset==0)
    var downloaded=Marshalls.base64_to_raw(first_chunk.base64)
    assert(downloaded==media_bytes.slice(0,mini(media.CHUNK_BYTES,media_bytes.size())))
    client.disconnect_from_host()
    for i in range(120):
        bridge.poll()
        if bridge.peer==null:break
        await process_frame
    assert(bridge.peer==null and bridge.buffer.is_empty())
    var resumed=StreamPeerTCP.new()
    assert(resumed.connect_to_host("127.0.0.1",Bridge.PORT)==OK)
    for i in range(120):
        resumed.poll()
        bridge.poll()
        if resumed.get_status()==StreamPeerTCP.STATUS_CONNECTED and bridge.peer!=null:break
        await process_frame
    assert(resumed.get_status()==StreamPeerTCP.STATUS_CONNECTED and bridge.peer!=null)
    client=resumed
    assert((await pair(bridge,client,token)).get("type")=="ACK")
    assert((await request(bridge,client,token,"PULL",{})).get("payload",{}).get("media_manifest",{}).assets[0].sha256==media_asset.sha256)
    for offset in range(media.CHUNK_BYTES,media_bytes.size(),media.CHUNK_BYTES):
        chunk_request.offset=offset
        var part=await request(bridge,client,token,"ASSET_CHUNK",chunk_request)
        assert(part.get("type")=="ASSET_CHUNK" and part.offset==offset and part.sha256==media_asset.sha256)
        assert(part.eof==(offset+media.CHUNK_BYTES>=media_bytes.size()))
        downloaded.append_array(Marshalls.base64_to_raw(part.base64))
    assert(downloaded==media_bytes)
    for change in [{"project_id":"other"},{"shot_id":"other"},{"revision":2},{"revision":3.5},{"sha256":"../secret"},{"sha256":"0".repeat(64)},{"offset":1},{"offset":-32768},{"offset":"0"}]:
        var bad=chunk_request.duplicate(true)
        bad.merge(change,true)
        assert((await request(bridge,client,token,"ASSET_CHUNK",bad)).get("type")=="ERROR")
    DirAccess.remove_absolute(ProjectSettings.globalize_path(media_queue_path))
    chunk_request.offset=0
    assert((await request(bridge,client,token,"ASSET_CHUNK",chunk_request)).get("type")=="ERROR")
    DirAccess.remove_absolute(ProjectSettings.globalize_path(outgoing.path_join("media").path_join(media_asset.sha256+".png")))
    DirAccess.remove_absolute(ProjectSettings.globalize_path(outgoing.path_join("media")))
    # A full authored scene package must retain secondary photo views and
    # the local-only reconstructed model. A readiness report or completed
    # shot cannot bypass the exact-revision package acknowledgement.
    var extra_root="user://director_assets_v3/"
    var secondary=extra_root+"secondary_"+suffix+".png"
    var scan=extra_root+"scan_"+suffix+".glb"
    assert(bridge._write_bytes(secondary,media_bytes))
    assert(bridge._write_bytes(scan,PackedByteArray([1,2,3,4,5])))
    var actor={"id":"actor_1","kind":"actor","reference":secondary,"photo_views":{"face":secondary},"scan_asset":scan,"appearance_mode":"scan","wardrobe":{"top":"reference"}}
    var authored={"start":{"items":[actor]},"end":{"items":[actor]},"keyframes":[]}
    var compiled=authored.duplicate(true)
    for side in ["start","end"]:
        compiled[side].items[0].erase("scan_asset")
        compiled[side].items[0].erase("appearance_mode")
    var packaged={"type":"SHOT_READY","project_id":"package_"+suffix,"shot_id":"shot_0001","revision":1,"shot":compiled,"references":{"characters":[]},"previous_ending_frames":[]}
    assert(media.stage_package(packaged,authored,["actor_1"],outgoing.path_join("media")))
    assert(media.valid_manifest(packaged.media_manifest) and packaged.media_manifest.assets.size()==3)
    var digest=media.package_hash(packaged)
    assert(not digest.is_empty())
    var saved_pack=JSON.parse_string(FileAccess.get_file_as_string(outgoing.path_join("media").path_join(digest+".json")))
    assert(saved_pack.authored_shot.start.items[0].scan_asset==scan)
    assert(saved_pack.authored_shot.start.items[0].appearance_mode=="scan")
    assert(saved_pack.request.media_manifest.assets.size()==2)
    var package_queue=outgoing.path_join("package_request.json")
    assert(bridge._write_bytes(package_queue,JSON.stringify(packaged).to_utf8_buffer()))
    var identity={"project_id":packaged.project_id,"shot_id":packaged.shot_id,"revision":1,"sha256":digest}
    var package_status=identity.duplicate(true)
    package_status.merge({"status":"media_ready","progress_percent":0})
    assert((await request(bridge,client,token,"RENDER_STATUS",package_status)).type=="ERROR")
    var early_result={"type":"SHOT_COMPLETE","version":1,"project_id":identity.project_id,"shot_id":identity.shot_id,"revision":1,"clip_uri":"phone://not_validated","ending_frames":["end.png"]}
    var early_request={"type":"SHOT_COMPLETE","bridge_version":1,"token":token,"result":early_result,"images":[{"name":"end.png","base64":Marshalls.raw_to_base64(media_bytes)}]}
    assert((await request(bridge,client,token,"SHOT_COMPLETE",early_request)).get("reason")=="shot package not validated")
    var package_wrong=identity.duplicate(true)
    package_wrong.sha256="f".repeat(64)
    assert((await request(bridge,client,token,"SHOT_PACKAGE_VALIDATED",package_wrong)).type=="ERROR")
    package_wrong=identity.duplicate(true)
    package_wrong.revision=2
    assert((await request(bridge,client,token,"SHOT_PACKAGE_VALIDATED",package_wrong)).type=="ERROR")
    var package_result=await request(bridge,client,token,"ASSET_CHUNK",{"project_id":identity.project_id,"shot_id":identity.shot_id,"revision":identity.revision,"sha256":digest,"offset":0})
    assert(package_result.type=="ASSET_CHUNK" and package_result.sha256==digest)
    assert(Marshalls.base64_to_raw(package_result.base64).get_string_from_utf8().sha256_text()==digest)
    var package_ack=await request(bridge,client,token,"SHOT_PACKAGE_VALIDATED",identity)
    assert(package_ack.type=="ACK" and package_ack.sha256==digest)
    var reopened_bridge=Bridge.new()
    reopened_bridge.outgoing_dir=outgoing
    assert(reopened_bridge._scene_package_validated(packaged))
    assert((await request(bridge,client,token,"SHOT_PACKAGE_VALIDATED",identity))==package_ack)
    assert((await request(bridge,client,token,"RENDER_STATUS",package_status)).type=="ACK")
    DirAccess.remove_absolute(ProjectSettings.globalize_path(package_queue))
    assert((await request(bridge,client,token,"SHOT_PACKAGE_VALIDATED",identity)).type=="ERROR")
    print("DIRECTOR_SCENE_PACKAGE_ACK_PASSED")
    # Phone-to-tablet return path: persist an actual PNG prefix, lose the
    # socket, authenticate a new connection, retry a lost chunk ACK, and
    # commit exactly once. None of the incomplete bytes are a shot result.
    var return_id={"project_id":"return_"+suffix,"shot_id":"shot_0001","revision":7}
    var return_queue=outgoing.path_join("return_request.json")
    var return_payload={"type":"SHOT_READY","shot":{},"references":{}}
    return_payload.merge(return_id)
    assert(bridge._write_bytes(return_queue,JSON.stringify(return_payload).to_utf8_buffer()))
    var return_chunk=return_id.duplicate(true)
    return_chunk.merge({"index":0,"bytes":media_bytes.size(),"sha256":media_asset.sha256,"offset":0,
        "base64":Marshalls.raw_to_base64(media_bytes.slice(0,media.CHUNK_BYTES))})
    var return_reply=await request(bridge,client,token,"FRAME_CHUNK",return_chunk)
    assert(return_reply.get("type")=="ACK" and return_reply.next_offset==media.CHUNK_BYTES)
    assert(not FileAccess.file_exists(bridge._receipt(return_id.project_id,return_id.shot_id,7)))
    client.disconnect_from_host()
    for i in range(120):
        bridge.poll()
        if bridge.peer==null:break
        await process_frame
    var return_client=StreamPeerTCP.new()
    assert(return_client.connect_to_host("127.0.0.1",Bridge.PORT)==OK)
    for i in range(120):
        return_client.poll()
        bridge.poll()
        if return_client.get_status()==StreamPeerTCP.STATUS_CONNECTED and bridge.peer!=null:break
        await process_frame
    client=return_client
    assert((await pair(bridge,client,token)).get("type")=="ACK")
    var conflicting_chunk=return_chunk.duplicate(true)
    conflicting_chunk.sha256="f".repeat(64)
    assert((await request(bridge,client,token,"FRAME_CHUNK",conflicting_chunk)).get("type")=="ERROR")
    assert((await request(bridge,client,token,"FRAME_CHUNK",return_chunk)).next_offset==media.CHUNK_BYTES)
    for offset in range(media.CHUNK_BYTES,media_bytes.size(),media.CHUNK_BYTES):
        return_chunk.offset=offset
        return_chunk.base64=Marshalls.raw_to_base64(media_bytes.slice(offset,mini(offset+media.CHUNK_BYTES,media_bytes.size())))
        return_reply=await request(bridge,client,token,"FRAME_CHUNK",return_chunk)
        assert(return_reply.get("type")=="ACK" and return_reply.next_offset==mini(offset+media.CHUNK_BYTES,media_bytes.size()))
    var return_result={"type":"SHOT_COMPLETE","version":1,"clip_uri":"phone://returned.mp4","ending_frames":["returned.png"]}
    return_result.merge(return_id)
    var return_request={"type":"SHOT_COMPLETE","bridge_version":1,"token":token,"result":return_result,
        "images":[{"name":"returned.png","sha256":media_asset.sha256,"bytes":media_bytes.size()}]}
    assert((await request(bridge,client,token,"SHOT_COMPLETE",return_request)).get("type")=="RECEIVED")
    assert(not FileAccess.file_exists(return_queue))
    var returned_path=incoming.path_join("assets/%s_%s_r7_000.png" % [return_id.project_id,return_id.shot_id])
    assert(FileAccess.get_file_as_bytes(returned_path)==media_bytes)
    assert((await request(bridge,client,token,"SHOT_COMPLETE",return_request)).get("duplicate",false))
    print("DIRECTOR_BIDIRECTIONAL_MEDIA_RESUME_PASSED")
    # A disconnected client with an incomplete SHOT_COMPLETE line must not commit a result.
    var partial=StreamPeerTCP.new()
    assert(partial.connect_to_host("127.0.0.1",Bridge.PORT)==OK)
    for i in range(100):
        partial.poll()
        bridge.poll()
        if partial.get_status()==StreamPeerTCP.STATUS_CONNECTED and bridge.peer!=null:break
        await process_frame
    # Release the first client so the bridge can accept the interrupted transfer.
    client.disconnect_from_host()
    for i in range(100):
        bridge.poll()
        if bridge.peer==null:break
        await process_frame
    for i in range(100):
        partial.poll()
        bridge.poll()
        if bridge.peer!=null:break
        await process_frame
    assert(bridge.peer!=null)
    partial.put_data((JSON.stringify({"bridge_version":1,"token":token,"type":"SHOT_COMPLETE"}) + "truncated").to_utf8_buffer())
    for i in range(10):
        partial.poll()
        bridge.poll()
        await process_frame
    partial.disconnect_from_host()
    for i in range(100):
        bridge.poll()
        if bridge.peer==null:break
        await process_frame
    assert(bridge.peer==null)
    assert(not bridge.is_control_live("H3_SETTINGS"))
    assert(not bridge.is_control_live("RENDER_STATUS","other_project"))
    assert(bridge.buffer.is_empty())
    var in_dir=DirAccess.open(incoming)
    assert(in_dir!=null)
    for filename in in_dir.get_files():
        assert(not filename.begins_with("bridge_") or filename=="bridge_control_state.json" or filename==bridge._receipt(return_id.project_id,return_id.shot_id,7).get_file())
    # The authenticated bridge must accept a fresh client after interrupted input.
    var recovered=StreamPeerTCP.new()
    assert(recovered.connect_to_host("127.0.0.1",Bridge.PORT)==OK)
    for i in range(100):
        recovered.poll()
        bridge.poll()
        if recovered.get_status()==StreamPeerTCP.STATUS_CONNECTED and bridge.peer!=null:break
        await process_frame
    recovered.put_data((JSON.stringify({"bridge_version":1,"token":token,"type":"PULL"})+"\n").to_utf8_buffer())
    response=""
    for i in range(120):
        recovered.poll()
        bridge.poll()
        if recovered.get_available_bytes()>0:
            response+=recovered.get_utf8_string(recovered.get_available_bytes())
            if response.contains("\n"):break
        await process_frame
    assert(JSON.parse_string(response.strip_edges()).get("type")=="EMPTY")
    # Persist an authenticated shot with a real PNG, then restart the bridge.
    var queued={"type":"SHOT_READY","project_id":"checkpoint_project","shot_id":"checkpoint_shot","revision":2,"shot":{},"references":{}}
    assert(DirAccess.make_dir_recursive_absolute(ProjectSettings.globalize_path(outgoing))==OK)
    var queued_path=outgoing.path_join("checkpoint_shot.json")
    var outgoing_file=FileAccess.open(queued_path,FileAccess.WRITE)
    assert(outgoing_file!=null)
    outgoing_file.store_string(JSON.stringify(queued))
    outgoing_file.close()
    var frame=Image.create(2,2,false,Image.FORMAT_RGBA8)
    frame.fill(Color.RED)
    var png=frame.save_png_to_buffer()
    assert(not png.is_empty())
    var completion={"type":"SHOT_COMPLETE","version":1,"clip_uri":"phone://clip.mp4","project_id":"checkpoint_project","shot_id":"checkpoint_shot","revision":2,"ending_frames":["end.png"]}
    var request={"bridge_version":1,"token":token,"type":"SHOT_COMPLETE","result":completion,"images":[{"name":"end.png","base64":Marshalls.raw_to_base64(png)}]}
    for change in [{"version":2},{"version":null},{"clip_uri":" "},{"clip_uri":false},{"project_id":"wrong"},{"revision":1}]:
        var invalid=request.duplicate(true)
        invalid.result.merge(change,true)
        assert((await self.request(bridge,recovered,token,"SHOT_COMPLETE",invalid)).type=="ERROR")
        assert(FileAccess.file_exists(queued_path))
    print("CHECKPOINT_ID_DIAGNOSTIC project=",bridge._safe_id("checkpoint_project")," shot=",bridge._safe_id("checkpoint_shot")," revision_type=",typeof(completion["revision"])," revision=",completion["revision"])
    recovered.put_data((JSON.stringify(request)+"\n").to_utf8_buffer())
    response=""
    for i in range(120):
        recovered.poll()
        bridge.poll()
        if recovered.get_available_bytes()>0:
            response+=recovered.get_utf8_string(recovered.get_available_bytes())
            if response.contains("\n"):break
        await process_frame
    if not JSON.parse_string(response.strip_edges()) is Dictionary or JSON.parse_string(response.strip_edges()).get("type")!="RECEIVED":
        push_error("Checkpoint first SHOT_COMPLETE response: "+response)
        bridge.stop()
        quit(1)
        return
    var committed=incoming.path_join("bridge_checkpoint_project_checkpoint_shot_r2.json")
    var asset=incoming.path_join("assets/checkpoint_project_checkpoint_shot_r2_000.png")
    assert(FileAccess.file_exists(committed))
    assert(FileAccess.get_file_as_bytes(asset)==png)
    recovered.disconnect_from_host()
    bridge.stop()
    assert(bridge.start(token,incoming,outgoing,"127.0.0.1",processed)==OK)
    assert(FileAccess.file_exists(committed))
    assert(FileAccess.get_file_as_bytes(asset)==png)
    assert(bridge.phone_settings().width==640)
    assert(bridge.matching_render_status("checkpoint_project",manifest).progress_percent==17)
    assert(not bridge.is_control_live("H3_SETTINGS"))
    assert(not bridge.is_control_live("RENDER_STATUS","checkpoint_project"))
    assert(DirAccess.make_dir_recursive_absolute(ProjectSettings.globalize_path(processed))==OK)
    assert(DirAccess.rename_absolute(ProjectSettings.globalize_path(committed),ProjectSettings.globalize_path(processed.path_join(committed.get_file())))==OK)
    # Reproduce a crash after result commit but before queue deletion.
    outgoing_file=FileAccess.open(queued_path,FileAccess.WRITE)
    outgoing_file.store_string(JSON.stringify(queued))
    outgoing_file.close()
    var restarted=StreamPeerTCP.new()
    assert(restarted.connect_to_host("127.0.0.1",Bridge.PORT)==OK)
    for i in range(100):
        restarted.poll()
        bridge.poll()
        if restarted.get_status()==StreamPeerTCP.STATUS_CONNECTED and bridge.peer!=null:break
        await process_frame
    assert(not bridge.is_control_live("RENDER_STATUS","checkpoint_project"))
    assert((await self.request(bridge,restarted,token,"RENDER_STATUS",status)).get("type")=="ACK")
    assert(bridge.is_control_live("RENDER_STATUS","checkpoint_project"))
    assert((await self.request(bridge,restarted,token,"PULL",{})).type=="EMPTY")
    var conflict=request.duplicate(true)
    conflict.result.clip_uri="phone://other.mp4"
    assert((await self.request(bridge,restarted,token,"SHOT_COMPLETE",conflict)).type=="ERROR")
    restarted.put_data((JSON.stringify(request)+"\n").to_utf8_buffer())
    response=""
    for i in range(120):
        restarted.poll()
        bridge.poll()
        if restarted.get_available_bytes()>0:
            response+=restarted.get_utf8_string(restarted.get_available_bytes())
            if response.contains("\n"):break
        await process_frame
    var duplicate=JSON.parse_string(response.strip_edges())
    assert(duplicate.get("type")=="RECEIVED" and duplicate.get("duplicate",false))
    assert(duplicate.project_id==completion.project_id and not FileAccess.file_exists(queued_path))
    var stale=request.duplicate(true)
    stale["result"]["revision"]=1
    restarted.put_data((JSON.stringify(stale)+"\n").to_utf8_buffer())
    response=""
    for i in range(120):
        restarted.poll()
        bridge.poll()
        if restarted.get_available_bytes()>0:
            response+=restarted.get_utf8_string(restarted.get_available_bytes())
            if response.contains("\n"):break
        await process_frame
    assert(JSON.parse_string(response.strip_edges()).get("type")=="ERROR")
    assert(FileAccess.get_file_as_bytes(asset)==png)
    # Cancellation is an authenticated two-phase handoff. Requesting it
    # pauses delivery but does not claim that the active renderer has stopped.
    var stop_id={"project_id":"correction_project","shot_id":"shot_0002","revision":4}
    var stop_queue=outgoing.path_join("correction_shot.json")
    var stop_payload={"type":"SHOT_READY","version":1,"require_clip":true,"shot":{},"references":{}}
    stop_payload.merge(stop_id)
    assert(bridge._write_bytes(stop_queue,JSON.stringify(stop_payload).to_utf8_buffer()))
    assert((await self.request(bridge,restarted,token,"SHOT_LEASE_STATE",stop_id)).state=="active")
    assert((await self.request(bridge,restarted,token,"SHOT_CANCEL_ACK",stop_id)).type=="ERROR")
    var marker=stop_id.duplicate(true)
    marker.merge({"type":"SHOT_CANCEL_REQUEST","version":1})
    var marker_path=outgoing.path_join(Bridge.Exchange.cancellation_name(marker.project_id,marker.shot_id,4))
    assert(bridge._write_bytes(marker_path,JSON.stringify(marker).to_utf8_buffer()))
    assert((await self.request(bridge,restarted,token,"SHOT_LEASE_STATE",stop_id)).state=="cancel_requested")
    assert((await self.request(bridge,restarted,token,"PULL",{})).type=="EMPTY")
    assert(Bridge.Exchange.same_wire_payload((await self.request(bridge,restarted,token,"CANCEL_POLL",{})).payload,marker))
    var stopping=stop_id.duplicate(true)
    stopping.merge({"status":"generating","progress_percent":20})
    assert((await self.request(bridge,restarted,token,"RENDER_STATUS",stopping)).cancel_requested)
    var wrong_stop=stop_id.duplicate(true)
    wrong_stop.revision=5
    assert((await self.request(bridge,restarted,token,"SHOT_CANCEL_ACK",wrong_stop)).type=="ERROR")
    assert(FileAccess.file_exists(stop_queue))
    assert((await self.request(bridge,restarted,token,"SHOT_CANCEL_ACK",stop_id)).state=="cancelled")
    assert(not FileAccess.file_exists(stop_queue) and not FileAccess.file_exists(marker_path))
    var stopped_receipt=bridge._receipt(stop_id.project_id,stop_id.shot_id,4)
    assert(JSON.parse_string(FileAccess.get_file_as_string(stopped_receipt)).type=="SHOT_CANCELLED")
    assert(DirAccess.rename_absolute(ProjectSettings.globalize_path(stopped_receipt),ProjectSettings.globalize_path(processed.path_join(stopped_receipt.get_file())))==OK)
    # Lost ACK after tablet archives the receipt: the phone may retry safely.
    assert((await self.request(bridge,restarted,token,"SHOT_LEASE_STATE",stop_id)).state=="cancelled")
    assert((await self.request(bridge,restarted,token,"SHOT_CANCEL_ACK",stop_id)).state=="cancelled")
    var late=request.duplicate(true)
    late.result.merge(stop_id,true)
    assert((await self.request(bridge,restarted,token,"SHOT_COMPLETE",late)).type=="ERROR")
    # Existing successful results can never be overwritten by a stop request.
    var finished_id={"project_id":completion.project_id,"shot_id":completion.shot_id,"revision":completion.revision}
    assert((await self.request(bridge,restarted,token,"SHOT_CANCEL_ACK",finished_id)).state=="completed")
    assert(FileAccess.get_file_as_bytes(asset)==png)
    restarted.put_data((JSON.stringify({"token":token,"bridge_version":2,"type":"PULL"})+"\n").to_utf8_buffer())
    for i in range(120):
        bridge.poll()
        if bridge.peer==null:break
        await process_frame
    assert(bridge.peer==null and bridge.compatibility_error.contains("Incompatible"))
    restarted.disconnect_from_host()
    bridge.stop()
    assert(not bridge.server.is_listening())
    var fresh_token=Crypto.new().generate_random_bytes(24).hex_encode()
    assert(bridge.start(fresh_token,incoming,outgoing,"127.0.0.1",processed)==OK)
    var obsolete=StreamPeerTCP.new()
    assert(obsolete.connect_to_host("127.0.0.1",Bridge.PORT)==OK)
    for i in range(120):
        obsolete.poll()
        bridge.poll()
        if obsolete.get_status()==StreamPeerTCP.STATUS_CONNECTED and bridge.peer!=null:break
        await process_frame
    assert((await pair(bridge,obsolete,token)).get("type","ERROR")=="ERROR")
    assert(bridge.peer==null and bridge.buffer.is_empty())
    var fresh=StreamPeerTCP.new()
    assert(fresh.connect_to_host("127.0.0.1",Bridge.PORT)==OK)
    for i in range(120):
        fresh.poll()
        bridge.poll()
        if fresh.get_status()==StreamPeerTCP.STATUS_CONNECTED and bridge.peer!=null:break
        await process_frame
    assert((await pair(bridge,fresh,fresh_token)).get("type")=="ACK")
    assert((await self.request(bridge,fresh,fresh_token,"SHOT_LEASE_STATE",finished_id)).state=="completed")
    assert(FileAccess.get_file_as_bytes(asset)==png)
    # Exercise the actual authenticated two-shot delivery order followed by
    # the terminal film command. Synthetic frames replace native H3 inference
    # in this host-only integration test; phone MP4 publication is tested by
    # Android integration separately.
    # Host-only transport simulation has no native MP4 to upload. The real
    # production queue requires clip_media and remains fail-closed; exercise
    # the authentic result/receipt protocol here without weakening that guard.
    var sequence_project="sequence_"+suffix
    var sequence_ids=["shot_0001","shot_0002"]
    for shot_name in sequence_ids:
        var queued_shot={"type":"SHOT_READY","version":1,"require_clip":false,
            "project_id":sequence_project,"shot_id":shot_name,"revision":1,
            "shot":{},"references":{}}
        var queue_file=outgoing.path_join("sequence_"+shot_name+".json")
        assert(bridge._write_bytes(queue_file,JSON.stringify(queued_shot).to_utf8_buffer()))
        var picked=await self.request(bridge,fresh,fresh_token,"PULL",{})
        assert(picked.get("type")=="QUEUED")
        assert(picked.payload.project_id==sequence_project and picked.payload.shot_id==shot_name)
        assert((await self.request(bridge,fresh,fresh_token,"PULL",{})).get("type")=="EMPTY")
        var render_status={"project_id":sequence_project,"shot_id":shot_name,"revision":1,
            "status":"generating","progress_percent":75}
        assert((await self.request(bridge,fresh,fresh_token,"RENDER_STATUS",render_status)).type=="ACK")
        var shot_result={"type":"SHOT_COMPLETE","version":1,"project_id":sequence_project,
            "shot_id":shot_name,"revision":1,"clip_uri":"phone://"+sequence_project+"/"+shot_name+"/r1",
            "ending_frames":["end.png"]}
        var complete_message={"bridge_version":1,"token":fresh_token,"type":"SHOT_COMPLETE",
            "result":shot_result,"images":[{"name":"end.png","base64":Marshalls.raw_to_base64(png)}]}
        var accepted=await self.request(bridge,fresh,fresh_token,"SHOT_COMPLETE",complete_message)
        assert(accepted.get("type")=="RECEIVED" and accepted.get("shot_id")==shot_name)
        assert(not FileAccess.file_exists(queue_file))
        assert((await self.request(bridge,fresh,fresh_token,"SHOT_LEASE_STATE",
            {"project_id":sequence_project,"shot_id":shot_name,"revision":1})).state=="completed")
    var final_request={"type":"PROJECT_ASSEMBLE","version":1,"project_id":sequence_project,
        "clips":[{"shot_id":"shot_0001","revision":1,"clip_uri":"phone://"+sequence_project+"/shot_0001/r1",
            "sha256":"a".repeat(64),"transition":"cut"},
            {"shot_id":"shot_0002","revision":1,"clip_uri":"phone://"+sequence_project+"/shot_0002/r1",
            "sha256":"b".repeat(64),"transition":"continuous"}]}
    var final_id=Bridge.Exchange.assembly_key(final_request)
    var final_queue=outgoing.path_join("PROJECT_ASSEMBLE_%s.json" % final_id)
    assert(bridge._write_bytes(final_queue,JSON.stringify(final_request).to_utf8_buffer()))
    var film_request=await self.request(bridge,fresh,fresh_token,"PULL",{})
    assert(film_request.get("type")=="QUEUED" and film_request.payload.type=="PROJECT_ASSEMBLE")
    assert(film_request.payload.clips.size()==2)
    assert((await self.request(bridge,fresh,fresh_token,"PULL",{})).type=="EMPTY")
    var film_receipt={"project_id":sequence_project,"assembly_id":final_id,
        "sha256":"c".repeat(64),"bytes":4096}
    assert((await self.request(bridge,fresh,fresh_token,"PROJECT_COMPLETE",film_receipt)).type=="RECEIVED")
    assert(not FileAccess.file_exists(final_queue))
    assert((await self.request(bridge,fresh,fresh_token,"PROJECT_COMPLETE",film_receipt)).type=="RECEIVED")
    print("DIRECTOR_AUTHENTICATED_TWO_SHOT_TO_ASSEMBLY_PASSED")
    bridge.stop()
    print("DIRECTOR_AUTHENTICATED_RECONNECT_AND_DURABLE_DELIVERY_PASSED")
    print("DIRECTOR_TCP_BRIDGE_INTEGRATION_PASSED")
    quit(0)
