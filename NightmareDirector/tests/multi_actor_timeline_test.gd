extends SceneTree
# Regression coverage for coordinated multi-actor shot data.
# This validates persistence and boundaries, not generated movement quality.
const Timeline=preload("res://shot_timeline.gd")

func _scene(x1: float, x2: float) -> Dictionary:
    return {"items":[
        {"id":"actor_1","kind":"actor","subject":"S1","position":[x1,0,0],"locked_joints":{"mixamorig:LeftHand":true}},
        {"id":"actor_2","kind":"actor","subject":"S2","position":[x2,0,0],"locked_joints":{"mixamorig:RightHand":true}}
    ]}

func _initialize() -> void:
    var timeline=Timeline.new()
    var initial=_scene(0.0,1.0)
    assert(timeline.append_shot(initial)==0)
    var midpoint=_scene(0.5,1.5)
    assert(timeline.set_keyframe(0,18,midpoint,"","Both actors retain hand contact during outbound rotation."))
    assert(timeline.set_keyframe(0,36,_scene(1.0,2.0),"","Return rotation, same handhold."))
    assert(timeline.set_boundary(0,"end",_scene(1.5,2.5)))
    assert(timeline.append_shot(_scene(99.0,99.0))==1)
    assert(timeline.shots[1].start==timeline.shots[0].end)
    assert(timeline.set_keyframe(1,24,_scene(2.0,3.0),"","Both actors move into supported dip."))
    var before=timeline.to_dict()
    var restored=Timeline.new()
    assert(restored.from_dict(before))
    assert(restored.to_dict()==before)
    assert(restored.get_keyframe(0,18).scene.items.size()==2)
    assert(restored.get_keyframe(0,18).scene.items[0].locked_joints.has("mixamorig:LeftHand"))
    assert(restored.get_keyframe(0,18).scene.items[1].locked_joints.has("mixamorig:RightHand"))
    assert(restored.shots[1].start==restored.shots[0].end)
    var prompt=restored.compile_prompt()
    assert(prompt.contains("Both actors retain hand contact during outbound rotation."))
    assert(prompt.contains("Both actors move into supported dip."))
    assert(not restored.set_keyframe(0,0,midpoint))
    assert(not restored.set_keyframe(0,Timeline.PART_FRAMES-1,midpoint))
    print("MULTI_ACTOR_TIMELINE_TESTS_PASSED")
    quit(0)
