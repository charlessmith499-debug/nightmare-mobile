extends SceneTree
const Planner=preload("res://choreography_plan.gd")
func _initialize() -> void:
    var plan=Planner.plan_spin_pair("S1","S2",4,4)
    assert(not plan.has("error"))
    assert(plan.phases.size()==8)
    assert(plan.phases[0].phase=="outbound")
    assert(plan.phases[3].cumulative_rotation_degrees==1440)
    assert(plan.phases[4].phase=="return")
    assert(plan.phases[7].cumulative_rotation_degrees==0)
    for phase in plan.phases:
        assert(phase.contact_required and phase.weight_transfer_required)
    var assigned=Planner.assign_frames(plan,1,54)
    assert(not assigned.has("error"))
    var seen={}
    for phase in assigned.phases:
        assert(not seen.has(phase.frame))
        seen[phase.frame]=true
    assert(Planner.plan_spin_pair("S1","S1",4,4).has("error"))
    assert(Planner.assign_frames(plan,1,4).has("error"))
    var original={"items":[
        {"id":"S1","kind":"actor","position":[0.0,0.0,0.0],"rotation":[0.0,0.0,0.0],"locked_joints":{"LeftHand":true},"bones":{"LeftHand":[0,0,0]}},
        {"id":"S2","kind":"actor","position":[2.0,0.0,0.0],"rotation":[0.0,0.0,0.0],"locked_joints":{"RightHand":true},"bones":{"RightHand":[0,0,0]}}
    ]}
    var untouched=original.duplicate(true)
    var preview=Planner.preview_root_keyframes(original,assigned)
    assert(not preview.has("error"))
    assert(preview.keyframes.size()==8)
    assert(original==untouched)
    for key in preview.keyframes:
        assert(key.scene.items[0]==untouched.items[0])
        assert(key.scene.items[1].locked_joints==untouched.items[1].locked_joints)
        assert(key.scene.items[1].bones==untouched.items[1].bones)
        assert(key.requires_contact_review)
    assert(Planner.preview_root_keyframes({"items":[]},assigned).has("error"))
    var quarter=Planner.expand_rotation_samples(plan,1,54)
    assert(not quarter.has("error"))
    assert(quarter.phases.size()==32)
    assert(is_equal_approx(float(quarter.phases[0].cumulative_rotation_degrees),90.0))
    assert(is_equal_approx(float(quarter.phases[1].cumulative_rotation_degrees),180.0))
    assert(is_equal_approx(float(quarter.phases[15].cumulative_rotation_degrees),1440.0))
    assert(is_equal_approx(float(quarter.phases[31].cumulative_rotation_degrees),0.0))
    assert(is_equal_approx(float(quarter.phases[0].travel_fraction),1.0/16.0))
    assert(is_equal_approx(float(quarter.phases[15].travel_fraction),1.0))
    assert(float(quarter.phases[16].travel_fraction)<1.0)
    assert(is_equal_approx(float(quarter.phases[31].travel_fraction),0.0))
    assert(Planner.expand_rotation_samples(plan,1,20).has("error"))
    var quarter_preview=Planner.preview_root_keyframes(original,quarter)
    assert(not quarter_preview.has("error"))
    assert(quarter_preview.keyframes.size()==32)
    assert(quarter_preview.keyframes[0].scene.items[1].position!=original.items[1].position)
    assert(is_equal_approx(float(quarter_preview.keyframes[15].scene.items[1].position[0]),2.8))
    assert(is_equal_approx(float(quarter_preview.keyframes[31].scene.items[1].position[0]),2.0))
    assert(original==untouched)
    var duplicated_frames=quarter.duplicate(true)
    duplicated_frames.phases[1].frame=duplicated_frames.phases[0].frame
    assert(Planner.preview_root_keyframes(original,duplicated_frames).has("error"))
    var reverse_frames=quarter.duplicate(true)
    reverse_frames.phases[1].frame=1
    assert(Planner.preview_root_keyframes(original,reverse_frames).has("error"))
    assert(original==untouched)
    var overlapping=original.duplicate(true)
    overlapping.items[1].position=[0.0,0.0,0.0]
    assert(Planner.preview_root_keyframes(overlapping,quarter).has("error"))
    assert(original==untouched)
    var groups=Planner.partition_for_guide_budget(quarter,4,false)
    assert(not groups.has("error"))
    var phases_seen=0
    for group in groups.groups:
        assert(group.total_guides<=4 and group.timed_guides==group.phases.size()+1)
        assert(group.continuous==(phases_seen>0))
        assert(group.start_phase_index==phases_seen)
        phases_seen+=group.phases.size()
    assert(phases_seen==32)
    var with_history=Planner.partition_for_guide_budget(quarter,4,true)
    assert(not with_history.has("error"))
    phases_seen=0
    for group in with_history.groups:
        assert(group.total_guides<=4 and group.timed_guides==group.phases.size()+1)
        phases_seen+=group.phases.size()
    assert(phases_seen==32)
    assert(Planner.partition_for_guide_budget(quarter,2,true).has("error"))
    print("CHOREOGRAPHY_PLAN_TESTS_PASSED")
    quit(0)
