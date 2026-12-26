extends SceneTree
const FacePose=preload("res://facial_pose.gd")
const Timeline=preload("res://shot_timeline.gd")
const Exchange=preload("res://shot_exchange.gd")
const Bundle=preload("res://project_bundle.gd")
var failures=0

func check(condition: bool,message: String) -> void:
    if not condition:
        failures+=1
        push_error(message)

func _initialize():
    call_deferred("_run")

func _run():
    var pose={"expression":"smile","strength":0.7,"jaw_open":0.3,"tongue_out":0.2}
    var names=["blendShape1.mouthSmile_L","mouthSmileRight","jawOpen","tongueOut","bodyHeight","browDownLeft"]
    var weights=FacePose.weights(names,pose)
    check(weights[0]==0.7 and weights[1]==0.7 and weights[2]==0.3 and weights[3]==0.2,"Independent expression/jaw/tongue morph values")
    check(not weights.has(4) and weights[5]==0.0,"Unrelated morphs untouched; previous expression cleared")
    var native=FacePose.weights(["smile","mouthSmileLeft","mouthSmileRight"],pose)
    check(native[0]==0.7 and native[1]==0.0 and native[2]==0.0,"Prefer a native full-expression morph over duplicating component deformation")
    check(FacePose.weights(["noseSneerLeft"],{"expression":"anger","strength":0.5,"jaw_open":0.0,"tongue_out":0.0})[0]==0.5,"Anger component")
    check(FacePose.weights(["eyeWideLeft"],{"expression":"fear","strength":0.4,"jaw_open":0.0,"tongue_out":0.0})[0]==0.4,"Fear component")
    check(FacePose.weights(["browInnerUp"],{"expression":"surprise","strength":0.6,"jaw_open":0.0,"tongue_out":0.0})[0]==0.6,"Surprise component")
    var malformed=pose.duplicate(true)
    for invalid in [-1,1.1,"0.1",NAN,INF]:
        malformed.jaw_open=invalid
        check(not FacePose.valid(malformed),"Reject malformed jaw values")
    check(not FacePose.valid({"expression":"smile"}),"Reject missing face fields")
    var actor=Node3D.new()
    root.add_child(actor)
    var mesh=ArrayMesh.new()
    for n in names:mesh.add_blend_shape(n)
    var base=[]
    base.resize(Mesh.ARRAY_MAX)
    base[Mesh.ARRAY_VERTEX]=PackedVector3Array([Vector3.ZERO,Vector3.RIGHT,Vector3.UP])
    var morphs: Array[Array]=[]
    for n in names:
        var vertices=[]
        vertices.resize(Mesh.ARRAY_MAX)
        vertices[Mesh.ARRAY_VERTEX]=PackedVector3Array([Vector3.ZERO,Vector3.RIGHT,Vector3.UP])
        morphs.append(vertices)
    mesh.add_surface_from_arrays(Mesh.PRIMITIVE_TRIANGLES,base,morphs)
    var instance=MeshInstance3D.new()
    instance.mesh=mesh
    actor.add_child(instance)
    instance.set_blend_shape_value(4,0.48)
    instance.set_blend_shape_value(2,0.12)
    var captured=FacePose.capture_managed(actor)
    check(FacePose.capabilities(actor).has("jaw") and FacePose.capabilities(actor).has("tongue"),"Actual recognized mesh channel discovery")
    check(FacePose.apply(actor,pose)==5,"Apply only managed shape channels to a real ArrayMesh")
    check(is_equal_approx(instance.get_blend_shape_value(2),0.3) and is_equal_approx(instance.get_blend_shape_value(3),0.2),"Actual MeshInstance3D receives jaw and tongue morphs")
    check(is_equal_approx(instance.get_blend_shape_value(4),0.48),"Unrelated real mesh morph preserved")
    FacePose.restore_managed(captured)
    check(is_equal_approx(instance.get_blend_shape_value(2),0.12),"Cancelled preview restores original authored morph weights")
    FacePose.apply(actor,{})
    check(is_zero_approx(instance.get_blend_shape_value(0)) and is_zero_approx(instance.get_blend_shape_value(2)) and is_zero_approx(instance.get_blend_shape_value(3)),"Neutral resets managed morphs")
    check(is_equal_approx(instance.get_blend_shape_value(4),0.48),"Neutral leaves identity shape unchanged")
    actor.queue_free()
    var unrigged=Node3D.new()
    check(FacePose.capabilities(unrigged).is_empty() and FacePose.apply(unrigged,pose)==0,"Unrigged actors never report visible facial movement")
    unrigged.free()
    var a={"kind":"actor","id":"a","subject":"Alex","reference":"","asset":"","bones":{"Arm":[0,0,0,1,0,0,0]},"locked_joints":{"Arm":true}}
    var b={"kind":"actor","id":"b","subject":"Alex","reference":"","asset":""}
    var scene={"items":[a,b],"background":"","camera":{"position":[1,2,3]}}
    var middle=scene.duplicate(true)
    middle.items[1].face=pose
    var t=Timeline.new()
    check(t.append_shot(scene,true)==0,"Append neutral shot")
    t.shots[0].action="Walk and turn"
    t.shots[0].camera="Wide"
    t.shots[0].dialogue="Existing dialogue"
    check(t.set_keyframe(0,27,middle,"","Turn"),"Save actor-specific face in interior pose")
    var notes=t.face_notes_for_shot(0)
    check(notes.contains("Opening pose: S2 (Alex) — neutral expression") and notes.contains("Director guide frame 27 of 55: S2 (Alex) — smile expression at 70% intensity") and notes.contains("Ending pose: S2 (Alex) — neutral expression"),"H3 receives timed changes and explicit neutral reset for correct actor ID")
    check(not notes.contains("S1 (Alex)"),"Identically named other actor is not modified")
    check(notes.contains("jaw open 30%") and notes.contains("tongue extended 20%"),"Jaw and tongue intent transmitted")
    var editable=t.to_dict()
    check(editable.shots[0].action=="Walk and turn","Editable action preserved")
    var wire=t.wire_dict()
    check(wire.shots[0].action.contains("Facial movement, in order:") and wire.shots[0].action_legacy=="Walk and turn","Wire action compiles facial notes")
    check(wire.shots[0].start==editable.shots[0].start and wire.shots[0].end==editable.shots[0].end and wire.shots[0].keyframes==editable.shots[0].keyframes and wire.shots[0].camera=="Wide" and wire.shots[0].dialogue=="Existing dialogue","Facial intent preserves camera, bones, dialogue and other actor")
    var restored=Timeline.new()
    check(restored.from_dict(JSON.parse_string(JSON.stringify(wire))),"Wire timeline reopens")
    check(restored.action_for_shot(0)==t.action_for_shot(0) and restored.shots[0].action=="Walk and turn","No duplicate face notes on export/reopen")
    var bad=editable.duplicate(true)
    bad.shots[0].keyframes[0].scene.items[1].face.jaw_open=2
    check(not restored.from_dict(bad) and restored.shots[0].action=="Walk and turn","Malformed loaded face rejected atomically")
    check(t.compile_prompt().contains(notes),"Full H3 master prompt preserves timed facial instructions")
    var request=Exchange.shot_ready(Exchange.new_manifest("face_test",wire),wire,0,{})
    check(request.shot.action==wire.shots[0].action,"Live shot exchange receives compiled facial intent")
    var path="user://face_test_"+Crypto.new().generate_random_bytes(8).hex_encode()
    check(DirAccess.make_dir_recursive_absolute(ProjectSettings.globalize_path(path))==OK,"Create ZIP fixture")
    var guide=path.path_join("guide.png")
    check(Image.create_empty(2,2,false,Image.FORMAT_RGB8).save_png(guide)==OK,"Write guide fixture")
    t.shots[0].start_guide=guide
    t.shots[0].end_guide=guide
    t.shots[0].keyframes[0].guide=guide
    var zip_path=path.path_join("face.zip")
    check(Bundle.write(zip_path,t,scene,"").begins_with("Director project exported"),"Export facial intent ZIP")
    var zip=ZIPReader.new()
    if zip.open(zip_path)==OK:
        var exported=JSON.parse_string(zip.read_file("Workflow/timeline.json").get_string_from_utf8())
        check(exported.shots[0].action.contains("tongue extended 20%"),"ZIP timeline carries facial text to Kotlin importer")
        check(zip.read_file("Workflow/prompt.txt").get_string_from_utf8().contains(notes),"ZIP master prompt carries facial text")
        zip.close()
    else:check(false,"Facial ZIP opens")
    var legacy=Timeline.new()
    legacy.append_shot(scene,true)
    legacy.shots[0].action="Unchanged legacy action"
    check(legacy.wire_dict()==legacy.to_dict(),"Neutral legacy wire representation unchanged")
    print("Director facial pose regressions: ","PASS" if failures==0 else "FAIL (%d)" % failures)
    quit(0 if failures==0 else 1)
