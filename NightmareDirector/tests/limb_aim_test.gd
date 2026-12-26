extends SceneTree
# Headless regression for Director's rest-relative bone aiming.
# Run: godot --headless --path NightmareDirector --script res://tests/limb_aim_test.gd
const Editor=preload("res://scene_editor.gd")

func _initialize() -> void:
    call_deferred("_run")

func _run() -> void:
    var editor=Editor.new()
    var rig=Skeleton3D.new()
    root.add_child(rig)
    rig.add_bone("upperarm01.L")
    rig.add_bone("lowerarm01.L")
    rig.set_bone_parent(1,0)
    # Non-identity rest orientation catches incorrect pose/rest composition.
    rig.set_bone_rest(0,Transform3D(Basis(Vector3.FORWARD,deg_to_rad(30.0)),Vector3.ZERO))
    rig.set_bone_rest(1,Transform3D(Basis.IDENTITY,Vector3(0,-1,0)))
    rig.reset_bone_poses()
    rig.force_update_all_bone_transforms()
    editor._aim_segment(rig,"upperarm01.L","lowerarm01.L",Vector3.LEFT)
    rig.force_update_all_bone_transforms()
    var parent_pos=rig.get_bone_global_pose(0).origin
    var child_pos=rig.get_bone_global_pose(1).origin
    var actual=(child_pos-parent_pos).normalized()
    assert(actual.dot(Vector3.LEFT)>0.98,"Arm did not aim left with rotated rest basis")
    # Reaiming must not accumulate drift.
    editor._aim_segment(rig,"upperarm01.L","lowerarm01.L",Vector3.UP)
    rig.force_update_all_bone_transforms()
    parent_pos=rig.get_bone_global_pose(0).origin
    child_pos=rig.get_bone_global_pose(1).origin
    actual=(child_pos-parent_pos).normalized()
    assert(actual.dot(Vector3.UP)>0.98,"Arm did not reaim upward")
    print("LIMB_AIM_TESTS_PASSED")
    editor.free()
    rig.free()
    quit(0)
