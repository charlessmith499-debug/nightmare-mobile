extends SceneTree
const Contact=preload("res://contact_pose.gd")
const Timeline=preload("res://shot_timeline.gd")
const Exchange=preload("res://shot_exchange.gd")
const Reconstruction=preload("res://photo_reconstruction.gd")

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

func _check_wearable(editor,id: String) -> void:
    var prop=editor._find(id)
    var w=prop.wearable
    var marker=Contact.body_marker(editor._rig(editor._find(w.actor_id)),w.region)
    assert(not marker.is_empty())
    assert(prop.node.to_global(Contact.point(w.anchor)).distance_to(marker.transform*Contact.point(w.offset))<.001)

func _test_production_objects() -> void:
    var editor=load("res://main.tscn").instantiate()
    editor.skip_project_restore=true
    root.add_child(editor)
    await process_frame
    var man: String=editor.items[0].id
    var woman: String=editor.items[1].id
    var actor=editor._find(woman)
    var rig=editor._rig(actor)
    assert(Contact.bone(rig,"Neck")>=0 and Contact.bone(rig,"Head")>=0)
    var nightstand: String=editor.add_prop("Nightstand",Vector3(.9,0,.5),"","Nightstand")
    var candle: String=editor.add_prop("Candle",Vector3.ZERO,"","Candle")
    var drawer=editor._drawer_node(editor._find(nightstand))
    assert(drawer!=null)
    assert(not editor.place_prop_in_drawer(candle,nightstand))
    assert(editor.set_drawer_opening(nightstand,1))
    assert(editor.place_prop_in_drawer(candle,nightstand))
    var binding=editor._find(candle).drawer_binding.duplicate(true)
    var open_pos=editor._find(candle).node.global_position
    assert(editor.set_drawer_opening(nightstand,0))
    assert(is_equal_approx(open_pos.z-editor._find(candle).node.global_position.z,.30))
    assert(not editor.attach_hand_grip(woman,candle,"right",[0,.075,0]))
    var start=editor.snapshot()
    assert(Contact.valid_scene(start))
    var timeline=Timeline.new()
    assert(timeline.append_shot(start,true)==0)
    timeline.shots[0].action="Woman opens the drawer and picks up the candle."
    assert(editor.set_drawer_opening(nightstand,1))
    editor.move_item(nightstand,Vector3(1,0,.7))
    assert(editor._find(candle).drawer_binding.parent_id==binding.parent_id and Contact.point(editor._find(candle).drawer_binding.position).is_equal_approx(Contact.point(binding.position)))
    var opened=editor.snapshot()
    assert(timeline.set_keyframe(0,20,opened))
    assert(editor.attach_hand_grip(woman,candle,"right",[0,.075,0]))
    assert(not editor._find(candle).has("drawer_binding"))
    _check_grip(editor,candle)
    assert(timeline.set_boundary(0,"end",editor.snapshot()))
    assert(timeline.append_shot(editor.snapshot(),false)==1)
    var old=editor._find(candle).node.global_position
    editor.move_item(woman,Vector3(.4,0,-.25))
    assert(editor._find(candle).node.global_position.distance_to(old)>.15)
    _check_grip(editor,candle)
    # An explicit handoff preserves the exact prop ID and configured handle.
    assert(editor.attach_hand_grip(man,candle,"left",[0,.075,0],[],true))
    _check_grip(editor,candle)
    editor._select(candle)
    editor._release_grip()
    assert(editor._find(candle).interaction.anchor==[0,.075,0])
    assert(timeline.set_boundary(1,"end",editor.snapshot()))
    var wire=timeline.wire_dict()
    assert(wire.shots[0].action.contains("Drawer of Nightstand is closed"))
    assert(wire.shots[0].action.contains("Candle is removed from the drawer of Nightstand"))
    assert(wire.shots[0].action.contains("holds Candle in the right hand"))
    assert(wire.shots[1].action.contains("releases Candle"))
    var reloaded=Timeline.new()
    assert(reloaded.from_dict(JSON.parse_string(JSON.stringify(wire))))
    assert(editor.restore_snapshot(reloaded.shots[0].start))
    assert(editor._find(candle).drawer_binding.parent_id==binding.parent_id and Contact.point(editor._find(candle).drawer_binding.position).is_equal_approx(Contact.point(binding.position)))
    assert(editor.restore_snapshot(reloaded.shots[1].start))
    _check_grip(editor,candle)
    # A textured imported object is named and configured once, then attached
    # to the actual neck landmark. This does not alter the actor mesh/wardrobe.
    var photo=Image.create_empty(64,64,false,Image.FORMAT_RGBA8)
    var mask=Image.create_empty(64,64,false,Image.FORMAT_RGBA8)
    var depth=Image.create_empty(64,64,false,Image.FORMAT_RGBA8)
    photo.fill(Color("#b05748"));mask.fill(Color.BLACK);depth.fill(Color("#999999"))
    mask.fill_rect(Rect2i(12,12,40,40),Color.WHITE)
    for y in range(64):
        for x in range(64):
            var d=float(x+y)/126.0
            depth.set_pixel(x,y,Color(d,d,d))
    var path="user://director_contact_wearable.glb"
    assert(Reconstruction.save_glb(photo,mask,depth,ProjectSettings.globalize_path(path)))
    var wearable: String=editor.add_prop("Custom",Vector3.ZERO,"","Reconstructed object",path)
    assert(not wearable.is_empty())
    var surface=editor._find(wearable).node.find_child("ReconstructedSurface",true,false)
    assert(surface.get_active_material(0).albedo_texture!=null)
    editor._select(wearable)
    editor.scale_box.value=.08
    var bounds=editor._mesh_bounds(editor._find(wearable).node)
    var setup={"region":"neck","anchor":Contact.point_array(bounds.get_center()),"rotation":[0,0,0,1]}
    editor._edit_object_contact()
    var dialog: ConfirmationDialog
    for candidate in editor.find_children("*","ConfirmationDialog",true,false):
        if candidate.title=="Object settings & attachment":dialog=candidate
    assert(dialog!=null)
    dialog.find_child("ObjectName",true,false).text="Neck scarf"
    dialog.find_child("AttachmentRegion",true,false).select(2)
    dialog.confirmed.emit()
    await process_frame
    assert(editor._find(wearable).label=="Neck scarf")
    assert(Contact.valid_interaction(editor._find(wearable).interaction))
    setup=editor._find(wearable).interaction.duplicate(true)
    var before=editor._bone_snapshot(editor._find(woman))
    assert(editor.attach_wearable(woman,wearable,"neck",setup.anchor,[0,.025,0],[0,0,0,1]))
    assert(editor._bone_snapshot(editor._find(woman))==before)
    setup=editor._find(wearable).interaction.duplicate(true)
    editor._select(wearable)
    editor._release_grip()
    assert(editor._find(wearable).interaction.fit_offset==[0,.025,0])
    var hand_setup=editor._hand_setup(editor._find(wearable))
    assert(editor.attach_hand_grip(man,wearable,"right",hand_setup.anchor,hand_setup.rotation))
    assert(editor._find(wearable).interaction.region=="neck")
    assert(editor._find(wearable).interaction.fit_offset==[0,.025,0])
    setup=editor._find(wearable).interaction.duplicate(true)
    assert(editor.attach_wearable(woman,wearable,setup.region,setup.anchor,setup.fit_offset,setup.rotation))
    _check_wearable(editor,wearable)
    var w=editor._find(wearable)
    var style={"color":"bcd9ff","roughness":.4,"visible":true}
    assert(editor.set_prop_style(wearable,style))
    assert(w.node.visible)
    assert(w.node.find_child("ReconstructedSurface",true,false).get_active_material(0).albedo_texture!=null)
    var snapshot=editor.snapshot()
    assert(Contact.valid_scene(snapshot))
    var malformed=snapshot.duplicate(true)
    for row in malformed.items:
        if row.id==wearable:row.wearable.actor_id="missing"
    assert(not editor.restore_snapshot(malformed))
    assert(editor.restore_snapshot(snapshot))
    _check_wearable(editor,wearable)
    var neck=Contact.bone(editor._rig(editor._find(woman)),"Neck")
    var r=editor._rig(editor._find(woman))
    r.set_bone_pose_rotation(neck,r.get_bone_pose_rotation(neck)*Quaternion(Vector3.UP,.3))
    r.force_update_all_bone_transforms()
    editor._sync_contacts()
    _check_wearable(editor,wearable)
    editor._select(wearable)
    editor.duplicate_selected()
    var duplicate=editor._find(editor.selected_id)
    assert(duplicate.id!=wearable and duplicate.interaction==setup and duplicate.prop_style==style and not Contact.bound(duplicate))
    editor.remove_selected()
    # Real touch projection can pick up a floor object at palm height.
    editor._select(candle)
    editor._release_grip()
    editor.move_item(candle,Vector3(0,0,0))
    var hand=Contact.hand_marker(editor._rig(editor._find(woman)),"right")
    assert(editor._try_drop_hand_grip(candle,editor.camera.unproject_position(hand.transform.origin)))
    _check_grip(editor,candle)
    assert(editor._find(candle).grip.actor_id==woman)
    # Same imported mesh, arbitrary joint: select the actual ring-finger
    # base in the production rig, preserve fit through release and restore.
    var ring_rig=editor._rig(editor._find(woman))
    var ring_index=Contact.bone(ring_rig,"RightHandRing1")
    assert(ring_index>=0)
    var region=Contact.joint_region(ring_rig.get_bone_name(ring_index))
    assert(region in Contact.joint_regions(ring_rig))
    assert(Contact.region_label(region)=="right ring finger, base joint")
    var existing=editor._find(wearable)
    assert(editor.attach_wearable(woman,wearable,region,existing.interaction.anchor,[0,.008,0],[0,0,0,1]))
    _check_wearable(editor,wearable)
    var prior: Vector3=existing.node.global_position
    ring_rig.set_bone_pose_rotation(ring_index,ring_rig.get_bone_pose_rotation(ring_index)*Quaternion(Vector3.RIGHT,.4))
    ring_rig.force_update_all_bone_transforms()
    editor._sync_contacts()
    _check_wearable(editor,wearable)
    assert(existing.node.global_position.distance_to(prior)>.0001)
    var ring_snapshot=editor.snapshot()
    assert(Contact.valid_scene(ring_snapshot))
    var ring_timeline=Timeline.new()
    assert(ring_timeline.append_shot(ring_snapshot,true)==0)
    assert(ring_timeline.wire_dict().shots[0].action.contains("right ring finger, base joint"))
    var malformed_joint=ring_snapshot.duplicate(true)
    for row in malformed_joint.items:
        if row.id==wearable:row.wearable.region="joint:missingfinger"
    assert(not Contact.valid_scene(malformed_joint))
    assert(editor.restore_snapshot(ring_snapshot))
    _check_wearable(editor,wearable)
    editor._select(wearable)
    editor._release_grip()
    var fit=editor._find(wearable).interaction
    assert(fit.region==region and fit.fit_offset==[0,.008,0])
    assert(editor.attach_wearable(woman,wearable,fit.region,fit.anchor,fit.fit_offset,fit.rotation))
    _check_wearable(editor,wearable)
    # The real actor's rig, not a list of hand-coded presets, supplies the
    # selectable joint. Verify the actual attachment settings dialog.
    editor._select(wearable)
    editor._edit_object_contact()
    var ring_dialog: ConfirmationDialog
    for candidate in editor.find_children("*","ConfirmationDialog",true,false):
        if not candidate.is_queued_for_deletion() and candidate.title=="Object settings & attachment":ring_dialog=candidate
    assert(ring_dialog!=null)
    var choices=ring_dialog.find_child("AttachmentRegion",true,false)
    assert(choices.get_item_metadata(choices.selected)==region)
    ring_dialog.canceled.emit()
    print("DIRECTOR_ARBITRARY_PRODUCTION_JOINT_ATTACHMENT_PASSED")
    # Two configured handle points on the production skeleton. Moving the
    # primary arm must solve the second arm or reject the conflicting edit.
    editor._select(candle)
    editor._release_grip()
    actor=editor._find(woman)
    rig=editor._rig(actor)
    var right=rig.to_global(rig.get_bone_global_pose(Contact.bone(rig,"RightArm")).origin)
    var left=rig.to_global(rig.get_bone_global_pose(Contact.bone(rig,"LeftArm")).origin)
    var axis=(left-right).normalized()
    var middle=(left+right)/2+Vector3(0,-.22,.22)
    var goal=middle-axis*.10
    assert(editor._reach_target(actor,"right",goal))
    var bat: String=editor.add_prop("Baseball bat",Vector3.ZERO,"","Practice bat")
    var b=editor._find(bat)
    b.node.global_basis=Basis(Quaternion(Vector3.UP,axis))
    assert(editor.attach_hand_grip(woman,bat,"right",[0,.10,0]))
    assert(editor.attach_secondary_grip(bat,[0,.30,0]))
    _check_grip(editor,bat)
    assert(b.node.to_global(Vector3(0,.30,0)).distance_to(Contact.hand_marker(rig,"left").transform.origin)<.003)
    editor.move_item(woman,actor.node.position+Vector3(.15,0,.15))
    assert(b.node.to_global(Vector3(0,.30,0)).distance_to(Contact.hand_marker(rig,"left").transform.origin)<.003)
    var both=editor.snapshot()
    assert(editor.restore_snapshot(both))
    b=editor._find(bat)
    rig=editor._rig(editor._find(woman))
    assert(b.node.to_global(Vector3(0,.30,0)).distance_to(Contact.hand_marker(rig,"left").transform.origin)<.003)
    assert(editor.release_secondary_grip(bat))
    assert(b.has("grip") and not b.grip.has("secondary") and b.interaction.has("second_anchor"))
    print("DIRECTOR_PRODUCTION_TWO_HAND_GRIP_PASSED")
    editor._select(woman)
    editor.remove_selected()
    assert(not Contact.bound(editor._find(wearable)) and not Contact.bound(editor._find(candle)))
    editor.queue_free()
    await process_frame
    DirAccess.remove_absolute(ProjectSettings.globalize_path(path))
    print("DIRECTOR_PRODUCTION_DRAWER_GRIP_WEARABLE_REGRESSIONS_PASSED")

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
    editor.queue_free()
    await process_frame
    await _test_production_objects()
    quit(0)
