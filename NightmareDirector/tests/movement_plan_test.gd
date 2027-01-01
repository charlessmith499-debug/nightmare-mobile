extends SceneTree
const Plan=preload("res://movement_plan.gd")
const Timeline=preload("res://shot_timeline.gd")
const Contact=preload("res://contact_pose.gd")
const Exchange=preload("res://shot_exchange.gd")

func _initialize():
    call_deferred("_run")

func _row(scene: Dictionary,id: String) -> Dictionary:
    for item in scene.items:
        if item.id==id:return item
    return {}

func _run():
    var editor=load("res://main.tscn").instantiate()
    editor.skip_project_restore=true
    root.add_child(editor)
    await process_frame
    var actor_a=editor.items[0].id
    var actor_b=editor.items[1].id
    editor._find(actor_a).subject="Lead"
    editor._find(actor_b).subject="Partner"
    var object_id=editor.add_prop("Phone",Vector3(.2,0,.6),"","Stage token")
    var other_id=editor.add_prop("Cap",Vector3(.6,0,.1),"","Costume piece")
    # The planner is actor/object-name based, not a fixed dance/candle scene.
    var start=editor.snapshot()
    assert(editor.timeline.append_shot(start,true)==0)
    assert(editor.timeline.append_shot(start,false)==1)
    assert(editor.timeline.append_shot(start,false)==2)
    editor.shot_index=0
    var shot=editor.timeline.shots[0]
    shot.action="S1 walks forward 0.4 m; then turns right 35 degrees; S1 holds Stage token in right hand; S2 wears Costume piece on left ring finger; S1 waves enthusiastically"
    shot.camera="camera dolly in 0.5 m; camera track Stage token"
    editor.timeline.shots[1].action="S1 hands Stage token to S2 left hand; S2 releases it"
    editor.timeline.shots[2].action="Keep manual pose."
    # Third shot has a deliberately saved end/key even if guide pixels are absent.
    editor.timeline.shots[2].end_authored=true
    var protected_end=editor.timeline.shots[2].end.duplicate(true)
    var protected_key=start.duplicate(true)
    assert(editor.timeline.set_keyframe(2,20,protected_key,"","manual key"))
    editor._refresh_shots()
    var original=editor.timeline.to_dict()
    var before=editor.snapshot()
    var preview=editor.preview_movement_poses(0)
    assert(not preview.has("error"),str(preview))
    assert(preview.total==6,str(preview))
    assert(preview.skipped.size()==1 and str(preview.skipped[0]).contains("waves"))
    assert(preview.samples.size()==3 and preview.samples.back().frame==55)
    assert(editor.timeline.to_dict()==original)
    assert(editor._find(object_id).get("grip",{}).is_empty())
    assert(editor._find(actor_a).node.position.is_equal_approx(Contact.point(_row(before,actor_a).position)))
    var final=preview.samples.back().scene
    var lead=_row(final,actor_a)
    var token=_row(final,object_id)
    var costume=_row(final,other_id)
    assert(absf(float(lead.position[2])-float(_row(start,actor_a).position[2])-.4)<.001)
    assert(token.grip.actor_id==actor_a and token.grip.hand=="right")
    assert(costume.wearable.actor_id==actor_b and costume.wearable.region==Contact.joint_region("LeftHandRing1"))
    assert(final.shot_camera.track==[object_id])
    assert(Contact.point(final.shot_camera.position).distance_to(Contact.point(start.shot_camera.position))>.4)
    var result=editor.timeline.plan_generated_movement(0,preview.samples,preview.skipped)
    assert(not result.has("error") and result.affected==[0,1,2])
    assert(result.shots[1].start==final and result.shots[1].end==final)
    assert(result.shots[2].start==final and result.shots[2].end==protected_end and result.shots[2].keyframes[0].scene==protected_key)
    # Exercise the actual user-facing confirmation path.
    editor._open_movement_planner()
    var dialog: ConfirmationDialog
    for candidate in editor.find_children("*","ConfirmationDialog",true,false):
        if candidate.title=="Review generated movement poses":dialog=candidate
    assert(dialog!=null)
    dialog.confirmed.emit()
    await process_frame
    final=editor.timeline.shots[0].end
    assert(editor.timeline.shots[1].start==final)
    assert(not editor.timeline.can_generate_movement(0))
    assert(not editor.timeline.can_generate_movement(2))
    assert(editor.timeline.can_generate_movement(1))
    assert(editor.timeline.abi114_report(false).overflow_shots.is_empty())
    var wire=editor.timeline.wire_dict()
    assert(wire.shots[0].action_legacy==original.shots[0].action)
    assert(wire.shots[0].action.contains("Authored movement targets") and wire.shots[0].action.contains("left ring finger, base joint"))
    var reloaded=Timeline.new()
    assert(reloaded.from_dict(JSON.parse_string(JSON.stringify(wire))))
    assert(reloaded.shots[0].action==original.shots[0].action)
    assert(Exchange.shot_ready(Exchange.new_manifest("movement",wire),wire,0,{}).shot.action==wire.shots[0].action)
    # Preview is a cancellable tool, not an overwrite of the captured poses.
    var generated=editor.timeline.to_dict()
    var first=editor.timeline.shots[0].keyframes[0]
    var middle=Plan.interpolate_scene(start,first.scene,.5,"linear")
    assert(not Contact.bound(_row(middle,object_id)))
    var middle_delta=Contact.point(_row(middle,actor_a).position)-Contact.point(_row(start,actor_a).position)
    assert(absf(middle_delta.z-.2)<.001)
    assert(Contact.point(_row(Plan.interpolate_scene(start,first.scene,.5,"hold"),actor_a).position).is_equal_approx(Contact.point(_row(start,actor_a).position)))
    editor.pose_frame.value=roundi(float(first.frame)/2)
    editor._preview_movement_between("ease_in_out")
    assert(not editor.spin_preview_base.is_empty())
    editor._cancel_spin_preview()
    assert(editor.timeline.to_dict()==generated)
    print("DIRECTOR_MOVEMENT_PREVIEW_PROTECTION_PASSED")
    # Subsequent shot starts from the exact acquired prop state and can
    # hand it off and release without replacing IDs or prior captures.
    editor.shot_index=1
    editor._refresh_shots()
    var next=editor.preview_movement_poses(1)
    assert(not next.has("error"),str(next))
    assert(next.samples.size()==2 and _row(next.samples[0].scene,object_id).grip.actor_id==actor_b)
    assert(not Contact.bound(_row(next.samples.back().scene,object_id)))
    assert(_row(next.samples.back().scene,other_id).wearable.actor_id==actor_b)
    assert(editor.timeline.shots[0].end==final)
    # Unknown actor, unsupported mechanism and explicit negation do not
    # mutate anybody; they remain as instructions for H3.
    var parsed=Plan.clauses("S99 walks left; S1 do not move; open the drawer","",editor._pose_actor_scope())
    assert(parsed[0].has("error") and parsed[1].has("error"))
    print("DIRECTOR_GENERIC_MOVEMENT_AND_CONTINUITY_PASSED")
    editor.queue_free()
    await process_frame
    quit(0)
