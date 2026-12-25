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
    recovered.disconnect_from_host()
    bridge.stop()
    assert(not bridge.server.is_listening())
    print("DIRECTOR_TCP_BRIDGE_INTEGRATION_PASSED")
    quit(0)
