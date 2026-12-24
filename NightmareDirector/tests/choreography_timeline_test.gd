extends SceneTree
const Timeline=preload("res://shot_timeline.gd")
const Planner=preload("res://choreography_plan.gd")
func _initialize() -> void:
    var timeline=Timeline.new()
    var scene={"items":[
        {"id":"S1","kind":"actor","position":[0.0,0.0,0.0],"rotation":[0.0,0.0,0.0]},
        {"id":"S2","kind":"actor","position":[2.0,0.0,0.0],"rotation":[0.0,0.0,0.0]}
    ]}
    var plan=Planner.plan_spin_pair("S1","S2",4,4)
    var sampled=Planner.expand_rotation_samples(plan,1,54)
    var preview=Planner.preview_root_keyframes(scene,sampled)
    var partition=Planner.partition_for_guide_budget(sampled,4,false)
    var result=timeline.append_choreography(preview,partition,"Coordinated spin",scene)
    assert(not result.has("error"))
    assert(result.total_phases==32)
    assert(timeline.shots[0].start==scene)
    assert(timeline.shots.size()==partition.groups.size())
    assert(timeline.abi114_report(false).overflow_shots.is_empty())
    for i in range(1,timeline.shots.size()):
        assert(timeline.shots[i].transition=="continuous")
        assert(timeline.shots[i].start==timeline.shots[i-1].end)
    var audit=timeline.guide_readiness_report(false)
    assert(not audit.ready)
    assert(audit.missing_guides.size()==timeline.shots.size())
    assert(audit.overflow_shots.is_empty())
    var before=timeline.to_dict()
    var invalid=partition.duplicate(true)
    invalid.groups[0].total_guides=5
    assert(timeline.append_choreography(preview,invalid).has("error"))
    assert(timeline.to_dict()==before)
    var mismatched=scene.duplicate(true)
    mismatched.items[1].position=[9.0,0.0,0.0]
    assert(timeline.append_choreography(preview,partition,"Coordinated spin",mismatched).has("error"))
    assert(timeline.to_dict()==before)
    assert(timeline.append_choreography(preview,partition).has("error"))
    assert(timeline.to_dict()==before)
    var broken=partition.duplicate(true)
    broken.groups[0].end_phase_index=99
    assert(timeline.append_choreography(preview,broken,"Coordinated spin",scene).has("error"))
    assert(timeline.to_dict()==before)
    broken=partition.duplicate(true)
    broken.groups[0].continuous=true
    assert(timeline.append_choreography(preview,broken,"Coordinated spin",scene).has("error"))
    assert(timeline.to_dict()==before)
    var saved=timeline.to_dict()
    var restored=Timeline.new()
    assert(restored.from_dict(saved))
    assert(restored.shots.size()==timeline.shots.size())
    print("CHOREOGRAPHY_TIMELINE_TESTS_PASSED")
    quit(0)
