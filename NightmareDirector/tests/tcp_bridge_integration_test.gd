extends SceneTree
# Exercise the actual newline-delimited TCP bridge over loopback, without Wi-Fi hardware.
const Bridge=preload("res://director_tcp_bridge.gd")
func _initialize() -> void:
    call_deferred("_run")
func _run() -> void:
    var bridge=Bridge.new()
    var token="director-test-token-123456789"
    var incoming="user://bridge_test_in"
    var outgoing="user://bridge_test_out"
    assert(bridge.start(token,incoming,outgoing,"not-an-ip")==ERR_INVALID_PARAMETER)
    assert(not bridge.server.is_listening())
    assert(bridge.start(token,incoming,outgoing,"127.0.0.1")==OK)
    var client=StreamPeerTCP.new()
    assert(client.connect_to_host("127.0.0.1",Bridge.PORT)==OK)
    for i in range(100):
        client.poll()
        bridge.poll()
        if client.get_status()==StreamPeerTCP.STATUS_CONNECTED:break
        await process_frame
    assert(client.get_status()==StreamPeerTCP.STATUS_CONNECTED)
    client.put_data((JSON.stringify({"token":token,"type":"PULL"})+"\n").to_utf8_buffer())
    var response=""
    for i in range(120):
        client.poll()
        bridge.poll()
        if client.get_available_bytes()>0:
            response+=client.get_utf8_string(client.get_available_bytes())
            if response.contains("\n"):break
        await process_frame
    assert(response.contains("\"type\":\"EMPTY\""))
    client.put_data((JSON.stringify({"token":token,"type":"H3_SETTINGS","payload":{"width":640,"height":384,"frames":36,"fps":29.97}})+"\n").to_utf8_buffer())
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
    partial.put_data((JSON.stringify({"token":token,"type":"SHOT_COMPLETE"}) + "truncated").to_utf8_buffer())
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
    assert(bridge.buffer.is_empty())
    var in_dir=DirAccess.open(incoming)
    assert(in_dir!=null)
    for filename in in_dir.get_files():
        assert(not filename.begins_with("bridge_") or filename=="bridge_control_state.json")
    # The authenticated bridge must accept a fresh client after interrupted input.
    var recovered=StreamPeerTCP.new()
    assert(recovered.connect_to_host("127.0.0.1",Bridge.PORT)==OK)
    for i in range(100):
        recovered.poll()
        bridge.poll()
        if recovered.get_status()==StreamPeerTCP.STATUS_CONNECTED and bridge.peer!=null:break
        await process_frame
    recovered.put_data((JSON.stringify({"token":token,"type":"PULL"})+"\n").to_utf8_buffer())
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
    var completion={"type":"SHOT_COMPLETE","project_id":"checkpoint_project","shot_id":"checkpoint_shot","revision":2,"ending_frames":["end.png"]}
    var request={"token":token,"type":"SHOT_COMPLETE","result":completion,"images":[{"name":"end.png","base64":Marshalls.raw_to_base64(png)}]}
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
    assert(bridge.start(token,incoming,outgoing,"127.0.0.1")==OK)
    assert(FileAccess.file_exists(committed))
    assert(FileAccess.get_file_as_bytes(asset)==png)
    var restarted=StreamPeerTCP.new()
    assert(restarted.connect_to_host("127.0.0.1",Bridge.PORT)==OK)
    for i in range(100):
        restarted.poll()
        bridge.poll()
        if restarted.get_status()==StreamPeerTCP.STATUS_CONNECTED and bridge.peer!=null:break
        await process_frame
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
    restarted.disconnect_from_host()
    bridge.stop()
    assert(not bridge.server.is_listening())
    print("DIRECTOR_TCP_BRIDGE_INTEGRATION_PASSED")
    quit(0)
