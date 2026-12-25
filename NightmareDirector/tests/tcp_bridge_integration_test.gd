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
    bridge.stop()
    assert(not bridge.server.is_listening())
    print("DIRECTOR_TCP_BRIDGE_INTEGRATION_PASSED")
    quit(0)
