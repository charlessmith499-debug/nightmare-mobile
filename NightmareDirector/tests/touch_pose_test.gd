extends SceneTree
const Touch=preload("res://touch_pose.gd")
const Overlay=preload("res://touch_pose_overlay.gd")
const Contact=preload("res://contact_pose.gd")
const Timeline=preload("res://shot_timeline.gd")

func _initialize():
    call_deferred("_run")

func _touch(editor,index: int,point: Vector2,pressed: bool,double_tap: bool=false):
    var e=InputEventScreenTouch.new()
    e.index=index
    e.position=point
    e.pressed=pressed
    e.double_tap=double_tap
    editor._unhandled_input(e)

func _drag(editor,index: int,point: Vector2,relative: Vector2):
    var e=InputEventScreenDrag.new()
    e.index=index
    e.position=point
    e.relative=relative
    editor._unhandled_input(e)

func _verify_support(editor,actor_id: String,prop_id: String):
    var actor=editor._find(actor_id)
    var prop=editor._find(prop_id)
    var rig=editor._rig(actor)
    assert(actor.support.id==prop_id)
    assert(Touch.world(rig,Contact.pelvis(rig)).distance_to(prop.node.to_global(Contact.point(actor.support.anchor)))<.006)

func _run():
    # Each vertebral segment bends locally; lumbar axial twist is more
    # restricted than thoracic twist, without changing unrelated joints.
    var requested=Quaternion.from_euler(Vector3(.9,.9,.8))
    var lumbar=Touch.constrained_spine("Spine",requested).get_euler()
    var thoracic=Touch.constrained_spine("Spine2",requested).get_euler()
    assert(absf(lumbar.x)<=deg_to_rad(38.0)+.001)
    assert(absf(lumbar.y)<=deg_to_rad(12.0)+.001)
    assert(absf(lumbar.z)<=deg_to_rad(24.0)+.001)
    assert(absf(thoracic.y)>absf(lumbar.y))
    assert(Touch.constrained_spine("LeftArm",requested).is_equal_approx(requested))
    print("DIRECTOR_ANATOMICAL_SPINE_LIMITS_PASSED")
    var editor=load("res://main.tscn").instantiate()
    editor.skip_project_restore=true
    root.add_child(editor)
    await process_frame
    var actor_id: String=editor.items[0].id
    var other_id: String=editor.items[1].id
    var actor=editor._find(actor_id)
    var rig=editor._rig(actor)
    var lumbar_index=Contact.bone(rig,"Spine")
    var thoracic_index=Contact.bone(rig,"Spine2")
    assert(lumbar_index>=0 and thoracic_index>=0)
    var root_before=actor.node.global_transform
    var thoracic_before=rig.get_bone_pose_rotation(thoracic_index)
    var lumbar_before=rig.get_bone_pose_rotation(lumbar_index)
    rig.set_bone_pose_rotation(lumbar_index,Touch.constrained_spine("Spine",Quaternion.from_euler(Vector3(.65,.5,.25))))
    rig.force_update_all_bone_transforms()
    assert(not rig.get_bone_pose_rotation(lumbar_index).is_equal_approx(lumbar_before))
    assert(rig.get_bone_pose_rotation(thoracic_index).is_equal_approx(thoracic_before))
    assert(actor.node.global_transform.is_equal_approx(root_before))
    rig.set_bone_pose_rotation(lumbar_index,lumbar_before)
    rig.force_update_all_bone_transforms()
    print("DIRECTOR_INDEPENDENT_LUMBAR_RIG_PASSED")
    var elbow=Contact.bone(rig,"RightForeArm")
    var shoulder=Contact.bone(rig,"RightArm")
    var wrist=Contact.bone(rig,"RightHand")
    assert(mini(elbow,mini(shoulder,wrist))>=0)
    editor.move_item(actor_id,Vector3.ZERO)
    editor.move_item(other_id,Vector3(4,0,0))
    editor._select(actor_id)
    editor.camera_distance=3.4
    editor.camera_yaw=-.6
    editor.camera_pitch=.04
    editor.camera_target=Vector3(0,.9,0)
    editor._update_camera()
    editor._aim_segment(rig,"RightArm","RightForeArm",Vector3.DOWN)
    editor._aim_segment(rig,"RightForeArm","RightHand",Vector3.DOWN)
    await process_frame
    var elbow_screen=editor.camera.unproject_position(Touch.world(rig,elbow))
    assert(editor._stage_touch(elbow_screen))
    var old=rig.get_bone_pose_rotation(elbow)
    var untargeted=Contact.bone(rig,"LeftArm")
    var untouched=rig.get_bone_pose_rotation(untargeted)
    _touch(editor,0,elbow_screen,true)
    assert(editor.dragging_joint and editor.touch_pose_drag.index==elbow)
    var goal=Touch.world(rig,wrist)+Vector3(0,.08,.18)
    var delta=editor.camera.unproject_position(goal)-editor.camera.unproject_position(Touch.world(rig,wrist))
    _drag(editor,0,elbow_screen+delta,delta)
    _touch(editor,0,elbow_screen+delta,false)
    assert(not rig.get_bone_pose_rotation(elbow).is_equal_approx(old))
    assert(rig.get_bone_pose_rotation(untargeted).is_equal_approx(untouched))
    # Actual double-tap touches the upper-arm segment (not a spin box).
    var arm_middle=(Touch.world(rig,shoulder)+Touch.world(rig,elbow))*.5
    var arm_screen=editor.camera.unproject_position(arm_middle)
    _touch(editor,0,arm_screen,true,true)
    assert(editor.dragging_joint)
    assert(editor.touch_pose_drag.mode=="mid" and editor.touch_pose_drag.chain.upper==shoulder)
    var old_shoulder=rig.get_bone_pose_rotation(shoulder)
    var target=arm_screen+Vector2(-30,-36)
    _drag(editor,0,target,target-arm_screen)
    _touch(editor,0,target,false)
    assert(not rig.get_bone_pose_rotation(shoulder).is_equal_approx(old_shoulder))
    assert(rig.get_bone_pose_rotation(untargeted).is_equal_approx(untouched))
    # Signed lateral hip movement on each side. Real chain lengths stay fixed.
    var hip=Contact.bone(rig,"LeftUpLeg")
    var knee=Contact.bone(rig,"LeftLeg")
    var foot=Contact.bone(rig,"LeftFoot")
    assert(mini(hip,mini(knee,foot))>=0)
    assert(editor._ground_pose(actor,false))
    var c=Touch.chain(rig,hip)
    var upper_length=Touch.position(rig,hip).distance_to(Touch.position(rig,knee))
    var initial=Touch.position(rig,knee)
    var direction=(initial-Touch.position(rig,hip)).normalized()
    var hinge_before=rig.get_bone_pose_rotation(knee)
    assert(Touch.aim_upper(rig,c,Touch.position(rig,hip)+(direction+Vector3(.40,0,0)),{}))
    var spread=Touch.position(rig,knee)
    assert(spread.x>initial.x+.03)
    assert(Touch.aim_upper(rig,c,Touch.position(rig,hip)+(direction-Vector3(.40,0,0)),{}))
    assert(Touch.position(rig,knee).x<spread.x-.06)
    assert(is_equal_approx(Touch.position(rig,hip).distance_to(Touch.position(rig,knee)),upper_length))
    assert(rig.get_bone_pose_rotation(knee).is_equal_approx(hinge_before))
    assert(editor._ground_pose(actor,false))
    # Long press the other foot to create a persistent world anchor. Use
    # a side view to lower a knee toward the floor while that foot stays.
    var planted=Contact.bone(rig,"RightFoot")
    editor.camera_yaw=-1.30
    editor._update_camera()
    await process_frame
    var planted_screen=editor.camera.unproject_position(Touch.world(rig,planted))
    editor._choose_joint(planted)
    editor.pointer_joint=planted
    editor.pointer_started_at=Time.get_ticks_msec()-600
    editor.pointer_moved=false
    editor._check_long_press()
    var pin_name=rig.get_bone_name(planted)
    assert(actor.joint_pins.has(pin_name) and actor.locked_joints.has(pin_name))
    var pin=actor.joint_pins[pin_name].duplicate(true)
    assert(Touch.pins_match(rig,actor.joint_pins))
    editor._update_touch_targets()
    var marker=editor.touch_overlay.points.filter(func(p):return p.index==planted)
    assert(marker.size()==1 and marker[0].locked)
    assert(Overlay.YELLOW==Color("#ffdb36") and Overlay.BLACK==Color.BLACK)
    # Move the knee through its upper limb chain, with automatic pelvis
    # adjustment and opposite-leg IK; an unreachable goal must stop.
    var knee_start=Touch.world(rig,knee)
    var knee_screen=editor.camera.unproject_position(knee_start)
    assert(editor._start_touch_pose(actor,knee,"mid",knee_screen))
    var goal_knee=Vector3(knee_start.x,.07,knee_start.z+.24)
    var move=editor.camera.unproject_position(goal_knee)-knee_screen
    assert(editor._drag_touch_pose(knee_screen+move))
    var lowered=Touch.world(rig,knee)
    print("DIRECTOR_TOUCH_KNEE_HEIGHT ",knee_start.y," -> ",lowered.y)
    assert(lowered.y<knee_start.y-.10)
    assert(Touch.pin_matches(rig,planted,pin))
    var impossible=knee_screen+Vector2(0,1200)
    editor._drag_touch_pose(impossible)
    assert(Touch.pin_matches(rig,planted,pin))
    editor.pointer_moved=true
    editor._pointer_end(knee_screen+move)
    var pinned_scene=editor.snapshot()
    assert(Contact.valid_scene(pinned_scene))
    var invalid=pinned_scene.duplicate(true)
    for row in invalid.items:
        if row.id==actor_id:row.joint_pins[pin_name].position=[0,INF,0]
    assert(not editor.restore_snapshot(invalid))
    assert(editor.restore_snapshot(pinned_scene))
    actor=editor._find(actor_id);rig=editor._rig(actor)
    planted=rig.find_bone(pin_name)
    assert(Touch.pin_matches(rig,planted,pin))
    assert(editor._toggle_touch_pin(actor,planted))
    assert(not actor.joint_pins.has(pin_name))
    # Two-finger pinch should zoom, without applying a repeated emulated
    # mouse drag. Coordinates are inside the actual stage.
    var first=Vector2(470,300)
    var second=Vector2(600,300)
    var old_zoom: float=editor.camera_distance
    _touch(editor,0,first,true)
    _touch(editor,1,second,true)
    _drag(editor,1,second+Vector2(95,0),Vector2(95,0))
    _touch(editor,1,second+Vector2(95,0),false)
    _touch(editor,0,first,false)
    assert(editor.camera_distance<old_zoom)
    print("DIRECTOR_TOUCH_LIMB_LOCK_AND_PINCH_PASSED")
    # Drop on the real seat rather than a collider center. Reposition
    # on the same surface without resetting an authored arm pose.
    assert(editor._ground_pose(actor,false))
    var bed: String=editor.add_prop("Bed",Vector3(1.2,0,0))
    var prop=editor._find(bed)
    editor._select(actor_id)
    editor.camera_yaw=.25
    editor.camera_pitch=.65
    editor.camera_distance=5.0
    editor.camera_target=Vector3(.6,.7,0)
    editor._update_camera()
    await process_frame
    var surface=Contact.point(Contact.support_surface(prop).surface)
    var drop=editor.camera.unproject_position(prop.node.to_global(surface))
    var target_drop=editor._surface_drop_target(drop,actor_id)
    assert(not target_drop.is_empty() and target_drop.id==bed)
    assert(editor.actor_move_handle is Vector2)
    var start: Vector2=editor.actor_move_handle
    editor._pointer_begin(start)
    assert(editor.moving and editor.drag_actor_id==actor_id)
    editor._pointer_move(drop,drop-start)
    editor._pointer_end(drop)
    _verify_support(editor,actor_id,bed)
    var before=editor._bone_snapshot(actor)
    var shifted=surface+Vector3(.25,0,.30)
    assert(editor.place_actor_on_surface(actor_id,bed,shifted))
    assert(editor._bone_snapshot(actor)==before)
    _verify_support(editor,actor_id,bed)
    assert(not editor.place_actor_on_surface(actor_id,bed,surface+Vector3(10,0,10)))
    editor.move_item(bed,Vector3(2,0,1))
    _verify_support(editor,actor_id,bed)
    var saved=editor.snapshot()
    assert(Contact.valid_scene(saved))
    var calendar=Timeline.new()
    assert(calendar.append_shot(saved,true)==0)
    assert(calendar.wire_dict().shots[0].action.contains("lies on"))
    assert(editor.restore_snapshot(saved))
    _verify_support(editor,actor_id,bed)
    # An unmarked photo object uses a ray-hit real top triangle, then
    # offers the user a seated/lying choice instead of guessing geometry.
    var source="user://touch_drop_fixture.png"
    var image=Image.create_empty(16,16,false,Image.FORMAT_RGB8)
    image.fill(Color("#b18d66"))
    assert(image.save_png(source)==OK)
    var asset=editor.import_photo(source)
    var imported: String=editor.add_prop("Photo prop",Vector3(-1.8,0,.1),"","Imported platform",asset,{"face":"top","dimensions":[1.5,.5,1.8]})
    assert(not imported.is_empty())
    var platform=editor._find(imported)
    editor.camera_target=Vector3(-1.8,.55,.1)
    editor._update_camera()
    await process_frame
    var imported_screen=editor.camera.unproject_position(platform.node.to_global(Vector3(.15,.5,.1)))
    var target_imported=editor._surface_drop_target(imported_screen,actor_id,true)
    assert(target_imported.id==imported and target_imported.has("new_marker"))
    editor._confirm_imported_drop(actor_id,target_imported)
    var chooser=editor.find_child("ImportedSurfaceDrop",true,false)
    assert(chooser!=null)
    chooser.id_pressed.emit(1)
    _verify_support(editor,actor_id,imported)
    var authored=Contact.point(platform.support_marker.surface)
    assert(editor.place_actor_on_surface(actor_id,imported,authored+Vector3(.13,0,.25)))
    _verify_support(editor,actor_id,imported)
    assert(Contact.valid_scene(editor.snapshot()))
    # The first finger hits the prop; the second finger changes only
    # its size and rotation. The editor zoom and shot camera are unchanged.
    var box_id: String=editor.add_prop("Box",Vector3(0,0,3))
    editor.camera_target=Vector3(0,.4,3)
    editor.camera_yaw=0
    editor.camera_pitch=.35
    editor.camera_distance=3.5
    editor._update_camera()
    await physics_frame
    await process_frame
    var box=editor._find(box_id)
    var box_screen: Vector2=editor.camera.unproject_position(box.node.to_global(Vector3(0,.2,0)))
    var finger=box_screen+Vector2(65,0)
    var rotated=box_screen+Vector2(95,65)
    var previous_camera: Transform3D=editor.camera.global_transform
    var previous_shot: Transform3D=editor.render_camera.global_transform
    assert(editor._stage_touch(box_screen) and editor._stage_touch(finger))
    _touch(editor,0,box_screen,true)
    assert(editor.selected_id==box_id and editor.moving)
    _touch(editor,1,finger,true)
    assert(editor.pinch_item_id==box_id)
    _drag(editor,1,rotated,rotated-finger)
    assert(box.node.scale.x>1.5)
    assert(absf(box.node.rotation.y)>.3)
    _touch(editor,1,rotated,false)
    _touch(editor,0,box_screen,false)
    assert(editor.camera.global_transform.is_equal_approx(previous_camera))
    assert(editor.render_camera.global_transform.is_equal_approx(previous_shot))
    var prop_scene=editor.snapshot()
    assert(editor.restore_snapshot(prop_scene))
    assert(editor._find(box_id).node.scale.x>1.5)
    # Place an ordinary handheld object on a real table with a touch drag.
    editor.move_item(box_id,Vector3(0,0,-3))
    var table_id: String=editor.add_prop("Table",Vector3(.8,0,3))
    var spoon_id: String=editor.add_prop("Spatula",Vector3(-.8,0,3))
    editor.camera_target=Vector3(0,.5,3)
    editor.camera_distance=8
    editor.camera_pitch=.55
    editor._update_camera()
    await physics_frame
    await process_frame
    var spoon=editor._find(spoon_id)
    var table=editor._find(table_id)
    var spoon_point: Vector2=editor.camera.unproject_position(spoon.node.to_global(Vector3(0,.18,0)))
    var table_surface=table.node.to_global(Contact.point(Contact.support_surface(table).surface))
    var table_point: Vector2=editor.camera.unproject_position(table_surface)
    assert(editor._stage_touch(spoon_point) and editor._stage_touch(table_point))
    _touch(editor,0,spoon_point,true)
    assert(editor.moving and editor.selected_id==spoon_id)
    _drag(editor,0,table_point,table_point-spoon_point)
    _touch(editor,0,table_point,false)
    var spoon_bounds: AABB=spoon.node.global_transform*editor._mesh_bounds(spoon.node)
    assert(absf(spoon_bounds.position.y-table_surface.y)<.005)
    assert(Vector2(spoon_bounds.get_center().x,spoon_bounds.get_center().z).distance_to(Vector2(table_surface.x,table_surface.z))<.01)
    assert(editor.restore_snapshot(editor.snapshot()))
    assert(editor._find(spoon_id).node.position.y>.7)
    # Drag sensitivity is bounded for near and far camera distances.
    editor.camera_distance=4.0
    editor._update_camera()
    editor._start_floor_drag(spoon,Vector2(100,100))
    assert(editor.floor_drag.gain<=.009 and editor.floor_drag.depth_gain<=.006)
    editor.moving=false
    # A dropped handheld object binds to the nearest free palm and follows it.
    var hand_actor=editor._find(actor_id)
    var hand_rig=editor._rig(hand_actor)
    var hand=Contact.hand_marker(hand_rig,"right")
    assert(not hand.is_empty())
    var held_id=editor.add_prop("Baseball bat",hand.transform.origin)
    var held=editor._find(held_id)
    var local_anchor=held.node.to_local(hand.transform.origin)
    held.node.position+=hand.transform.origin-held.node.to_global(local_anchor)
    assert(editor._try_drop_hand_grip(held_id))
    assert(held.has("grip") and held.grip.actor_id==actor_id and held.grip.hand=="right")
    assert(not editor._try_drop_hand_grip(held_id))
    var original_transform=held.node.global_transform
    var hand_index=Contact.bone(hand_rig,"RightHand")
    hand_rig.set_bone_pose_rotation(hand_index,Quaternion(Vector3.FORWARD,.15)*hand_rig.get_bone_pose_rotation(hand_index))
    editor._sync_contacts()
    assert(not held.node.global_transform.is_equal_approx(original_transform))
    editor._select(held_id)
    editor._release_grip()
    assert(not held.has("grip"))
    print("DIRECTOR_TOUCH_AUTO_HAND_GRIP_PASSED")
    print("DIRECTOR_TOUCH_DRAG_SENSITIVITY_PASSED")
    print("DIRECTOR_TOUCH_PROP_SURFACE_DROP_PASSED")
    print("DIRECTOR_TOUCH_PROP_PINCH_AND_ROTATION_PASSED")
    print("DIRECTOR_TOUCH_IMPORTED_SURFACE_DROP_PASSED")
    print("DIRECTOR_TOUCH_SURFACE_DROP_REPOSITION_PASSED")
    quit(0)
