extends SceneTree
const Exchange=preload("res://shot_exchange.gd")
const FacePose=preload("res://facial_pose.gd")
const ContactPose=preload("res://contact_pose.gd")
# Headless application integration: real scene, real actor skeleton, persistence,
# UI wiring, and safe non-Android bridge initialization. No APK or phone required.
class BluetoothDouble extends RefCounted:
    signal bluetooth_ready
    signal bluetooth_status(message: String)
    signal bluetooth_error(message: String)
    var token=""
    var stopped=false
    var listens=0
    var choices=0
    func start_bluetooth_listener(value: String):
        listens+=1
        token=value
        bluetooth_ready.emit()
    func start_bluetooth_bridge(value: String):
        choices+=1
        token=value
        bluetooth_ready.emit()
    func stop_bluetooth_bridge():
        stopped=true

func _initialize() -> void:
    call_deferred("_run")

func _assert_mannequin_material(item: Dictionary) -> void:
    var anatomy=item.node.find_child("AnatomyBody",true,false) as MeshInstance3D
    var head=item.node.find_child("Body",true,false) as MeshInstance3D
    assert(anatomy!=null and anatomy.visible and anatomy.skin!=null)
    assert(anatomy.mesh.get_surface_count()==2)
    assert(anatomy.mesh.surface_get_material(0).albedo_color.is_equal_approx(Color("#687D89")))
    assert(anatomy.mesh.surface_get_primitive_type(1)==Mesh.PRIMITIVE_LINES)
    assert(head.material_override is StandardMaterial3D)
    assert(head.material_override.albedo_color.is_equal_approx(Color("#687D89")))
    assert(head.material_overlay is ShaderMaterial)
    assert(head.material_overlay.shader.code.contains("ALPHA=0.15"))

func _check_reach(editor,actor: Dictionary) -> void:
    var rig=editor._rig(actor)
    var pose=editor._bone_snapshot(actor)
    var upper=ContactPose.bone(rig,"RightArm")
    var elbow=ContactPose.bone(rig,"RightForeArm")
    var goal=rig.to_global(rig.get_bone_global_pose(upper).origin+Vector3(-0.09,-0.19,0.34))
    var id=editor.add_prop("Spatula",goal-Vector3(0,0.10,0))
    var prop=editor._find(id)
    editor._select(actor.id)
    actor.locked_joints={rig.get_bone_name(elbow):true}
    assert(not editor._reach_prop(actor,prop,"right",true))
    assert(editor._bone_snapshot(actor)==pose and not prop.has("grip"))
    actor.locked_joints={}
    prop.node.position.x+=2.0
    assert(not editor._reach_prop(actor,prop,"right",false))
    assert(editor._bone_snapshot(actor)==pose)
    prop.node.position.x-=2.0
    editor._apply_pose_instruction(actor,"Reach for the spatula with the right hand.")
    assert(ContactPose.hand_marker(rig,"right").transform.origin.distance_to(goal)<0.003)
    assert(not prop.has("grip"))
    editor._apply_pose_instruction(actor,"Grasp the spatula with the right hand.")
    assert(prop.has("grip") and prop.grip.actor_id==actor.id)
    assert(prop.node.to_global(Vector3(0,0.1,0)).distance_to(goal)<0.003)
    var after=editor._bone_snapshot(actor)
    for key in pose:
        var finger=key.to_lower().contains("handindex") or key.to_lower().contains("handmiddle") or key.to_lower().contains("handring") or key.to_lower().contains("handpinky") or key.to_lower().contains("handthumb")
        if key!=rig.get_bone_name(upper) and key!=rig.get_bone_name(elbow) and not finger:
            assert(pose[key]==after[key])
    editor._select(id)
    editor._release_grip()
    var released=editor._bone_snapshot(actor)
    for key in pose:
        if key.to_lower().contains("handindex") or key.to_lower().contains("handmiddle") or key.to_lower().contains("handring") or key.to_lower().contains("handpinky") or key.to_lower().contains("handthumb"):
            var before_q=Quaternion(pose[key][0],pose[key][1],pose[key][2],pose[key][3]).normalized()
            var after_q=Quaternion(released[key][0],released[key][1],released[key][2],released[key][3]).normalized()
            assert(absf(before_q.dot(after_q))>0.99999)
    editor.remove_selected()
    editor._select(actor.id)
    editor._apply_bones(actor,pose)
    print("ACTUAL_PALM_REACH_PASSED ",actor.preset)

func _check_outfits(editor,item: Dictionary) -> void:
    var rig=editor._rig(item)
    var original=editor._bone_snapshot(item)
    var prior=item.get("reference","")
    var lookup={}
    for mesh in item.node.find_children("*","MeshInstance3D",true,false):
        lookup[str(mesh.name)]=mesh
    assert(lookup.AnatomyBody.visible and not lookup.Outfit_original.visible and not lookup.Skin_original.visible)
    assert(not lookup.Top_tee.visible and not lookup.Top_shirt.visible and not lookup.Shoes.visible)
    editor._select(item.id)
    editor._edit_wardrobe()
    var dialog: ConfirmationDialog
    for widget in editor.find_children("*","ConfirmationDialog",true,false):
        if widget.title.begins_with("Character wardrobe") and not widget.is_queued_for_deletion():dialog=widget
    var presets=dialog.find_child("OutfitPreset",true,false)
    presets.item_selected.emit(2)
    assert(dialog.find_child("Wardrobe_top",true,false).text=="T-shirt")
    dialog.find_child("Wardrobe_top",true,false).text="blue T-shirt"
    dialog.confirmed.emit()
    dialog.hide()
    assert(lookup.Top_tee.visible and lookup.Skin_tee.visible and not lookup.Outfit_original.visible and not lookup.AnatomyBody.visible)
    assert(lookup.Top_tee.material_override.albedo_color.is_equal_approx(Color.BLUE))
    for mesh in [lookup.Top_tee,lookup.Trousers,lookup.Shoes]:
        assert(mesh.visible and mesh.skin!=null and mesh.get_node(mesh.skeleton)==rig)
    assert(editor._set_actor_wardrobe(item.id,{"top":"shirt","bottom":"black trousers"}))
    assert(lookup.Top_shirt.visible and lookup.Skin_shirt.visible and not lookup.Skin_tee.visible)
    assert(not lookup.Top_tee.visible and lookup.Trousers.material_override.albedo_color==Color.BLACK)
    if lookup.has("Outfit_formal"):
        assert(editor._set_actor_wardrobe(item.id,{"top":"formal suit"}))
        assert(lookup.Outfit_formal.visible and lookup.Skin_formal.visible and not lookup.Trousers.visible)
    assert(editor._set_actor_wardrobe(item.id,{}))
    assert(lookup.AnatomyBody.visible and not lookup.Outfit_original.visible and not lookup.Shoes.visible and not lookup.Top_shirt.visible)
    assert(editor._rig(item)==rig and editor._bone_snapshot(item)==original and item.get("reference","")==prior)
    _assert_mannequin_material(item)
    print("ACTUAL_SKINNED_WARDROBE_PASSED ",item.preset)

func _run() -> void:
    var packed=load("res://main.tscn")
    assert(packed is PackedScene)
    var editor=packed.instantiate()
    # Exercise first-run real models, not another test's persisted project.
    editor.skip_project_restore=true
    root.add_child(editor)
    await process_frame
    await process_frame
    assert(editor.items.size()>=2)
    assert(editor.wifi_direct==null)
    assert(not editor.wifi_direct_ready)
    assert(editor.director_bridge!=null)
    var required=["New","Open","Recover","Save","Backup ZIP","Add actor","Add scene","Connect","Disconnect","Transmit","Receive","Revise checkpoint","Map dialogue speakers","Dialogue","Facial expression","Attach hand grip","Release hand grip","Release support","Edit support marker","Select shot camera","Character wardrobe","Paste pose instruction","H3 prompts","Soundtrack","Import text"]
    var labels={}
    for button in editor.find_children("*","Button",true,false):
        labels[button.text]=button
    for name in required:
        assert(labels.has(name))
    # Verify the actual Godot layout math in landscape and portrait. Rails
    # must remain within the safe area, never overlap, and leave a stage
    # large enough for direct joint dragging in either orientation.
    for safe_rect in [Rect2(0,0,1280,800),Rect2(0,0,800,1280),Rect2(20,32,1240,720),Rect2(16,36,720,1200)]:
        for expanded in [false,true]:
            var layout=editor._edge_layout(safe_rect,expanded)
            for key in ["leading","trailing","stage"]:
                var area: Rect2=layout[key]
                assert(area.size.x>0 and area.size.y>0)
                assert(safe_rect.encloses(area))
            assert(not layout.leading.intersects(layout.trailing))
            assert(not layout.stage.intersects(layout.leading))
            assert(not layout.stage.intersects(layout.trailing))
            if safe_rect.size.x>=safe_rect.size.y:
                assert(layout.stage.size.x>=safe_rect.size.x*.45)
            else:
                assert(layout.stage.size.y>=safe_rect.size.y*.40)
    # All tools remains available, and selecting a category exposes every
    # relevant action without hiding unrelated groups behind tiny tabs.
    var extras=editor.find_child("AdditionalEditorTools",true,false)
    assert(extras is VBoxContainer and extras.visible)
    assert(editor.tools_tabs.item_count==6)
    for action in ["Add actor","Add scene","Props","Camera","Lock joint"]:
        assert(labels[action].is_visible_in_tree())
    editor.tools_tabs.select(3)
    editor.tools_tabs.item_selected.emit(3)
    for action in ["Connect","Disconnect","Transmit","Receive"]:
        assert(labels[action].is_visible_in_tree())
        assert(labels[action].get_parent()==editor.find_child("ConnectionTools",true,false))
    assert(not labels["Add actor"].is_visible_in_tree())
    editor.tools_tabs.select(1)
    editor.tools_tabs.item_selected.emit(1)
    for action in ["New","Open","Save","Recover","Backup ZIP"]:
        assert(labels[action].is_visible_in_tree())
    assert(not labels["Connect"].is_visible_in_tree())
    editor.tools_tabs.select(5)
    editor.tools_tabs.item_selected.emit(5)
    assert(extras.visible)
    assert(labels["Import GLB"].visible and labels["Import Object"].visible)
    editor.tools_tabs.select(2)
    editor.tools_tabs.item_selected.emit(2)
    assert(editor.actor_menu.is_visible_in_tree())
    assert(editor.prop_menu.is_visible_in_tree())
    assert(editor.actor_menu.get_parent()==editor.prop_menu.get_parent())
    editor._show_tool_group(0)
    # Collapsing both panels must really release touchable viewport space.
    editor._toggle_tools()
    editor._toggle_controls()
    await process_frame
    await process_frame
    assert(not editor.tools_scroll.visible and not editor.inspector_scroll.visible)
    assert(editor.top_panel.size.y<=60 and editor.bottom_panel.size.y<=60)
    editor._toggle_tools()
    editor._toggle_controls()
    editor._select(editor.items[2].id)
    var touch_slider=editor.scale_box.get_parent().get_parent().get_node("TouchSlider") as HSlider
    assert(touch_slider!=null and touch_slider.custom_minimum_size.y>=48)
    assert(touch_slider.get_theme_icon("grabber").get_size().x>=36)
    assert(touch_slider.min_value<=.01 and touch_slider.exp_edit)
    var prop_id: String=editor.selected_id
    var prop: Dictionary=editor._find(prop_id)
    touch_slider.value=.025
    assert(is_equal_approx(prop.node.scale.x,.025) and is_equal_approx(editor.scale_box.value,.025))
    var tiny_scene: Dictionary=editor.snapshot()
    assert(editor.restore_snapshot(tiny_scene))
    assert(is_equal_approx(editor._find(prop_id).node.scale.x,.025))
    editor._select(prop_id)
    editor.scale_box.value=1.0
    editor._place_selected_on_floor()
    print("DIRECTOR_TOUCH_SLIDERS_COLLAPSE_AND_SMALL_PROP_PASSED")
    editor._select(editor.items[0].id)
    assert(editor.actor_controls.visible and not editor.object_controls.visible and not editor.camera_controls.visible)
    editor._select(editor.items[2].id)
    assert(not editor.actor_controls.visible and editor.object_controls.visible and not editor.camera_controls.visible)
    editor._set_render_camera_selected(true)
    assert(editor.camera_controls.visible and not editor.actor_controls.visible and not editor.object_controls.visible)
    editor._select(editor.items[0].id)
    for obsolete in ["Pairing","Prepare exchange","Send shot file","Read result file","Check incoming","Preview ending","Assembly file","Start/stop shot bridge"]:
        assert(not labels.has(obsolete))
    # The approved complete prompt workspace must remain available with the
    # large inspector collapsed, and all three editors must be reachable.
    editor.controls_expanded=false
    labels["H3 prompts"].pressed.emit()
    var prompt_menu=editor.find_child("H3PromptWorkspace",true,false)
    assert(prompt_menu is PopupMenu)
    assert(prompt_menu.item_count==3)
    assert(prompt_menu.get_item_text(0).contains("six-section"))
    assert(prompt_menu.get_item_text(1).contains("individual H3"))
    assert(prompt_menu.get_item_text(2).contains("numbered shot"))
    assert(not editor.controls_expanded)
    prompt_menu.hide()
    prompt_menu.queue_free()
    # Exercise the actual toolbar callback, not just the add_actor helper.
    assert(editor.actor_menu.item_count>=3)
    editor.actor_menu.select(1)
    var toolbar_count=editor.items.size()
    editor._add_actor_from_toolbar()
    assert(editor.items.size()==toolbar_count+1)
    var toolbar_actor=editor.items.back()
    assert(toolbar_actor.kind=="actor")
    assert(toolbar_actor.preset=="slim_man")
    assert(editor._rig(toolbar_actor)!=null)
    _assert_mannequin_material(toolbar_actor)
    _check_outfits(editor,toolbar_actor)
    _check_reach(editor,toolbar_actor)
    var male_pose=editor._bone_snapshot(toolbar_actor)
    var male_transform=toolbar_actor.node.global_transform
    if not editor._pose_on_one_foot(toolbar_actor,"left"):
        push_error("Actual slim_man one-foot stance rejected; inspect rig diagnostics.")
        quit(1)
        return
    print("ACTUAL_ONE_FOOT_STANCE_SLIM_MAN_PASSED")
    assert(editor._ground_pose(toolbar_actor,true))
    assert(editor._ground_pose(toolbar_actor,false))
    editor._apply_bones(toolbar_actor,male_pose)
    toolbar_actor.node.global_transform=male_transform
    print("ACTUAL_FACE_MORPH_CHANNELS_SLIM_MAN ",FacePose.capabilities(toolbar_actor.node))
    for side in ["left","right"]:
        var marker=ContactPose.hand_marker(editor._rig(toolbar_actor),side)
        print("ACTUAL_HAND_RIG_SLIM_MAN ",side," available=",not marker.is_empty()," palm=",marker.get("palm",false))
    editor.remove_selected()
    assert(editor.items.size()==toolbar_count)
    var bed_id=editor.add_prop("Bed",Vector3(1,0,0))
    assert(not bed_id.is_empty())
    var bed_count=editor.items.size()
    var bed_actor=editor.add_actor("slim_woman",Vector3(1,0,0))
    _check_outfits(editor,editor._find(bed_actor))
    _check_reach(editor,editor._find(bed_actor))
    assert(not bed_actor.is_empty())
    assert(editor.pose_on_support(bed_actor,bed_id))
    var supported=editor._find(bed_actor)
    assert(supported.support.id==bed_id)
    assert(supported.support.mode=="lying")
    assert(supported.support.locked)
    var support_origin=supported.node.global_position
    editor.move_item(bed_id,Vector3(1.5,0,0.5))
    assert(not supported.node.global_position.is_equal_approx(support_origin))
    var support_rig=editor._rig(supported)
    assert(editor._find(bed_id).node.to_global(ContactPose.point(supported.support.anchor)).distance_to(support_rig.to_global(support_rig.get_bone_global_pose(ContactPose.pelvis(support_rig)).origin))<0.001)
    var supported_snapshot=editor.snapshot()
    assert(editor.restore_snapshot(supported_snapshot))
    assert(editor._find(bed_actor).support.id==bed_id)
    editor._select(bed_actor)
    editor.remove_selected()
    editor._select(bed_id)
    editor.remove_selected()
    assert(editor.items.size()==bed_count-1)
    var count=editor.items.size()
    var actor_id=editor.add_actor("slim_woman",Vector3(2,0,0))
    assert(not actor_id.is_empty())
    assert(editor.items.size()==count+1)
    var item=editor._find(actor_id)
    var rig=editor._rig(item)
    assert(rig!=null and rig.get_bone_count()>0)
    _assert_mannequin_material(item)
    var female_pose=editor._bone_snapshot(item)
    var female_transform=item.node.global_transform
    if not editor._pose_on_one_foot(item,"right"):
        push_error("Actual slim_woman one-foot stance rejected; inspect rig diagnostics.")
        quit(1)
        return
    print("ACTUAL_ONE_FOOT_STANCE_SLIM_WOMAN_PASSED")
    editor._apply_bones(item,female_pose)
    item.node.global_transform=female_transform
    for side in ["left","right"]:
        var marker=ContactPose.hand_marker(rig,side)
        print("ACTUAL_HAND_RIG_SLIM_WOMAN ",side," available=",not marker.is_empty()," palm=",marker.get("palm",false))
        if not marker.is_empty():
            var grip_id=editor.add_prop("Spatula",Vector3(1,0,1))
            assert(editor.attach_hand_grip(actor_id,grip_id,side,[0,0.1,0]))
            var held=editor._find(grip_id)
            assert(held.node.to_global(ContactPose.point(held.grip.anchor)).distance_to(marker.transform.origin)<0.001)
            editor._select(grip_id)
            editor.remove_selected()
    var bone=0
    var name=rig.get_bone_name(bone)
    var pose=Quaternion(Vector3(0,1,0),0.12)
    rig.set_bone_pose_rotation(bone,pose)
    rig.force_update_all_bone_transforms()
    var bones=editor._bone_snapshot(item)
    assert(bones.has(name))
    rig.set_bone_pose_rotation(bone,Quaternion.IDENTITY)
    editor._apply_bones(item,bones)
    assert(rig.get_bone_pose_rotation(bone).is_equal_approx(pose))
    # Joint-lock UI must prevent rotation changes while preserving the pose.
    editor._select(actor_id)
    editor._refresh_joint_menu()
    assert(editor.joint_menu.item_count>0)
    editor.joint_menu.select(0)
    editor._refresh_joint_controls()
    var selected=editor._selected_joint()
    assert(not selected.is_empty())
    editor._toggle_joint_lock()
    assert(editor._find(actor_id).locked_joints.has(selected.name))
    var locked_pose=rig.get_bone_pose_rotation(selected.index)
    editor.joint_rotation[0].value=45.0
    editor._apply_joint_rotation()
    assert(rig.get_bone_pose_rotation(selected.index).is_equal_approx(locked_pose))
    editor._toggle_joint_lock()
    assert(not editor._find(actor_id).locked_joints.has(selected.name))
    # A locked joint must survive a real scene snapshot/restore roundtrip.
    editor._toggle_joint_lock()
    var locked_snapshot=editor.snapshot()
    assert(editor.restore_snapshot(locked_snapshot))
    var restored_actor=editor._find(actor_id)
    assert(restored_actor.locked_joints.has(selected.name))
    editor._select(actor_id)
    editor._refresh_joint_menu()
    for menu_index in range(editor.joint_menu.item_count):
        if str(editor.joint_menu.get_item_text(menu_index))==selected.name:
            editor.joint_menu.select(menu_index)
            break
    editor._refresh_joint_controls()
    var restored_joint=editor._selected_joint()
    assert(not restored_joint.is_empty())
    assert(restored_actor.locked_joints.has(restored_joint.name))
    var before_locked_rotation=restored_joint.rig.get_bone_pose_rotation(restored_joint.index)
    editor.joint_rotation[0].value=75.0
    editor._apply_joint_rotation()
    assert(restored_joint.rig.get_bone_pose_rotation(restored_joint.index).is_equal_approx(before_locked_rotation))
    editor._toggle_joint_lock()
    # Real facial dialog transaction: edit only the selected actor, preserve
    # their physical pose and report actual morph support (including none).
    var face_before=editor._bone_snapshot(editor._find(actor_id))
    editor._select(actor_id)
    var face_button: Button
    for button in editor.find_children("*","Button",true,false):
        if button.text=="Facial expression":face_button=button
    assert(face_button!=null)
    face_button.pressed.emit()
    var face_dialog: ConfirmationDialog
    for dialog in editor.find_children("*","ConfirmationDialog",true,false):
        if dialog.title.begins_with("Facial expression"):face_dialog=dialog
    assert(face_dialog!=null)
    var expression=face_dialog.find_child("FaceExpression",true,false)
    var strength=face_dialog.find_child("FaceStrength",true,false)
    var jaw=face_dialog.find_child("FaceJaw",true,false)
    var tongue=face_dialog.find_child("FaceTongue",true,false)
    assert(expression!=null and strength!=null and jaw!=null and tongue!=null)
    expression.select(1)
    expression.item_selected.emit(1)
    strength.value=65
    jaw.value=35
    tongue.value=20
    assert(not editor._find(actor_id).has("face")) # preview alone doesn't commit
    face_dialog.confirmed.emit()
    await process_frame
    var applied_face=editor._find(actor_id).face.duplicate(true)
    assert(applied_face.expression=="smile" and is_equal_approx(applied_face.strength,0.65))
    assert(is_equal_approx(applied_face.jaw_open,0.35) and is_equal_approx(applied_face.tongue_out,0.2))
    assert(editor._bone_snapshot(editor._find(actor_id))==face_before)
    for actor in editor.items:
        if actor.id!=actor_id:assert(not actor.has("face"))
    print("ACTUAL_FACE_MORPH_CHANNELS ",FacePose.capabilities(editor._find(actor_id).node))
    # Cancelling a second facial edit must preserve the previously saved state.
    face_button.pressed.emit()
    face_dialog=null
    for dialog in editor.find_children("*","ConfirmationDialog",true,false):
        if dialog.title.begins_with("Facial expression"):face_dialog=dialog
    assert(face_dialog!=null)
    face_dialog.find_child("FaceJaw",true,false).value=90
    face_dialog.canceled.emit()
    await process_frame
    assert(editor._find(actor_id).face==applied_face)
    var face_snapshot=editor.snapshot()
    var invalid_face=face_snapshot.duplicate(true)
    for row in invalid_face.items:
        if row.id==actor_id:row.face.tongue_out=2
    assert(not editor.restore_snapshot(invalid_face))
    assert(editor._find(actor_id).face==applied_face)
    assert(editor.restore_snapshot(face_snapshot))
    assert(editor._find(actor_id).face==applied_face)
    # Scene switching must preserve each shot's stored boundary.
    var first=editor.snapshot()
    assert(editor.timeline.append_shot(first,true)==0)
    editor.move_item(actor_id,Vector3(3,0,0))
    var second=editor.snapshot()
    assert(editor.timeline.append_shot(second,true)==1)
    editor.shot_index=1
    editor._load_boundary("start")
    assert(editor._find(actor_id).node.position.is_equal_approx(Vector3(3,0,0)))
    editor.shot_index=0
    editor._load_boundary("start")
    # Execute the real shot-calendar action on two rigged actors, not just
    # the standalone text parser. Both bodies must change independently.
    var scoped_actors=editor._pose_actor_scope()
    assert(scoped_actors.size()>=2)
    var first_actor=editor._find(str(scoped_actors[0].id))
    var second_actor=editor._find(str(scoped_actors[1].id))
    var pose_before_a=editor._bone_snapshot(first_actor)
    var pose_before_b=editor._bone_snapshot(second_actor)
    var prior_action=editor.timeline.shots[0].action
    editor.action_field.text="S1 raise left arm; S2 raise right arm"
    editor._pose_from_shot_text()
    assert(editor._bone_snapshot(first_actor)!=pose_before_a)
    assert(editor._bone_snapshot(second_actor)!=pose_before_b)
    editor._apply_bones(first_actor,pose_before_a)
    editor._apply_bones(second_actor,pose_before_b)
    editor._select(second_actor.id)
    # Selection can reload the stored shot boundary; compare against the
    # actual post-selection pose rather than a stale pre-selection snapshot.
    pose_before_a=editor._bone_snapshot(editor._find(str(scoped_actors[0].id)))
    pose_before_b=editor._bone_snapshot(editor._find(str(scoped_actors[1].id)))
    editor.action_field.text="S1 raise left arm"
    editor._pose_from_shot_text()
    assert(editor._bone_snapshot(first_actor)!=pose_before_a)
    assert(editor._bone_snapshot(second_actor)==pose_before_b)
    editor._apply_bones(first_actor,pose_before_a)
    # Compare the unknown-subject rejection to the actual restored rig state.
    # Applying bone rotations may normalize quaternions during restoration.
    pose_before_a=editor._bone_snapshot(first_actor)
    pose_before_b=editor._bone_snapshot(second_actor)
    editor.action_field.text="S1 raise left arm; S99 raise right arm"
    editor._pose_from_shot_text()
    assert(editor._bone_snapshot(first_actor)==pose_before_a)
    assert(editor._bone_snapshot(second_actor)==pose_before_b)
    editor.action_field.text=prior_action
    print("ACTUAL_MULTI_ACTOR_SHOT_POSE_PASSED")
    assert(editor._find(actor_id).node.position.is_equal_approx(Vector3(2,0,0)))
    assert(editor._find(actor_id).face==applied_face)
    assert(editor.timeline.wire_dict().shots[0].action.contains("jaw open 35%"))
    var before=editor.snapshot()
    assert(editor.save_scene())
    var saved=editor._read_saved_project(editor.SAVE_FILE)
    assert(not saved.is_empty())
    assert(saved.scene.items.size()==editor.items.size())
    # A corrupt latest save must not overwrite the last known-good backup.
    assert(editor.save_scene())
    var backup=editor.SAVE_FILE+".bak"
    assert(editor._read_saved_project(backup).size()>0)
    var corrupt=FileAccess.open(editor.SAVE_FILE,FileAccess.WRITE)
    assert(corrupt!=null)
    corrupt.store_string("{invalid director json")
    corrupt.close()
    assert(editor._read_saved_project(editor.SAVE_FILE).is_empty())
    editor.load_scene()
    assert(editor._read_saved_project(backup).size()>0)
    assert(editor.items.size()==count+1)
    # Both shared recovery slots can fail independently of the per-project
    # copy. Recover the same actors, timeline and soundtrack from that copy.
    var independent=editor._project_save_path()
    assert(not editor._read_saved_project(independent).is_empty())
    var expected_timeline=editor.timeline.to_dict()
    var expected_scene=editor.snapshot()
    var expected_music=editor.soundtrack_path
    for broken_path in [editor.SAVE_FILE,backup]:
        var broken=FileAccess.open(broken_path,FileAccess.WRITE)
        assert(broken!=null)
        broken.store_string("{invalid director json")
        broken.close()
    assert(editor._read_saved_project(editor.SAVE_FILE).is_empty())
    assert(editor._read_saved_project(backup).is_empty())
    editor.load_scene()
    assert(editor.timeline.to_dict()==expected_timeline)
    assert(editor.snapshot()==expected_scene)
    assert(editor.soundtrack_path==expected_music)
    # Opening a saved project via the native picker must update the latest
    # recovery slot; otherwise Android restart reopens the previous project.
    editor._load_project_path(independent)
    assert(not editor._read_saved_project(editor.SAVE_FILE).is_empty())
    # Disk JSON returns floating-point numbers for integer-valued fields,
    # whereas the recovered editor normalizes typed counters and keyframes.
    assert(Exchange.same_wire_payload(editor._read_saved_project(editor.SAVE_FILE).timeline,expected_timeline))
    assert(Exchange.same_wire_payload(editor._read_saved_project(editor._project_save_path()).timeline,expected_timeline))
    assert(editor.restore_snapshot(before))
    assert(editor.items.size()==count+1)
    assert(editor._find(actor_id).size()>0)
    assert(editor._rig(editor._find(actor_id))!=null)
    # Exercise the real checkpoint correction control and durable commit path.
    # Both independent scenes have previous results; only the selected one
    # is revised, while the old original and previously completed clip remain.
    editor.shot_index=0
    editor._refresh_shots()
    # Map two actors through the real dialog, preserving the scene and raw text.
    var before_dialogue=editor.timeline.shots[0].duplicate(true)
    var speaker_options=editor.timeline.shot_speakers(0)
    assert(speaker_options.size()>=2)
    editor.dialogue_field.text="Legacy dialogue note"
    var map_button: Button
    for button in editor.find_children("*","Button",true,false):
        if button.text=="Map dialogue speakers":map_button=button
    assert(map_button!=null)
    map_button.pressed.emit()
    var map_dialog: ConfirmationDialog
    for dialog in editor.find_children("*","ConfirmationDialog",true,false):
        if dialog.title.begins_with("Dialogue speakers"):map_dialog=dialog
    assert(map_dialog!=null)
    var speaker_menu=map_dialog.find_child("DialogueSpeaker",true,false)
    var dialogue_words=map_dialog.find_child("DialogueWords",true,false)
    var dialogue_rows=map_dialog.find_child("DialogueLines",true,false)
    assert(speaker_menu!=null and dialogue_words!=null and dialogue_rows!=null)
    var add_line: Button
    var move_up: Button
    for button in map_dialog.find_children("*","Button",true,false):
        if button.text=="Add line":add_line=button
        if button.text=="Move up":move_up=button
    assert(add_line!=null and move_up!=null)
    speaker_menu.select(1)
    dialogue_words.text="Second actor's words"
    add_line.pressed.emit()
    speaker_menu.select(0)
    dialogue_words.text="First actor's words"
    add_line.pressed.emit()
    move_up.pressed.emit()
    assert(dialogue_rows.item_count==2)
    map_dialog.confirmed.emit()
    await process_frame
    var mapped=editor.timeline.shots[0]
    assert(mapped.dialogue_lines[0].actor_id==speaker_options[0].actor_id)
    assert(mapped.dialogue_lines[1].actor_id==speaker_options[1].actor_id)
    assert(mapped.dialogue=="Legacy dialogue note")
    assert(mapped.start==before_dialogue.start and mapped.end==before_dialogue.end and mapped.keyframes==before_dialogue.keyframes and mapped.camera==before_dialogue.camera)
    assert(editor.timeline.wire_dict().shots[0].dialogue.contains("First actor's words"))
    editor.action_field.text="Fresh calendar action."
    labels["H3 sections"].pressed.emit()
    await process_frame
    var sections=editor.get_child(-1)
    assert(sections is AcceptDialog)
    var details=sections.find_child("detailed_description",true,false)
    assert(details.text.contains("Fresh calendar action.") and details.text.contains("[Shot 2]"))
    var section_save=null
    for button in sections.find_children("*","Button",true,false):
        if button.text=="Save section changes":section_save=button
    assert(section_save!=null)
    details.text="[Shot 1]\nCamera: Tight frame"
    section_save.pressed.emit()
    assert(editor.camera_field.text=="Tight frame" and editor.action_field.text=="Fresh calendar action.")
    assert(details.text.contains("[Shot 2]") and details.text.contains("Fresh calendar action."))
    assert(mapped.dialogue_lines.size()==2 and mapped.start==before_dialogue.start)
    sections.confirmed.emit()
    await process_frame
    # A calendar move keeps the edited shot selected and preserves active text,
    # physical captures, mapped actor identity and later shots.
    editor.action_field.text="Edited before move."
    var check_second=editor.timeline.shots[1].duplicate(true)
    labels["Move later"].pressed.emit()
    assert(editor.shot_index==1 and editor.shot_menu.selected==1)
    assert(editor.action_field.text=="Edited before move.")
    assert(editor.timeline.shots[1].dialogue_lines==mapped.dialogue_lines)
    assert(editor.timeline.shots[1].start==mapped.start)
    labels["Move earlier"].pressed.emit()
    assert(editor.shot_index==0 and editor.timeline.shots[1]==check_second)
    # The same compiled wire dialogue is used for immutable checkpoint requests.
    editor._exchange_prepare()
    assert(not editor.exchange_manifest.is_empty())
    var checkpoint=editor.exchange_manifest.duplicate(true)
    var pending_order=editor.timeline.to_dict()
    var generating=checkpoint.duplicate(true)
    assert(Exchange.mark_generating(generating,0))
    assert(Exchange.save_manifest(generating,editor._project_manifest_path()))
    # The in-memory checkpoint is stale. Then load the active revision and
    # verify it remains protected even before its queue entry appears.
    labels["Move later"].pressed.emit()
    assert(editor.shot_index==0 and editor.timeline.to_dict()==pending_order)
    editor.exchange_manifest=generating
    labels["Move later"].pressed.emit()
    assert(editor.shot_index==0 and editor.timeline.to_dict()==pending_order)
    assert(Exchange.save_manifest(checkpoint,editor._project_manifest_path()))
    editor.exchange_manifest=checkpoint.duplicate(true)
    # Cached telemetry is only a last report; another project or old revision
    # must never display as this project's live shot progress.
    var report={"project_id":editor.project_id,"shot_id":checkpoint.shots[0].shot_id,"revision":checkpoint.shots[0].revision,"status":"rendering","progress_percent":23}
    editor.director_bridge.control_state={"RENDER_STATUS_BY_PROJECT":{"wrong_project":{"project_id":"wrong_project","shot_id":"shot_1","revision":1,"status":"rendering","progress_percent":89}}}
    editor._refresh_bridge_status()
    assert(not editor.bridge_status_label.text.contains("89%"))
    editor.director_bridge.control_state.RENDER_STATUS_BY_PROJECT[editor.project_id]=report
    editor._refresh_bridge_status()
    assert(editor.bridge_status_label.text.contains("Last phone report"))
    assert(editor.bridge_status_label.text.contains("23%"))
    assert(editor.bridge_status_label.text.contains("Shot 1 of "+str(checkpoint.shots.size())))
    report.status="cooling"
    editor._refresh_bridge_status()
    assert(editor.bridge_status_label.text.contains("Cooling battery"))
    report.status="battery_hold"
    editor._refresh_bridge_status()
    assert(editor.bridge_status_label.text.contains("Battery hold"))
    assert(editor.bridge_status_label.text.contains("23%"))
    report.revision+=1
    editor._refresh_bridge_status()
    assert(not editor.bridge_status_label.text.contains("23%"))
    assert(editor.bridge_status_label.text.contains("does not match"))
    editor.director_bridge.control_state={}
    for shot_i in range(checkpoint.shots.size()):
        var record=checkpoint.shots[shot_i]
        var request=Exchange.shot_ready(checkpoint,editor.timeline.wire_dict(),shot_i,{})
        assert(editor._exchange_save_original(editor._exchange_original_request_path(record),request))
        assert(Exchange.mark_generating(checkpoint,shot_i))
        var response={"type":"SHOT_COMPLETE","version":1,"project_id":editor.project_id,"shot_id":record.shot_id,"revision":record.revision,"clip_uri":"phone://"+record.shot_id,"ending_frames":["user://"+record.shot_id+".png"]}
        assert(Exchange.accept_complete(checkpoint,response))
        assert(Exchange.approve_shot(checkpoint,shot_i))
    assert(Exchange.save_manifest(checkpoint,editor._project_manifest_path()))
    editor.exchange_manifest=checkpoint
    var frozen=editor.timeline.to_dict()
    labels["Move later"].pressed.emit()
    assert(editor.shot_index==0 and editor.timeline.to_dict()==frozen)
    assert(editor.exchange_manifest==checkpoint)
    editor.action_field.text="Corrected shot action"
    editor._commit_fields()
    var revision_plan=editor._exchange_revision_plan(0)
    assert(not revision_plan.is_empty() and revision_plan.scope==[0])
    var revision_button: Button
    for button in editor.find_children("*","Button",true,false):
        if button.text=="Revise checkpoint":revision_button=button
    assert(revision_button!=null)
    revision_button.pressed.emit()
    var revision_dialog: ConfirmationDialog
    for dialog in editor.find_children("*","ConfirmationDialog",true,false):
        if dialog.title=="Revise checkpoint":revision_dialog=dialog
    assert(revision_dialog!=null)
    revision_dialog.confirmed.emit()
    await process_frame
    var revised=Exchange.load_manifest(editor._project_manifest_path())
    assert(revised.shots[0].revision==2 and revised.shots[0].status=="pending")
    assert(revised.shots[0].history[0].clip_uri=="phone://shot_0001")
    assert(revised.shots[1].revision==1 and revised.shots[1].status=="approved")
    assert(FileAccess.file_exists(editor._exchange_original_request_path(checkpoint.shots[0])))
    assert(editor._exchange_require_manifest())
    assert(editor.shot_menu.get_item_text(0).contains("r2 pending"))
    editor.dialogue_field.text="Unsaved speaker dialogue"
    editor._refresh_shot_status_labels()
    assert(editor.dialogue_field.text=="Unsaved speaker dialogue")
    editor._connect_bridge()
    assert(editor.bridge_wanted)
    assert(not editor.wifi_direct_ready)
    editor.bridge_token="old-token"
    editor._disconnect_bridge()
    assert(not editor.bridge_wanted and not editor.wifi_direct_wanted)
    assert(not editor.wifi_direct_ready and editor.wifi_direct_address.is_empty())
    assert(editor.bridge_token.is_empty() and not editor.bridge_pairing_requested)
    editor._wifi_direct_group_ready("127.0.0.1",true) # delayed Android callback
    assert(not editor.wifi_direct_ready and not editor.director_bridge.server.is_listening())
    # Same native signal and method surface as the Android plugin; verify
    # that Connect starts the private server and no Wi-Fi group is needed.
    var bluetooth=BluetoothDouble.new()
    editor.wifi_direct=bluetooth
    bluetooth.bluetooth_ready.connect(editor._bluetooth_ready)
    editor._start_bluetooth_listener(false)
    assert(editor.bridge_wanted and editor.wifi_direct_ready)
    assert(bluetooth.listens==1 and bluetooth.choices==0)
    assert(not editor.wifi_direct_wanted and editor.wifi_direct_address.is_empty())
    assert(editor.director_bridge.server.is_listening() and bluetooth.token==editor.bridge_token)
    assert(bluetooth.token.length()==48)
    var original_session=editor.bridge_token
    editor._connect_bridge()
    assert(bluetooth.choices==1 and bluetooth.listens==1)
    assert(editor.bridge_token==original_session and bluetooth.token==original_session)
    editor._disconnect_bridge()
    assert(bluetooth.stopped and not editor.director_bridge.server.is_listening() and editor.bridge_token.is_empty())
    editor.wifi_direct=null
    # Opening registration must move actual imported rig roots and camera,
    # not merely store inferred metadata. Preserve real furniture contact.
    editor._new_project()
    var left_id=editor.add_actor("slim_man",Vector3(-1,0,0),"scene_left","Left subject")
    var right_id=editor.add_actor("slim_woman",Vector3(1,0,0),"scene_right","Right subject")
    var opening_bed_id=editor.add_prop("Bed",Vector3(0,0,0),"opening_bed","Bed")
    assert(editor.pose_on_support(right_id,opening_bed_id))
    var original_bed=editor._find(opening_bed_id).node.global_position
    var original_view=editor.render_camera.global_position
    var left_points={11:Vector2(.21,.23),12:Vector2(.29,.23),13:Vector2(.17,.30),14:Vector2(.31,.32),15:Vector2(.15,.16),16:Vector2(.33,.43),23:Vector2(.22,.46),24:Vector2(.28,.46),25:Vector2(.22,.65),26:Vector2(.28,.65),27:Vector2(.22,.82),28:Vector2(.28,.82)}
    var right_points={11:Vector2(.52,.42),12:Vector2(.52,.49),13:Vector2(.55,.37),14:Vector2(.55,.53),15:Vector2(.62,.35),16:Vector2(.63,.55),23:Vector2(.71,.42),24:Vector2(.71,.49),25:Vector2(.79,.42),26:Vector2(.79,.49),27:Vector2(.91,.42),28:Vector2(.91,.49)}
    var assignments=editor._opening_subject_assignments(editor._pose_actor_scope(),[right_points,left_points])
    assert(assignments.size()==2)
    assert(editor._register_opening_composition(assignments,[right_points,left_points],{"width":1024,"height":1024}))
    var opening_right=editor._find(right_id)
    var opening_bed=editor._find(opening_bed_id)
    assert(opening_right.support.id==opening_bed_id and opening_right.support.mode=="lying")
    var opening_rig=editor._rig(opening_right)
    var opening_pelvis=opening_rig.to_global(opening_rig.get_bone_global_pose(ContactPose.pelvis(opening_rig)).origin)
    assert(opening_pelvis.distance_to(opening_bed.node.to_global(ContactPose.point(opening_right.support.anchor)))<.003)
    assert(opening_bed.node.global_position!=original_bed and editor.render_camera.global_position!=original_view)
    assert(editor._find(left_id).get("reference","").is_empty() and opening_right.get("reference","").is_empty())
    assert(editor.timeline.valid_capture(editor.snapshot()))
    print("DIRECTOR_ACTUAL_RIG_OPENING_FURNITURE_AND_CAMERA_PASSED")
    print("DIRECTOR_BLUETOOTH_EDITOR_CONNECT_PASSED")
    print("DIRECTOR_EDITOR_INTEGRATION_PASSED")
    editor.queue_free()
    quit(0)

