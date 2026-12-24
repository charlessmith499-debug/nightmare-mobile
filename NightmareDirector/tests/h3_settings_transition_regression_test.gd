extends SceneTree
const Import=preload("res://h3_prompt_import.gd")
const Timeline=preload("res://shot_timeline.gd")
const Bundle=preload("res://project_bundle.gd")

func _initialize():
    var scene={"items":[],"background":""}
    var timeline=Timeline.new()
    assert(Import.apply(timeline,"detailed_description:\n[Shot 1]\nStep.\n[Shot 2]\nSpin.\nTransition: cut",scene).ok)
    assert(timeline.shots.size()==2)
    assert(timeline.shots[1].transition=="cut")
    timeline.shots[0].end={"items":[{"id":"actor_1","kind":"actor"}],"background":""}
    timeline.shots[0].end_guide="previous_guide.png"
    timeline.shots[1].start={"items":[{"id":"actor_2","kind":"actor"}],"background":""}
    timeline.shots[1].start_guide="cut_guide.png"
    timeline.shots[1].keyframes=[{"frame":20,"scene":scene,"guide":"key.png","note":"Hold"}]
    assert(Import.apply(timeline,"detailed_description:\n[Shot 1]\nStep.\n[Shot 2]\nSpin.\nTransition: continuous",scene).ok)
    assert(timeline.shots[1].transition=="continuous")
    assert(timeline.shots[1].start==timeline.shots[0].end)
    assert(timeline.shots[1].start_guide=="previous_guide.png")
    assert(timeline.shots[1].keyframes.size()==1)
    assert(Import.apply(timeline,"detailed_description:\n[Shot 1]\nStep.\n[Shot 2]\nSpin.\nTransition: cut",scene).ok)
    assert(timeline.shots[1].transition=="cut")
    assert(timeline.shots[1].keyframes.size()==1)
    var mapped={"shots":[{"start":{"background":""},"start_guide":""}]}
    var workflow=Bundle._workflow(timeline,mapped,"",{})
    var render={}
    for node in workflow.nodes:
        if node.type=="h3.sample":render=node.params
    assert(not render.has("width"))
    assert(not render.has("height"))
    assert(not render.has("seconds"))
    assert(not render.has("fps"))
    assert(workflow.director_binding.use_current_h3_render_settings)
    assert(workflow.director_binding.required_phone_settings.size()==4)
    print("H3_SETTINGS_TRANSITION_REGRESSION_TESTS_PASSED")
    quit(0)
