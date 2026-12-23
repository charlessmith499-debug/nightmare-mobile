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
    print("CHOREOGRAPHY_PLAN_TESTS_PASSED")
    quit(0)
