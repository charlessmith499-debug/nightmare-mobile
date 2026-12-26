extends SceneTree
const Parser=preload("res://shot_text_parser.gd")
const Timeline=preload("res://shot_timeline.gd")
func _initialize():
    var raw="subject_definitions:\nS1 is the first actor.\n\n[Shot 1]\nS1 extends an arm.\nCamera: Track left.\nSound: Footsteps.\n\n[Shot 2]\nS1 rotates twice.\nCamera: Hold full body.\nTransition: cut\n"
    var parsed=Parser.parse(raw)
    assert(parsed.shots.size()==2)
    assert(parsed.shots[0].action=="S1 extends an arm.")
    assert(parsed.shots[0].camera=="Track left.")
    assert(parsed.shots[0].sound=="Footsteps.")
    assert(parsed.shots[1].transition=="cut")
    var timeline=Timeline.new()
    timeline.original_pasted_text=raw
    var data=timeline.to_dict()
    var loaded=Timeline.new()
    assert(loaded.from_dict(data))
    assert(loaded.original_pasted_text==raw)
    assert(Parser.parse("Single unnumbered action.").shots.size()==1)
    for invalid in ["[Shot 2]", "Shot 1:\nShot 1:", "[Shot 1]\n[Shot 3]", "[Shot 0]", "[Shot 1]\nShot X:", "[Shot 1]\nTransition: uncut"]:
        assert(Parser.parse(invalid).shots.is_empty())
    assert(Parser.parse("Intro\nShot 1:\nWalk.\nShot 2:\nBegin the specified new scene.").shots[1].transition=="cut")
    print("SHOT_TEXT_TESTS_PASSED")
    quit(0)
