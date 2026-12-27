extends SceneTree
# Started by the Kotlin bridge regression in an isolated user directory.
const Bridge=preload("res://director_tcp_bridge.gd")
const Exchange=preload("res://shot_exchange.gd")
const Timeline=preload("res://shot_timeline.gd")
const Media=preload("res://director_media_transfer.gd")
var bridge=Bridge.new()

func _initialize():
    var source="user://director_assets_v3/fixture.png"
    DirAccess.make_dir_recursive_absolute(ProjectSettings.globalize_path(source.get_base_dir()))
    var image=Image.create_from_data(256,256,false,Image.FORMAT_RGB8,Crypto.new().generate_random_bytes(256*256*3))
    assert(image.save_png(source)==OK)
    var outgoing="user://shot_exchange_queue/outgoing"
    var timeline=Timeline.new()
    var scene={"items":[]}
    assert(timeline.append_shot(scene)==0)
    assert(timeline.set_boundary(0,"start",scene,source))
    assert(timeline.set_boundary(0,"end",scene,source))
    assert(timeline.set_keyframe(0,27,scene,source,"Pause at the chair"))
    timeline.shots[0].camera="Track left"
    timeline.shots[0].action="Walk"
    timeline.summary="Loopback staging"
    var wire=timeline.wire_dict()
    var manifest=Exchange.new_manifest("p",wire)
    manifest.shots[0].revision=2
    manifest.schedule="running"
    var queued=Exchange.shot_ready(manifest,wire,0,{"characters":[]})
    queued.media_manifest=Media.stage(queued,outgoing.path_join("media"))
    assert(Media.valid_manifest(queued.media_manifest))
    var file=FileAccess.open(outgoing.path_join("shot.json"),FileAccess.WRITE)
    file.store_string(JSON.stringify(queued))
    file.close()
    assert(bridge.start("loopback-fixture-123","user://shot_exchange_queue/incoming",outgoing,"127.0.0.1")==OK)
    print("DIRECTOR_LOOPBACK_READY")

func _process(_elapsed):
    bridge.poll()
    return Time.get_ticks_msec()>45000
