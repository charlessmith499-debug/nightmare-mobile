extends SceneTree
# Headless application integration: real scene, real actor skeleton, persistence,
# UI wiring, and safe non-Android bridge initialization. No APK or phone required.
func _initialize() -> void:
    call_deferred("_run")

func _run() -> void:
    var packed=load("res://main.tscn")
    assert(packed is PackedScene)
    var editor=packed.instantiate()
    root.add_child(editor)
    await process_frame
    await process_frame
    assert(editor.items.size()>=2)
    assert(editor.wifi_direct==null)
    assert(not editor.wifi_direct_ready)
    assert(editor.director_bridge!=null)
    var required=["New","Open","Recover","Save","Save as","Add actor","Add scene","Connect","Disconnect","Pairing"]
    var labels={}
    for button in editor.find_children("*","Button",true,false):
        labels[button.text]=true
    for name in required:
        assert(labels.has(name))
    var count=editor.items.size()
    var actor_id=editor.add_actor("slim_woman",Vector3(2,0,0))
    assert(not actor_id.is_empty())
    assert(editor.items.size()==count+1)
    var item=editor._find(actor_id)
    var rig=editor._rig(item)
    assert(rig!=null and rig.get_bone_count()>0)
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
    assert(editor._find(actor_id).node.position.is_equal_approx(Vector3(2,0,0)))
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
    assert(editor.restore_snapshot(before))
    assert(editor.items.size()==count+1)
    assert(editor._find(actor_id).size()>0)
    assert(editor._rig(editor._find(actor_id))!=null)
    editor._connect_bridge()
    assert(editor.bridge_wanted)
    assert(not editor.wifi_direct_ready)
    editor._disconnect_bridge()
    assert(not editor.bridge_wanted)
    print("DIRECTOR_EDITOR_INTEGRATION_PASSED")
    editor.queue_free()
    quit(0)
