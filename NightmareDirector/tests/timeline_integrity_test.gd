extends SceneTree
# Editing persistence regression: rejected imports must not mutate a live timeline.
const Timeline=preload("res://shot_timeline.gd")

func _scene(x: int) -> Dictionary:
    return {"items":[{"id":"actor_1","kind":"actor","position":[x,0,0]}]}

func _initialize() -> void:
    var timeline=Timeline.new()
    assert(timeline.append_shot(_scene(0))==0)
    assert(timeline.set_boundary(0,"end",_scene(1)))
    assert(timeline.append_shot(_scene(999))==1)
    assert(timeline.shots[1].start==timeline.shots[0].end)
    assert(timeline.set_keyframe(1,10,_scene(2),"","First movement"))
    assert(timeline.set_keyframe(1,40,_scene(3),"","Second movement"))
    var baseline=timeline.to_dict()
    var invalid=baseline.duplicate(true)
    invalid.shots[1].start=_scene(999)
    assert(not timeline.from_dict(invalid))
    assert(timeline.to_dict()==baseline)
    invalid=baseline.duplicate(true)
    invalid.shots[1].keyframes[1].frame=10
    assert(not timeline.from_dict(invalid))
    assert(timeline.to_dict()==baseline)
    invalid=baseline.duplicate(true)
    invalid.shots[1].transition="unknown"
    assert(not timeline.from_dict(invalid))
    assert(timeline.to_dict()==baseline)
    for frame in [10.5,"10",null,INF,NAN]:
        invalid=baseline.duplicate(true)
        invalid.shots[1].keyframes[0].frame=frame
        assert(not timeline.from_dict(invalid))
        assert(timeline.to_dict()==baseline)
    var restored=Timeline.new()
    assert(restored.from_dict(baseline))
    assert(restored.to_dict()==baseline)
    print("TIMELINE_INTEGRITY_TESTS_PASSED")
    quit(0)
