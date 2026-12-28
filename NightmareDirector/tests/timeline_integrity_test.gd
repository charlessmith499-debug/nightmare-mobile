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
    # Invalid indices and discontinuities must never erase an opening pose.
    for pair in [[0,-1],[1,2],[0,0],[0,1]]:
        assert(not timeline.move_shot(pair[0],pair[1]))
        assert(timeline.to_dict()==baseline)
    var other={"items":[{"id":"actor_2","kind":"actor","subject":"Other"}]}
    assert(timeline.append_shot(other,true)==2)
    timeline.shots[2].action="S2 enters."
    timeline.shots[2].start_guide="opening.png"
    timeline.shots[2].end_guide="closing.png"
    timeline.shots[2].camera="Wide"
    timeline.shots[2].sound="Birds"
    timeline.original_pasted_text="Original text"
    assert(timeline.set_dialogue_lines(2,[{"actor_id":"actor_2","text":"Hello."}]))
    assert(timeline.set_keyframe(2,20,other,"wave.png","Wave"))
    var intact=timeline.shots.duplicate(true)
    assert(not timeline.move_shot(2,1))
    assert(timeline.shots==intact)
    assert(timeline.move_shot(2,0))
    intact[2].transition="continuous"
    intact[0].transition="cut"
    assert(timeline.shots==[intact[2],intact[0],intact[1]])
    assert(timeline.original_pasted_text=="Original text")
    assert(timeline.dialogue_for_shot(0).begins_with("S2 (Other)"))
    assert(restored.from_dict(JSON.parse_string(JSON.stringify(timeline.wire_dict()))))
    assert(restored.characters()[1].id=="actor_2")
    assert(restored.dialogue_for_shot(0)==timeline.dialogue_for_shot(0))
    var bad_order=restored.to_dict()
    bad_order.actor_order=["actor_2","actor_2"]
    assert(not restored.from_dict(bad_order))
    assert(restored.characters()[1].id=="actor_2")
    # Equal poses alone cannot justify overwriting a different visual guide.
    var guides=Timeline.new()
    for i in range(3):
        assert(guides.append_shot(_scene(0))==i)
        assert(guides.set_boundary(i,"end",_scene(0),"guide%d.png" % i))
    var before_move=guides.to_dict()
    assert(not guides.move_shot(1,2) and guides.to_dict()==before_move)
    # Shot editing must preserve authored timing, camera, dialogue, music
    # and intermediate pose guides when a continuous boundary is revised.
    var editorial=Timeline.new()
    var opening=_scene(0)
    var closing=_scene(1)
    assert(editorial.append_shot(opening,true)==0)
    editorial.shots[0].camera="Wide two-shot"
    editorial.shots[0].dialogue="S1: Hello"
    editorial.shots[0].sound="Footsteps"
    editorial.music="Continuous tango"
    assert(editorial.set_keyframe(0,12,opening,"intermediate.png","Turn"))
    assert(editorial.set_boundary(0,"end",closing,"end-guide.png"))
    assert(editorial.append_shot(closing)==1)
    assert(editorial.shots[1].start==closing)
    assert(editorial.shots[1].start_guide=="end-guide.png")
    var revised=_scene(2)
    assert(editorial.set_boundary(0,"end",revised,"revised-guide.png"))
    assert(editorial.shots[1].start==revised and editorial.shots[1].start_guide=="revised-guide.png")
    assert(editorial.shots[0].keyframes[0].frame==12)
    assert(editorial.shots[0].keyframes[0].guide=="intermediate.png")
    assert(editorial.shots[0].camera=="Wide two-shot")
    assert(editorial.shots[0].dialogue=="S1: Hello")
    assert(editorial.shots[0].sound=="Footsteps")
    assert(editorial.music=="Continuous tango")
    var editorial_roundtrip=Timeline.new()
    assert(editorial_roundtrip.from_dict(JSON.parse_string(JSON.stringify(editorial.to_dict()))))
    # JSON numbers are decoded as floats, including integer-valued coordinates.
    # Compare the canonical persisted representation, not Variant numeric types.
    assert(JSON.parse_string(JSON.stringify(editorial_roundtrip.to_dict()))==JSON.parse_string(JSON.stringify(editorial.to_dict())))
    print("TIMELINE_INTEGRITY_TESTS_PASSED")
    quit(0)
