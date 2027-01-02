extends SceneTree
const Contact=preload("res://contact_pose.gd")
const PoseText=preload("res://pose_text_scope.gd")
const FacePose=preload("res://facial_pose.gd")
class PhotoNativeDouble extends RefCounted:
    signal photo_analysis_complete(ticket: String,result: String)
    var calls: Array=[]
    func analyse_director_photo(ticket: String,role: String,path: String) -> void:
        calls.append({"ticket":ticket,"role":role,"path":path})

func _native_pose(points: Dictionary) -> Dictionary:
    var joints=[]
    for key in points:
        joints.append({"type":key,"x":points[key].x,"y":points[key].y,"confidence":.95})
    return {"joints":joints}

func _initialize():
    call_deferred("_run")

func _bone(rig: Skeleton3D,name: String,parent: int,at: Vector3) -> int:
    rig.add_bone(name)
    var i=rig.get_bone_count()-1
    if parent>=0:rig.set_bone_parent(i,parent)
    rig.set_bone_rest(i,Transform3D(Basis.IDENTITY,at))
    rig.set_bone_pose_position(i,at)
    return i

func _fixture() -> PackedScene:
    var actor=Node3D.new()
    var rig=Skeleton3D.new()
    actor.add_child(rig)
    rig.owner=actor
    var hips=_bone(rig,"mixamorig_Hips",-1,Vector3(0,.95,0))
    for side in ["Left","Right"]:
        var sign_value=-1.0 if side=="Left" else 1.0
        var prefix="mixamorig_"+side
        var arm=_bone(rig,prefix+"Arm",hips,Vector3(sign_value*.2,.35,0))
        var fore=_bone(rig,prefix+"ForeArm",arm,Vector3(sign_value*.3,0,0))
        var hand=_bone(rig,prefix+"Hand",fore,Vector3(sign_value*.25,0,0))
        _bone(rig,prefix+"HandMiddle1",hand,Vector3(sign_value*.09,0,0))
        _bone(rig,prefix+"HandIndex1",hand,Vector3(sign_value*.09,.02,0))
        var leg=_bone(rig,prefix+"UpLeg",hips,Vector3(sign_value*.1,0,0))
        var knee=_bone(rig,prefix+"Leg",leg,Vector3(0,-.4,0))
        var foot=_bone(rig,prefix+"Foot",knee,Vector3(0,-.4,0))
        _bone(rig,prefix+"ToeBase",foot,Vector3(0,0,.1))
    var mesh=MeshInstance3D.new()
    mesh.mesh=BoxMesh.new()
    actor.add_child(mesh)
    mesh.owner=actor
    var scene=PackedScene.new()
    assert(scene.pack(actor)==OK)
    actor.free()
    return scene

func _foot_height(editor,item: Dictionary,side: String) -> float:
    var rig=editor._rig(item)
    var foot=rig.to_global(rig.get_bone_global_pose(Contact.bone(rig,side.capitalize()+"Foot")).origin)
    var toe=rig.to_global(rig.get_bone_global_pose(Contact.bone(rig,side.capitalize()+"ToeBase")).origin)
    return minf(foot.y,toe.y)

func _run():
    var face_before={"expression":"smile","strength":0.7,"jaw_open":0.0,"tongue_out":0.0}
    var angry=FacePose.instruction("Change her facial expression to angry",face_before)
    assert(angry.expression=="anger" and angry.strength==1.0)
    assert(angry.jaw_open==0.0 and angry.tongue_out==0.0)
    assert(FacePose.instruction("She spins while smiling",face_before).is_empty())
    assert(FacePose.instruction("Raise her right arm",face_before).is_empty())
    var mouth=FacePose.instruction("Open mouth",face_before)
    assert(mouth.expression=="smile" and mouth.strength==0.7 and mouth.jaw_open==1.0)
    assert(FacePose.instruction("Close mouth",mouth).jaw_open==0.0)
    assert(FacePose.instruction("Make her look surprised",face_before).expression=="surprise")
    var editor=load("res://main.tscn").instantiate()
    var fixture=_fixture()
    editor.loaded_assets={"slim_man":fixture,"slim_woman":fixture}
    root.add_child(editor)
    await process_frame
    var man=editor.items[0]
    var woman=editor.items[1]
    man.subject="Charles"
    woman.subject="Candy"
    assert(PoseText.selected("S1 raises left arm. S2 bends right knee.",editor._pose_actor_scope(),woman.id).text=="S2 bends right knee")
    assert(PoseText.selected("S1 and S2 raise both arms.",editor._pose_actor_scope(),woman.id).text.is_empty())
    assert(PoseText.selected("S99 raises right arm",editor._pose_actor_scope(),woman.id).text.is_empty())
    assert(PoseText.selected("Do not raise left arm",editor._pose_actor_scope(),woman.id).text.is_empty())
    assert(PoseText.selected("Candy raises left arm. Charles raises right arm.",editor._pose_actor_scope(),woman.id).text=="Candy raises left arm")
    # Nonidentity local rest rotations must not be removed twice when
    # converting a skeleton-space limb aim to a parent-local bone pose.
    var test_rig=Skeleton3D.new()
    editor.add_child(test_rig)
    test_rig.add_bone("Parent")
    test_rig.set_bone_rest(0,Transform3D(Basis(Vector3.UP,.7),Vector3.ZERO))
    test_rig.add_bone("Child")
    test_rig.set_bone_parent(1,0)
    test_rig.set_bone_rest(1,Transform3D(Basis(Vector3.RIGHT,.3),Vector3(0,0,1)))
    test_rig.reset_bone_poses()
    editor._aim_segment(test_rig,"Parent","Child",Vector3.UP)
    var actual=(test_rig.get_bone_global_pose(1).origin-test_rig.get_bone_global_pose(0).origin).normalized()
    assert(actual.dot(Vector3.UP)>.999)
    test_rig.queue_free()
    # The actual editor route must change only the selected actor's face,
    # preserving both skeletons, transforms, appearance and the other actor.
    var man_face_before=man.get("face",{}).duplicate(true)
    var man_pose_before=editor._bone_snapshot(man)
    var woman_pose_before=editor._bone_snapshot(woman)
    var woman_transform_before=woman.node.global_transform
    woman.reference="character-reference.png"
    woman.wardrobe={"top":"white hoodie","bottom":"blue jeans"}
    editor._apply_pose_instruction(woman,"Candy changes her facial expression to angry")
    assert(woman.get("face",{}).get("expression","")=="anger")
    assert(woman.reference=="character-reference.png")
    assert(woman.wardrobe=={"top":"white hoodie","bottom":"blue jeans"})
    assert(editor._bone_snapshot(woman)==woman_pose_before)
    assert(woman.node.global_transform==woman_transform_before)
    assert(editor._bone_snapshot(man)==man_pose_before and man.get("face",{})==man_face_before)
    editor._apply_pose_instruction(woman,"Candy opens her mouth")
    assert(woman.face.expression=="anger" and woman.face.jaw_open==1.0)
    assert(editor._bone_snapshot(woman)==woman_pose_before)
    # A lower-joint straighten instruction must restore only that knee,
    # not reset the upper leg, other joints, actor identity or facial pose.
    var right_knee=Contact.bone(editor._rig(woman),"RightLeg")
    var left_knee=Contact.bone(editor._rig(woman),"LeftLeg")
    var skeleton=editor._rig(woman)
    editor._apply_pose_instruction(woman,"Candy bends her right knee to 90 degrees")
    var knee_bent=skeleton.get_bone_pose_rotation(right_knee)
    var left_unchanged=skeleton.get_bone_pose_rotation(left_knee)
    var other_pose=editor._bone_snapshot(man)
    editor._apply_pose_instruction(woman,"Candy straightens her right knee")
    assert(skeleton.get_bone_pose_rotation(right_knee)!=knee_bent)
    assert(skeleton.get_bone_pose_rotation(left_knee)==left_unchanged)
    assert(editor._bone_snapshot(man)==other_pose)
    assert(woman.face.expression=="anger" and woman.face.jaw_open==1.0)
    assert(woman.reference=="character-reference.png" and woman.wardrobe.top=="white hoodie")
    # Distinct clauses apply in order, with independent angles and actor
    # scoping; a facial clause must not reset the two knee rotations.
    editor._apply_pose_instruction(woman,"Candy bends left knee to 35 degrees; Candy bends right knee to 100 degrees; Candy smiles")
    var left_expected=Quaternion(Vector3.RIGHT,deg_to_rad(35.0))*skeleton.get_bone_rest(left_knee).basis.get_rotation_quaternion()
    var right_expected=Quaternion(Vector3.RIGHT,deg_to_rad(100.0))*skeleton.get_bone_rest(right_knee).basis.get_rotation_quaternion()
    assert(skeleton.get_bone_pose_rotation(left_knee).is_equal_approx(left_expected))
    assert(skeleton.get_bone_pose_rotation(right_knee).is_equal_approx(right_expected))
    assert(woman.face.expression=="smile")
    assert(editor._bone_snapshot(man)==other_pose)
    editor._apply_pose_instruction(woman,"S1 bends left knee to 90 degrees; S2 straightens right knee")
    assert(skeleton.get_bone_pose_rotation(left_knee).is_equal_approx(left_expected))
    assert(skeleton.get_bone_pose_rotation(right_knee).is_equal_approx(skeleton.get_bone_rest(right_knee).basis.get_rotation_quaternion()))
    assert(editor._bone_snapshot(man)==other_pose)
    # Locked joints must survive compound commands while unlocked joints
    # still receive their own requested numeric angles.
    var locked_right_name=skeleton.get_bone_name(right_knee)
    var right_locked_rotation=skeleton.get_bone_pose_rotation(right_knee)
    woman.locked_joints={locked_right_name:true}
    editor._apply_pose_instruction(woman,"Candy bends right knee to 110 degrees; Candy bends left knee to 55 degrees")
    assert(skeleton.get_bone_pose_rotation(right_knee).is_equal_approx(right_locked_rotation))
    var left_55=Quaternion(Vector3.RIGHT,deg_to_rad(55.0))*skeleton.get_bone_rest(left_knee).basis.get_rotation_quaternion()
    assert(skeleton.get_bone_pose_rotation(left_knee).is_equal_approx(left_55))
    assert(editor._bone_snapshot(man)==other_pose)
    woman.erase("locked_joints")
    woman.erase("reference")
    woman.erase("wardrobe")
    var man_before=editor._bone_snapshot(man)
    var woman_before=editor._bone_snapshot(woman)
    editor._select(woman.id)
    editor._apply_pose_instruction(woman,"S1 raises right arm")
    assert(editor._bone_snapshot(woman)==woman_before)
    editor._apply_pose_instruction(woman,"S1 raises right arm. S2 raises left arm.")
    assert(editor._bone_snapshot(man)==man_before)
    assert(editor._bone_snapshot(woman)!=woman_before)
    # Real editor path: compound instructions and collective instructions
    # must change both rigs rather than counting two attempted operations.
    var pair_before_man=editor._bone_snapshot(man)
    var pair_before_woman=editor._bone_snapshot(woman)
    assert(editor._apply_actor_pose_text("S1 bends left knee to 43 degrees while S2 bends right knee to 72 degrees",woman.id)==2)
    assert(editor._bone_snapshot(man)!=pair_before_man)
    assert(editor._bone_snapshot(woman)!=pair_before_woman)
    assert(editor._apply_actor_pose_text("S1 and S2 bend both elbows to 81 degrees",woman.id)==2)
    var second_before=woman.node.position
    var first_before=man.node.position
    assert(editor._apply_actor_pose_text("S1 walks left 0.3 m and S2 walks right 0.4 m",woman.id)==2)
    assert(man.node.position!=first_before and woman.node.position!=second_before)
    assert(editor._apply_actor_pose_text("He bends left knee to 28 degrees and she bends right knee to 39 degrees",woman.id)==2)
    # Preserve single-actor regression baselines for the following tests.
    man_before=editor._bone_snapshot(man)
    var arms_before=editor._bone_snapshot(woman)
    var previous=woman.node.global_transform
    var rig=editor._rig(woman)
    var knee=rig.get_bone_name(Contact.bone(rig,"RightLeg"))
    woman.locked_joints={knee:true}
    assert(not editor._pose_on_one_foot(woman,"left"))
    assert(editor._bone_snapshot(woman)==arms_before and woman.node.global_transform==previous)
    assert(not editor._ground_pose(woman,true))
    assert(editor._bone_snapshot(woman)==arms_before and woman.node.global_transform==previous)
    woman.erase("locked_joints")
    editor._apply_pose_instruction(woman,"Candy kneels down")
    for side in ["Left","Right"]:
        var knee_position=rig.to_global(rig.get_bone_global_pose(Contact.bone(rig,side+"Leg")).origin)
        var ankle=rig.to_global(rig.get_bone_global_pose(Contact.bone(rig,side+"Foot")).origin)
        assert(absf(knee_position.y-.055)<.003 and ankle.z<knee_position.z-.35)
    editor._apply_pose_instruction(woman,"Candy stands up")
    assert(absf(_foot_height(editor,woman,"left")-.025)<.002)
    assert(editor._bone_snapshot(man)==man_before)
    # Exercise the separate paste dialog without requiring a timeline shot.
    editor._paste_pose_instruction()
    var dialog: ConfirmationDialog
    for candidate in editor.find_children("*","ConfirmationDialog",true,false):
        if candidate.title.begins_with("Pose instruction"):dialog=candidate
    assert(dialog!=null)
    dialog.find_child("DirectPoseInstruction",true,false).text="The woman stands on one foot"
    dialog.confirmed.emit()
    await process_frame
    assert(absf(_foot_height(editor,woman,"left")-.025)<.002)
    assert(_foot_height(editor,woman,"right")>.075)
    assert(editor._bone_snapshot(man)==man_before)
    assert(editor._pose_on_one_foot(woman,"right"))
    assert(absf(_foot_height(editor,woman,"right")-.025)<.002)
    assert(_foot_height(editor,woman,"left")>.075)
    var bed=editor.add_prop("Bed")
    # Furniture commands must target the named actor, not whoever happens
    # to be selected in the editor when a shot prompt is interpreted.
    editor._select(man.id)
    editor._apply_pose_instruction(woman,"Candy lies on bed")
    assert(editor._find(woman.id).get("support",{}).get("id","")==bed)
    assert(editor._find(man.id).get("support",{}).is_empty())
    assert(editor.pose_on_support(woman.id,bed))
    assert(not editor._pose_on_one_foot(woman,"left"))
    assert(not editor._ground_pose(woman,true))
    assert(editor._find(woman.id).support.id==bed)
    # Exercise the actual importer with two fixture rigs and an opening
    # image: it is never assigned to an identity or baked into a shot guide.
    var guide=Image.create_empty(72,48,false,Image.FORMAT_RGB8)
    guide.fill(Color.BLUE)
    var blue_bytes=guide.save_png_to_buffer()
    var workflow={"format":2,"nodes":[
        {"id":"prompt","type":"core.prompt","params":{"prompt":"subject_definitions:\nS1: adult man.\nS2: adult woman.\ndetailed_description:\n[Shot 1] S1 raises left arm while S2 bends right knee."},"inputs":{}},
        {"id":"opening","type":"core.image","params":{"uri":"phone.png"},"inputs":{}},
        {"id":"sample","type":"h3.sample","params":{"width":"640","height":"384","seconds":"2.3","parts":"1","seed":"99"},"inputs":{"prompt":"prompt:prompt","image":"opening:image","reference":"opening:image"}}
    ]}
    editor._open_phone_workflow({"name":"Optional source guide","graph":workflow,"images":[{"node":"opening","base64":Marshalls.raw_to_base64(blue_bytes)}]})
    print("WORKFLOW TEST: ",editor.items.size()," / ",editor.timeline.shots.size()," ",editor.status.text)
    assert(editor.items.size()==2 and editor.timeline.shots.size()==1)
    editor.shot_index=0
    editor._refresh_shots()
    editor.action_field.text="S1 bends left knee to 53 degrees while S2 bends right knee to 62 degrees"
    var actual_first=editor._bone_snapshot(editor._find("actor_s1"))
    var actual_second=editor._bone_snapshot(editor._find("actor_s2"))
    editor._pose_from_shot_text()
    assert(editor._bone_snapshot(editor._find("actor_s1"))!=actual_first)
    assert(editor._bone_snapshot(editor._find("actor_s2"))!=actual_second)
    # Reference retargeting changes actual selected rig, not the other actor.
    var reference_actor=editor._find("actor_s1")
    var reference_before=editor._bone_snapshot(reference_actor)
    var other_before=editor._bone_snapshot(editor._find("actor_s2"))
    var landmarks={11:Vector2(.4,.3),13:Vector2(.25,.3),15:Vector2(.15,.2),23:Vector2(.4,.55),25:Vector2(.35,.7),27:Vector2(.45,.85)}
    assert(editor._retarget_reference_pose(reference_actor,landmarks))
    assert(editor._bone_snapshot(reference_actor)!=reference_before)
    assert(editor._bone_snapshot(editor._find("actor_s2"))==other_before)
    assert(reference_actor.reference.is_empty())
    assert(editor._reference_pose_matches("raises left arm",landmarks))
    assert(not editor._reference_pose_matches("raises right arm",landmarks))
    assert(not editor._reference_pose_matches("raises both arms",landmarks))
    assert(not editor._reference_pose_matches("lies on bed",landmarks))
    var seated={11:Vector2(.2,.2),12:Vector2(.3,.2),23:Vector2(.2,.4),24:Vector2(.3,.4),25:Vector2(.4,.4),26:Vector2(.5,.4),27:Vector2(.4,.6),28:Vector2(.5,.6)}
    assert(editor._reference_pose_matches("sitting",seated))
    assert(not editor._reference_pose_matches("kneeling",seated))
    assert(not editor._reference_pose_matches("standing",seated))
    var kneeling=seated.duplicate()
    kneeling[25]=Vector2(.2,.6)
    kneeling[26]=Vector2(.3,.6)
    kneeling[27]=Vector2(.4,.6)
    kneeling[28]=Vector2(.5,.6)
    assert(editor._reference_pose_matches("kneeling",kneeling))
    assert(not editor._reference_pose_matches("sitting",kneeling))
    kneeling.erase(28)
    assert(not editor._reference_pose_matches("kneeling",kneeling))
    var reference_cast=[{"id":"actor_s1","code":"S1","subject":"man","label":"Man"},{"id":"actor_s2","code":"S2","subject":"woman","label":"Woman"}]
    var reference_shots=[{"action":"At the start, S1 raises right arm.","transition":"cut"},{"action":"At the end, S2 raises left arm.","transition":"continuous"}]
    var calendar_matches=editor._reference_calendar_matches(reference_shots,reference_cast,[landmarks])
    assert(calendar_matches.size()==1)
    assert(calendar_matches[0]=={"actor":"actor_s2","pose":0,"ending":true,"shot":1})
    print("DIRECTOR_REFERENCE_CALENDAR_MATCH_PASSED")
    print("DIRECTOR_REFERENCE_TEXT_MATCH_PASSED")
    var flat_pose=editor._bone_snapshot(reference_actor)
    var depth_landmarks=landmarks.duplicate()
    depth_landmarks["depth_11"]=0.0
    depth_landmarks["depth_13"]=0.15
    depth_landmarks["depth_15"]=0.25
    assert(editor._retarget_reference_pose(reference_actor,depth_landmarks))
    assert(editor._bone_snapshot(reference_actor)!=flat_pose)
    assert(editor._bone_snapshot(editor._find("actor_s2"))==other_before)
    print("DIRECTOR_REFERENCE_DEPTH_RETARGET_PASSED")
    print("DIRECTOR_REFERENCE_RIG_RETARGET_PASSED")

    editor._commit_fields()
    assert(editor._find("actor_s1").reference.is_empty() and editor._find("actor_s2").reference.is_empty())
    assert(not editor.imported_pose_overlay.visible and editor.imported_pose_node.is_empty())
    assert(not editor.render_viewport.is_ancestor_of(editor.imported_pose_overlay))
    var saved_start=editor.snapshot()
    var saved_shots=editor.timeline.shots.duplicate(true)
    guide.fill(Color.RED)
    var new_path=editor._store_asset(guide.save_png_to_buffer(),"png")
    assert(editor._replace_workflow_photo("opening",new_path))
    assert(editor.snapshot()==saved_start and editor.timeline.shots==saved_shots)
    editor._workflow_photos_menu()
    var photos_dialog: ConfirmationDialog
    for candidate in editor.find_children("*","ConfirmationDialog",true,false):
        if candidate.title=="Workflow photos":photos_dialog=candidate
    assert(photos_dialog!=null)
    photos_dialog.confirmed.emit()
    await process_frame
    assert(editor._remove_workflow_photo("opening"))
    assert(not editor.imported_pose_overlay.visible and editor.timeline.source_workflow.photos.is_empty())
    assert(editor.snapshot()==saved_start and editor.timeline.shots==saved_shots)
    var recovered=editor._read_saved_project(editor._project_save_path())
    assert(not recovered.is_empty() and recovered.timeline.source_workflow.photos.is_empty())
    assert(editor._assign_actor_reference("actor_s2",new_path))
    assert(editor._find("actor_s1").reference.is_empty() and editor._find("actor_s2").reference==new_path)
    # Opening photo registration uses spatial evidence, independent of
    # native detection ordering and unrelated identity/saved appearance.
    var left_pose={11:Vector2(.21,.23),12:Vector2(.29,.23),13:Vector2(.17,.30),14:Vector2(.31,.32),15:Vector2(.15,.16),16:Vector2(.33,.43),23:Vector2(.22,.46),24:Vector2(.28,.46),25:Vector2(.22,.65),26:Vector2(.28,.65),27:Vector2(.22,.82),28:Vector2(.28,.82)}
    var right_pose={}
    for joint in left_pose:right_pose[joint]=left_pose[joint]+Vector2(.47,0)
    right_pose[15]=Vector2(.67,.43)
    right_pose[16]=Vector2(.81,.15)
    var third={}
    for joint in left_pose:third[joint]=left_pose[joint]+Vector2(.23,0)
    var ranked_cast=[{"id":"left","label":"left","subject":"S1"},{"id":"mid","label":"2nd from left","subject":"S2"},{"id":"right","label":"right","subject":"S3"}]
    assert(editor._opening_subject_assignments(ranked_cast,[right_pose,left_pose,third])==[{"actor":"left","pose":1},{"actor":"mid","pose":2},{"actor":"right","pose":0}])
    assert(editor._opening_subject_assignments([{"id":"a"},{"id":"b"}],[left_pose,right_pose]).is_empty())
    var ranked=[{"id":"actor_s1","label":"left"},{"id":"actor_s2","label":"right"}]
    var assignments=editor._opening_subject_assignments(ranked,[right_pose,left_pose])
    var camera_before=editor.render_camera.global_position
    assert(editor._register_opening_composition(assignments,[right_pose,left_pose],{"width":1000,"height":1000}))
    assert(editor._find("actor_s1").node.global_position.x<editor._find("actor_s2").node.global_position.x)
    assert(editor.render_camera.global_position!=camera_before)
    assert(editor._find("actor_s1").reference.is_empty() and editor._find("actor_s2").reference==new_path)
    var opening=editor.snapshot()
    editor.timeline.shots.clear()
    assert(editor.timeline.append_shot(opening)==0)
    assert(editor.timeline.append_shot(opening)==1)
    assert(editor.timeline.append_shot(opening)==2)
    editor.timeline.shots[0].action="At the end, S1 raises left arm."
    editor.timeline.shots[1].action="At the end, S2 raises right arm."
    editor.timeline.shots[2].action="At the end, S1 raises right arm."
    editor.shot_index=0
    editor._refresh_shots()
    var changed=editor._apply_reference_library([left_pose,right_pose])
    assert(changed>0)
    for i in range(1,editor.timeline.shots.size()):
        assert(editor.timeline.shots[i].start==editor.timeline.shots[i-1].end)
    assert(editor.timeline.shots[1].end.items[1].reference==new_path)
    assert(editor.timeline.shots[2].end.items[0].reference.is_empty())
    # Library analysis never overwrites a manually captured boundary.
    editor.timeline.shots[2].end_authored=true
    var manual=editor.timeline.shots[2].duplicate(true)
    editor._apply_reference_library([right_pose,left_pose])
    assert(editor.timeline.shots[2]==manual)
    # Drive the same asynchronous native callback used on Android, with
    # multiple independent pose sheets and a manual edit during analysis.
    var native=PhotoNativeDouble.new()
    editor.wifi_direct=native
    guide.fill(Color.GREEN)
    var sheet_a=editor._store_asset(guide.save_png_to_buffer(),"png")
    guide.fill(Color.ORANGE)
    var sheet_b=editor._store_asset(guide.save_png_to_buffer(),"png")
    editor.timeline.source_workflow.graph.nodes.append({"id":"sheet_a","type":"core.image","params":{"uri":"a.png"},"inputs":{}})
    editor.timeline.source_workflow.graph.nodes.append({"id":"sheet_b","type":"core.image","params":{"uri":"b.png"},"inputs":{}})
    editor.timeline.source_workflow.photos=[{"node":"opening","asset":new_path},{"node":"sheet_a","asset":sheet_a},{"node":"sheet_b","asset":sheet_b}]
    var queue=editor._workflow_reference_inputs(editor.timeline.source_workflow.photos,{"opening":["image"],"sheet_a":["reference_pose"],"sheet_b":["reference_pose"]})
    assert(queue.size()==3 and queue[0].role=="opening_scene" and queue[1].role=="pose_reference")
    editor._start_workflow_reference_job(queue)
    assert(native.calls.size()==1)
    editor._find("actor_s1").node.position.x+=.123
    var edited=editor.snapshot()
    editor._photo_analysis_complete(native.calls[-1].ticket,JSON.stringify({"width":1000,"height":1000,"pose_candidates":[_native_pose(left_pose),_native_pose(right_pose)]}))
    assert(native.calls.size()==2)
    editor._photo_analysis_complete(native.calls[-1].ticket,JSON.stringify({"width":1000,"height":1000,"pose_candidates":[_native_pose(left_pose)]}))
    assert(native.calls.size()==3)
    editor._photo_analysis_complete(native.calls[-1].ticket,JSON.stringify({"width":1000,"height":1000,"pose_candidates":[_native_pose(right_pose)]}))
    assert(editor.photo_analysis_job.is_empty() and editor.snapshot()==edited)
    assert(editor.timeline.source_workflow.pose_library.size()==2 and editor.timeline.source_workflow.has("opening_scene_detection"))
    assert(editor.timeline.source_workflow.opening_scene_node=="opening")
    assert(editor.timeline.source_workflow.pose_library[0].node=="sheet_a" and not editor.timeline.source_workflow.pose_library[0].has("path"))
    var recovered_library=editor._read_saved_project(editor._project_save_path())
    assert(recovered_library.timeline.source_workflow.pose_library.size()==2)
    assert(editor._remove_workflow_photo("sheet_a"))
    assert(editor.timeline.source_workflow.pose_library.size()==1 and editor.timeline.source_workflow.pose_library[0].node=="sheet_b")
    assert(editor.snapshot()==edited)
    editor.wifi_direct=null
    print("DIRECTOR_MULTI_SHEET_NATIVE_CALLBACK_AND_MANUAL_EDIT_PASSED")
    print("DIRECTOR_OPENING_COMPOSITION_AND_REUSABLE_LIBRARY_PASSED")
    print("DIRECTOR_OPTIONAL_WORKFLOW_PHOTO_REGRESSIONS_PASSED")
    print("DIRECTOR_POSE_INSTRUCTION_REGRESSIONS_PASSED")
    quit(0)
