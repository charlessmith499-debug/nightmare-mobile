extends SceneTree
# Real editor and scheduler on an authenticated loopback socket. Tiny rigs and
# color PNGs stand in for GPU-rendered mannequin guides; Kotlin returns
# non-inference MP4 fixtures. This does not certify Android NPU or codec output.
const Exchange=preload("res://shot_exchange.gd")
var editor: Node
var started=false
var edited=false
var deadline=0

func _initialize():
    call_deferred("_setup")

func _rig_fixture() -> PackedScene:
    var node=Node3D.new()
    var rig=Skeleton3D.new()
    node.add_child(rig)
    rig.owner=node
    rig.add_bone("Hips")
    var mesh=MeshInstance3D.new()
    mesh.mesh=BoxMesh.new()
    mesh.position.y=.8
    node.add_child(mesh)
    mesh.owner=node
    var packed=PackedScene.new()
    assert(packed.pack(node)==OK)
    node.free()
    return packed

func _png(color: Color) -> String:
    var image=Image.create_empty(256,256,false,Image.FORMAT_RGB8)
    image.fill(color)
    return editor._store_asset(image.save_png_to_buffer(),"png")

func _setup():
    editor=load("res://main.tscn").instantiate()
    var rig=_rig_fixture()
    editor.loaded_assets={"slim_man":rig,"slim_woman":rig}
    root.add_child(editor)
    await process_frame
    assert(editor.items.size()==3)
    var actor=editor.items[0]
    assert(editor._assign_actor_reference(actor.id,_png(Color.RED)))
    assert(editor._assign_actor_reference(editor.items[1].id,_png(Color.BLUE)))
    # Secondary identity views are authored assets, not just prompt text.
    actor.photo_views={"front":actor.reference,"face":_png(Color.GREEN)}
    # A scene object and background use independent image references, never
    # identity slots or the timed guide channel.
    editor.items[2].reference=_png(Color.YELLOW)
    editor.items[2].photo_views={"front":editor.items[2].reference,"left":_png(Color.ORANGE)}
    assert(editor.set_background(_png(Color.DARK_GRAY)))
    var a=editor.snapshot()
    var first=_png(Color.DARK_SLATE_GRAY)
    actor.node.position.x+=.4
    editor.render_camera.position.x+=.25
    var b=editor.snapshot()
    var midpoint=_png(Color.DARK_SEA_GREEN)
    actor.node.position.x+=.4
    var c=editor.snapshot()
    var second=_png(Color.DARK_BLUE)
    actor.node.position.x+=.4
    var d=editor.snapshot()
    var end=_png(Color.DARK_RED)
    var timeline=editor.timeline
    assert(timeline.append_shot(a,true)==0)
    assert(timeline.set_boundary(0,"start",a,first))
    assert(timeline.set_boundary(0,"end",c,second))
    assert(timeline.set_keyframe(0,27,b,midpoint,"Walk toward the chair"))
    timeline.shots[0].action="Approach the chair"
    timeline.shots[0].camera="Track left"
    assert(timeline.set_dialogue_lines(0,[{"actor_id":actor.id,"text":"Ready to begin."}]))
    assert(timeline.append_shot(c,false)==1)
    assert(timeline.set_boundary(1,"end",d,end))
    timeline.shots[1].action="Continue past the chair"
    timeline.shots[1].camera="Hold camera"
    assert(timeline.set_dialogue_lines(1,[{"actor_id":editor.items[1].id,"text":"Keep going."}]))
    timeline.summary="Two-shot calendar fixture"
    editor.shot_index=0
    editor._refresh_shots()
    assert(not editor._render_block_reason().is_empty())
    assert(editor.director_bridge.start("calendar-loopback-123",editor.EXCHANGE_INCOMING,editor.EXCHANGE_OUTGOING,"127.0.0.1",editor.EXCHANGE_PROCESSED)==OK)
    # Simulate only the Android group-owner callback; socket authentication
    # and phone settings still traverse the production protocol.
    editor.wifi_direct_ready=true
    deadline=Time.get_ticks_msec()+55000
    print("DIRECTOR_CALENDAR_READY")

func _process(_delta):
    if deadline==0:return false
    if Time.get_ticks_msec()>deadline:
        push_error("Calendar loopback timed out: "+str(editor.exchange_manifest))
        quit(1)
        return false
    if not started and editor._render_block_reason().is_empty():
        started=true
        editor._render_project()
        assert(editor.exchange_manifest.shots[0].status=="generating")
    if started and not edited and editor.exchange_manifest.shots[0].status=="generating":
        edited=true
        # Author shot two while the phone owns shot one. Its queued payload
        # must use the new text without altering shot one's immutable request.
        editor.timeline.shots[1].action="Revised: continue past the chair"
    if editor.exchange_manifest.get("assembly_status")=="completed":
        assert(editor.exchange_manifest.shots.size()==2)
        for record in editor.exchange_manifest.shots:
            assert(record.status=="approved" and FileAccess.get_sha256(record.clip_path)==record.clip_sha256)
        var saved=Exchange.load_manifest(editor._project_manifest_path())
        assert(saved.assembly_status=="completed" and saved.film_sha256==editor.exchange_manifest.film_sha256)
        print("DIRECTOR_CALENDAR_COMPLETE "+saved.film_sha256)
        quit()
    return false
