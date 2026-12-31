extends SceneTree
const Contact=preload("res://contact_pose.gd")
const Timeline=preload("res://shot_timeline.gd")
const Exchange=preload("res://shot_exchange.gd")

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
        _bone(rig,prefix+"HandIndex2",hand,Vector3(sign_value*.12,.02,0))
        _bone(rig,prefix+"HandMiddle2",hand,Vector3(sign_value*.12,0,0))
    var mesh=MeshInstance3D.new()
    mesh.mesh=BoxMesh.new()
    actor.add_child(mesh)
    mesh.owner=actor
    var scene=PackedScene.new()
    assert(scene.pack(actor)==OK)
    actor.free()
    return scene

func _check_support(editor,id: String) -> void:
    var actor=editor._find(id)
    var prop=editor._find(actor.support.id)
    var rig=editor._rig(actor)
    assert(prop.node.to_global(Contact.point(actor.support.anchor)).distance_to(rig.to_global(rig.get_bone_global_pose(Contact.pelvis(rig)).origin))<0.001)

func _check_grip(editor,id: String) -> void:
    var prop=editor._find(id)
    var marker=Contact.hand_marker(editor._rig(editor._find(prop.grip.actor_id)),prop.grip.hand)
    assert(marker.palm)
    assert(prop.node.to_global(Contact.point(prop.grip.anchor)).distance_to(marker.transform.origin)<0.001)

func _custom_furniture() -> String:
    var node=Node3D.new()
    node.name="ImportedFurnitureFixture"
    var platform=MeshInstance3D.new()
    platform.name="Platform"
    var mesh=BoxMesh.new()
    mesh.size=Vector3(1.2,.30,2.0)
    platform.mesh=mesh
    node.add_child(platform)
    platform.owner=node
    platform.position.y=.40
    var doc=GLTFDocument.new()
    var state=GLTFState.new()
    assert(doc.append_from_scene(node,state)==OK)
    var path="user://director_contact_fixture.glb"
    assert(doc.write_to_filesystem(state,ProjectSettings.globalize_path(path))==OK)
    node.free()
    return path

func _test_custom_support(editor,actor_id: String,other_id: String) -> void:
    var path=_custom_furniture()
    var id: String=editor.add_prop("Custom",Vector3(1,0,2),"","Imported platform",path)
    assert(not id.is_empty())
    assert(not editor.pose_on_support(actor_id,id))
    var q=Quaternion(Vector3.UP,PI/3)
    var marker={"mode":"lying","surface":[.12,.55,-.2],"rotation":[q.x,q.y,q.z,q.w],"clearance":.13}
    var invalid=marker.duplicate(true)
    invalid.surface=[50,50,50]
    assert(not editor.set_support_marker(id,invalid))
    invalid=marker.duplicate(true)
    invalid.rotation=[0,0,0,0]
    assert(not editor.set_support_marker(id,invalid))
    # Bounds contain both markers, but neither defines an actual matching surface.
    invalid=marker.duplicate(true)
    invalid.surface=[.12,.40,-.2]
    assert(not editor.set_support_marker(id,invalid))
    invalid=marker.duplicate(true)
    var sideways=Quaternion(Vector3.RIGHT,PI/2)
    invalid.rotation=[sideways.x,sideways.y,sideways.z,sideways.w]
    assert(not editor.set_support_marker(id,invalid))
    # Exercise the editor's dialog rather than just a helper.
    editor._select(id)
    editor._edit_support_marker()
    var dialog: ConfirmationDialog
    for candidate in editor.find_children("*","ConfirmationDialog",true,false):
        if candidate.title=="Imported furniture support":dialog=candidate
    assert(dialog!=null)
    dialog.find_child("SupportMode",true,false).select(2)
    dialog.find_child("SupportX",true,false).value=.12
    dialog.find_child("SupportY",true,false).value=.55
    dialog.find_child("SupportZ",true,false).value=-.2
    dialog.find_child("SupportYaw",true,false).value=60
    dialog.find_child("SupportClearance",true,false).value=.13
    dialog.confirmed.emit()
    var prop=editor._find(id)
    assert(Contact.valid_support_marker(prop.support_marker))
    assert(Contact.marker_anchor(prop.support_marker).distance_to(Contact.marker_anchor(marker))<.001)
    assert(editor.support_marker_preview.visible)
    assert(editor.support_marker_preview.global_position.distance_to(prop.node.to_global(Contact.point(marker.surface)))<.001)
    editor._toggle_render_camera_preview()
    assert(not editor.support_marker_preview.visible)
    editor._toggle_render_camera_preview()
    assert(not editor.support_marker_preview.visible) # camera selection cleared the prop selection
    editor._select(id)
    assert(editor.support_marker_preview.visible)
    # A named pose instruction resolves the imported support marker rather
    # than choosing an unrelated built-in piece of furniture.
    editor._select(actor_id)
    editor._apply_pose_instruction(editor._find(actor_id),"lie on Imported platform")
    assert(editor._find(actor_id).support.id==id)
    # Actor follows the authored anchor and frame, not GLB center/height.
    assert(editor.pose_on_support(actor_id,id))
    _check_support(editor,actor_id)
    assert(editor._find(actor_id).support.mode=="lying")
    assert(Contact.point(editor._find(actor_id).support.anchor).distance_to(Contact.marker_anchor(marker))<.001)
    var want=prop.node.global_basis.orthonormalized()*Basis(q)*Basis(Vector3.RIGHT,-PI/2)
    assert(editor._find(actor_id).node.global_basis.orthonormalized().is_equal_approx(want))
    assert(not editor.set_support_marker(id,{}))
    assert(not editor.attach_hand_grip(other_id,id,"left",[0,0,0]))
    editor.move_item(id,Vector3(-1,.2,1))
    editor._select(id)
    editor.rotation_boxes[1].value=35
    editor.scale_box.value=1.25
    _check_support(editor,actor_id)
    assert(editor.support_marker_preview.global_position.distance_to(prop.node.to_global(Contact.point(marker.surface)))<.001)
    var saved=editor.snapshot()
    var invalid_scene=saved.duplicate(true)
    for row in invalid_scene.items:
        if row.id==id:row.support_marker.mode="seated"
    assert(not Contact.valid_scene(invalid_scene))
    assert(not editor.restore_snapshot(invalid_scene))
    invalid_scene=saved.duplicate(true)
    for row in invalid_scene.items:
        if row.id==actor_id:row.support.anchor[0]+=0.30
    assert(not editor.restore_snapshot(invalid_scene))
    assert(editor.restore_snapshot(saved))
    _check_support(editor,actor_id)
    var timeline=Timeline.new()
    assert(timeline.append_shot(saved,true)==0)
    assert(timeline.wire_dict().shots[0].action.contains("lies on Imported platform"))
    var roundtrip=Timeline.new()
    assert(roundtrip.from_dict(JSON.parse_string(JSON.stringify(timeline.wire_dict()))))
    editor._select(actor_id)
    editor._release_support()
    marker.mode="seated"
    assert(editor.set_support_marker(id,marker))
    assert(editor.pose_on_support(actor_id,id))
    assert(editor._find(actor_id).support.mode=="seated")
    _check_support(editor,actor_id)
    editor._select(actor_id)
    editor._release_support()
    editor._select(id)
    editor.duplicate_selected()
    var copy=editor._find(editor.selected_id)
    assert(copy.id!=id and copy.support_marker==editor._find(id).support_marker)
    assert(editor.set_support_marker(copy.id,{}))
    assert(not copy.has("support_marker") and editor._find(id).has("support_marker"))
    editor.remove_selected()
    editor._select(id)
    assert(editor.set_support_marker(id,{}))
    assert(not editor.pose_on_support(actor_id,id))
    editor.remove_selected()
    DirAccess.remove_absolute(ProjectSettings.globalize_path(path))
    print("DIRECTOR_IMPORTED_SUPPORT_MARKER_REGRESSIONS_PASSED")

func _run():
    var editor=load("res://main.tscn").instantiate()
    var fixture=_fixture()
    editor.loaded_assets={"slim_man":fixture,"slim_woman":fixture}
    root.add_child(editor)
    await process_frame
    var actor_id: String=editor.items[0].id
    var other_id: String=editor.items[1].id
    await _test_custom_support(editor,actor_id,other_id)
    # Curling a real finger bone must be reversible and must not alter
    # the hand, spine or actor root pose.
    var finger_rig=editor._rig(editor._find(actor_id))
    var finger_index=Contact.bone(finger_rig,"RightHandIndex1")
    assert(finger_index>=0)
    var before_finger=finger_rig.get_bone_pose_rotation(finger_index)
    var before_hand=finger_rig.get_bone_pose_rotation(Contact.bone(finger_rig,"RightHand"))
    var saved_fingers=Contact.close_fingers(finger_rig,"right")
    assert(not saved_fingers.is_empty())
    assert(not finger_rig.get_bone_pose_rotation(finger_index).is_equal_approx(before_finger))
    Contact.restore_fingers(finger_rig,saved_fingers)
    assert(finger_rig.get_bone_pose_rotation(finger_index).is_equal_approx(before_finger))
    assert(finger_rig.get_bone_pose_rotation(Contact.bone(finger_rig,"RightHand")).is_equal_approx(before_hand))
    print("DIRECTOR_FINGER_CURL_RELEASE_PASSED")
    var rig=editor._rig(editor._find(actor_id))
    assert(Contact.bone(rig,"mixamorig:RightHand")==rig.find_bone("mixamorig_RightHand"))
    var bed: String=editor.add_prop("Bed",Vector3(1,0,1))
    var prop: String=editor.add_prop("Spatula",Vector3(0,0,2))
    var other: String=editor.add_prop("Ball",Vector3(0,0,3))
    assert(editor.pose_on_support(actor_id,bed))
    assert(editor._find(actor_id).support.locked)
    _check_support(editor,actor_id)
    var before=editor._find(actor_id).node.global_position
    editor.move_item(bed,Vector3(2,0,2))
    assert(not editor._find(actor_id).node.global_position.is_equal_approx(before))
    _check_support(editor,actor_id)
    editor._select(bed)
    editor.rotation_boxes[1].value=40
    editor.scale_box.value=1.25
    _check_support(editor,actor_id)
    assert(not editor.attach_hand_grip(actor_id,bed,"left",[0,0,0]))
    assert(not editor.attach_hand_grip(actor_id,prop,"right",[0,INF,0]))
    assert(not editor.attach_hand_grip(actor_id,prop,"right",[20,20,20]))
    assert(not editor.attach_hand_grip(actor_id,prop,"right",[0,.1,0],[0,0,0,0]))
    var tilt=Quaternion(Vector3.RIGHT,PI/4)
    assert(editor.attach_hand_grip(actor_id,prop,"right",[0,.1,0],[tilt.x,tilt.y,tilt.z,tilt.w]))
    var palm=Contact.hand_marker(editor._rig(editor._find(actor_id)),"right")
    assert(editor._find(prop).node.global_basis.orthonormalized().is_equal_approx(palm.transform.basis*Basis(tilt)))
    _check_grip(editor,prop)
    assert(not editor.attach_hand_grip(other_id,prop,"left",[0,.1,0]))
    assert(not editor.attach_hand_grip(actor_id,other,"right",[0,.15,0]))
    assert(editor.attach_hand_grip(actor_id,other,"left",[0,.15,0]))
    _check_grip(editor,other)
    var pinned=editor._find(prop).node.global_position
    editor.move_item(prop,Vector3(4,0,0))
    assert(editor._find(prop).node.global_position.is_equal_approx(pinned))
    editor.move_item(bed,Vector3(3,0,1))
    _check_support(editor,actor_id)
    _check_grip(editor,prop)
    _check_grip(editor,other)
    editor._select(actor_id)
    var fore=rig.find_bone("mixamorig_RightForeArm")
    for i in range(editor.joint_menu.item_count):
        if editor.joint_menu.get_item_text(i)=="mixamorig_RightForeArm":
            editor.joint_menu.select(i)
            break
    editor._refresh_joint_controls()
    assert(editor._selected_joint().index==fore)
    var hand_before=editor._find(prop).node.global_position
    editor.joint_rotation[2].value=45
    editor._apply_joint_rotation()
    assert(not editor._find(prop).node.global_position.is_equal_approx(hand_before))
    _check_grip(editor,prop)
    editor._select(prop)
    editor.rotation_boxes[0].value=60
    editor.scale_box.value=1.4
    _check_grip(editor,prop)
    var saved=editor.snapshot()
    assert(Contact.valid_scene(saved))
    var invalid=saved.duplicate(true)
    for row in invalid.items:
        if row.id==other:row.grip.hand="right"
    assert(not editor.restore_snapshot(invalid))
    _check_grip(editor,prop)
    assert(editor.restore_snapshot(saved))
    _check_support(editor,actor_id)
    _check_grip(editor,prop)
    _check_grip(editor,other)
    # Contact relationships survive consecutive shot boundaries and return
    # to the exact authored contact state when the earlier shot is restored.
    var contact_start=editor.snapshot()
    var contact_timeline=Timeline.new()
    assert(contact_timeline.append_shot(contact_start,true)==0)
    editor.move_item(bed,Vector3(4,0,2))
    _check_support(editor,actor_id)
    _check_grip(editor,prop)
    _check_grip(editor,other)
    var contact_end=editor.snapshot()
    assert(contact_timeline.set_boundary(0,"end",contact_end))
    assert(contact_timeline.append_shot(contact_end,false)==1)
    var contact_wire=JSON.parse_string(JSON.stringify(contact_timeline.wire_dict()))
    var contact_reloaded=Timeline.new()
    assert(contact_reloaded.from_dict(contact_wire))
    assert(editor.restore_snapshot(contact_reloaded.shots[0].start))
    _check_support(editor,actor_id)
    _check_grip(editor,prop)
    _check_grip(editor,other)
    assert(editor.restore_snapshot(contact_reloaded.shots[1].start))
    _check_support(editor,actor_id)
    _check_grip(editor,prop)
    _check_grip(editor,other)
    assert(editor.restore_snapshot(contact_reloaded.shots[1].end))
    _check_support(editor,actor_id)
    _check_grip(editor,prop)
    _check_grip(editor,other)
    var timeline=Timeline.new()
    assert(timeline.append_shot(editor.snapshot(),true)==0)
    timeline.shots[0].action="Rehearse scene"
    editor._select(actor_id)
    editor._release_support()
    editor.move_item(actor_id,Vector3(0,0,0))
    _check_grip(editor,prop)
    editor._select(prop)
    editor._release_grip()
    var released=editor._find(prop).node.global_position
    editor.move_item(actor_id,Vector3(1,0,0))
    assert(editor._find(prop).node.global_position.is_equal_approx(released))
    _check_grip(editor,other)
    assert(timeline.set_boundary(0,"end",editor.snapshot()))
    var wire=timeline.wire_dict()
    var action: String=wire.shots[0].action
    assert(action.contains("right hand; maintain hand-to-prop contact") and action.contains("lies on Bed") and action.contains("releases Spatula") and action.contains("leaves contact with Bed"))
    assert(wire.shots[0].action_legacy=="Rehearse scene")
    var restored=Timeline.new()
    assert(restored.from_dict(JSON.parse_string(JSON.stringify(wire))))
    assert(restored.action_for_shot(0)==action)
    assert(Exchange.shot_ready(Exchange.new_manifest("contact_test",wire),wire,0,{}).shot.action==action)
    # A second actor may sit on a chair while the first actor remains
    # attached to a bed and handheld object. Independent furniture movement
    # and joint edits must not steal or break either actor's contact.
    var chair=editor.add_prop("Chair",Vector3(-2,0,0))
    assert(editor.pose_on_support(other_id,chair))
    assert(editor._find(other_id).support.mode=="seated")
    _check_support(editor,other_id)
    editor.move_item(chair,Vector3(-3,0,1))
    _check_support(editor,other_id)
    _check_grip(editor,other)
    var other_rig=editor._rig(editor._find(other_id))
    var other_elbow=Contact.bone(other_rig,"LeftForeArm")
    var original_other_elbow=other_rig.get_bone_pose_rotation(other_elbow)
    editor._apply_pose_instruction(editor._find(other_id),"S2 bends left elbow to 65 degrees")
    assert(other_rig.get_bone_pose_rotation(other_elbow)!=original_other_elbow)
    _check_support(editor,other_id)
    _check_grip(editor,other)
    var simultaneous=editor.snapshot()
    assert(Contact.valid_scene(simultaneous))
    assert(editor.restore_snapshot(simultaneous))
    _check_support(editor,other_id)
    _check_grip(editor,other)
    editor._select(actor_id)
    editor.remove_selected()
    assert(not editor._find(other).has("grip"))
    print("DIRECTOR_CONTACT_LOCK_REGRESSIONS_PASSED")
    quit(0)
