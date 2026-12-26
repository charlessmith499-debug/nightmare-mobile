extends SceneTree
const Import=preload("res://h3_prompt_import.gd")
const Timeline=preload("res://shot_timeline.gd")
func _initialize():
    var raw="subject_definitions:\nS1 is Alice.\n\nsummary:\nA dance.\n\nretention_analysis:\nReference 1 controls Alice.\n\ndetailed_description:\n[Shot 1]\nAlice steps left.\nCamera: Wide.\n[Shot 2]\nAlice spins.\nSound: Footsteps.\n\noverall_soundscape:\nWind.\n\nnon_diegetic_music:\nOne tango track."
    var scene={"items":[]}
    var timeline=Timeline.new()
    var result=Import.apply(timeline,raw,scene)
    assert(result.ok)
    assert(result.sections.size()==6)
    assert(timeline.shots.size()==2)
    assert(timeline.shots[0].camera=="Wide.")
    assert(timeline.shots[1].sound=="Footsteps.")
    assert(timeline.prompt_sections.retention_analysis=="Reference 1 controls Alice.")
    assert(timeline.compile_prompt().contains("S1 is Alice."))
    var key={"frame":27,"scene":scene,"guide":"guide.png","note":"Hold"}
    timeline.shots[0].keyframes.append(key)
    var partial=Import.apply(timeline,"summary:\nA new dance.",scene)
    assert(partial.ok)
    assert(timeline.summary=="A new dance.")
    assert(timeline.shots.size()==2)
    assert(timeline.shots[0].keyframes.size()==1)
    assert(timeline.original_pasted_text==raw)
    var loaded=Timeline.new()
    assert(loaded.from_dict(timeline.to_dict()))
    assert(loaded.prompt_sections.subject_definitions=="S1 is Alice.")
    assert(loaded.original_pasted_text==raw)
    assert(loaded.compile_prompt().contains("A new dance."))
    var before_invalid=timeline.to_dict()
    for invalid in [
        "detailed_description:\n[Shot 1]\nFirst.\n[Shot 1]\nDuplicate.",
        "detailed_description:\n[Shot 2]\nMissing first.",
        "detailed_description:\n[Shot 1]\nFirst.\n[Shot 3]\nSkipped second."
    ]:
        var rejected=Import.apply(timeline,invalid,scene)
        assert(not rejected.ok)
        assert(timeline.to_dict()==before_invalid)
    var colon=Timeline.new()
    assert(Import.apply(colon,"detailed_description:\nShot 1:\nStep left.\nShot 2:\nTurn right.",scene).ok)
    assert(colon.shots.size()==2)
    assert(colon.shots[0].action=="Step left.")
    assert(colon.shots[1].action=="Turn right.")
    var colon_before=colon.to_dict()
    assert(not Import.apply(colon,"detailed_description:\nShot 1:\nFirst.\nShot 1:\nDuplicate.",scene).ok)
    assert(colon.to_dict()==colon_before)
    # Updating one master section must not erase existing shot pose data.
    assert(Import.apply(colon,"overall_soundscape:\nQuiet footsteps.",scene).ok)
    assert(colon.shots.size()==2)
    assert(colon.shots[1].action=="Turn right.")
    assert(colon.ambience=="Quiet footsteps.")
    var retained=Timeline.new()
    assert(Import.apply(retained,"detailed_description:\n[Shot 1]\nStep.\nCamera: Full body.\nDialogue: S1 says hello.\nSound: Shoes.\n[Shot 2]\nSpin.\nTransition: cut\nCamera: Wide.",scene).ok)
    retained.shots[0].start_guide="start.png"
    retained.shots[0].end_guide="end.png"
    retained.shots[0].keyframes=[{"frame":20,"scene":scene,"guide":"middle.png","note":"Hold"}]
    var saved_start=retained.shots[0].start.duplicate(true)
    assert(Import.apply(retained,"detailed_description:\n[Shot 1]\nStep slower.\n[Shot 2]\nSpin faster.",scene).ok)
    assert(retained.shots[0].action=="Step slower.")
    assert(retained.shots[0].camera=="Full body.")
    assert(retained.shots[0].dialogue=="S1 says hello.")
    assert(retained.shots[0].sound=="Shoes.")
    assert(retained.shots[0].start==saved_start)
    assert(retained.shots[0].start_guide=="start.png")
    assert(retained.shots[0].end_guide=="end.png")
    assert(retained.shots[0].keyframes[0].guide=="middle.png")
    assert(retained.shots[1].transition=="cut")
    assert(retained.shots[1].camera=="Wide.")
    assert(Import.apply(retained,"summary:\nNew summary.",scene).ok)
    assert(retained.shots[0].dialogue=="S1 says hello.")
    assert(retained.summary=="New summary.")
    var before_bad_transition=retained.to_dict()
    for bad in ["uncut", "crossfade", "cut to continuous", ""]:
        var bad_prompt="detailed_description:\n[Shot 1]\nChange.\n[Shot 2]\nTurn.\nTransition: "+bad
        assert(not Import.apply(retained,bad_prompt,scene).ok)
        assert(retained.to_dict()==before_bad_transition)
    assert(Import.apply(retained,"detailed_description:\n[Shot 1]\nStep again.\n[Shot 2]\nSpin again.\nTransition: continuous",scene).ok)
    assert(retained.shots[1].transition=="continuous")
    assert(retained.shots[1].start==retained.shots[0].end)
    var actor_scene={"items":[{"kind":"actor","id":"actor_a","subject":"Kim"}]}
    var edits=Timeline.new()
    assert(Import.apply(edits,raw,actor_scene).ok)
    assert(edits.set_boundary(0,"start",actor_scene,"first.png"))
    assert(edits.set_boundary(0,"end",actor_scene,"last.png"))
    assert(edits.set_keyframe(0,15,actor_scene,"pose.png","Hold"))
    assert(edits.set_dialogue_lines(0,[{"actor_id":"actor_a","text":"Wait."}]))
    for field in ["action","camera","dialogue","sound"]:
        var expected=edits.shots.duplicate(true)
        expected[0][field]="Updated "+field
        assert(Import.apply(edits,"detailed_description:\n[Shot 1]\n"+field+": Updated "+field,scene).ok)
        assert(edits.shots==expected)
    for key_name in Import.HEADERS:
        if key_name=="detailed_description":continue
        var expected=Import.editable_sections(edits)
        var prior=edits.shots.duplicate(true)
        expected[key_name]="New "+key_name
        assert(Import.apply(edits,key_name+":\n"+expected[key_name],scene).ok)
        assert(Import.editable_sections(edits)==expected and edits.shots==prior)
    edits.shots[0].action="Camera: a prop label\nTurn."
    var current=Import.editable_sections(edits)
    assert(current.detailed_description.contains("Action: Camera: a prop label"))
    assert(current.detailed_description.contains("[Shot 2]"))
    var expected=edits.shots.duplicate(true)
    expected[1].transition="cut"
    assert(Import.apply_sections(edits,{"detailed_description":current.detailed_description.replace("Transition: continuous","Transition: cut")},scene).ok)
    assert(edits.shots==expected)
    var append="summary:\nRevised\ndetailed_description:\nShot 1:\nShot 2:\nShot 3:\nTransition: cut\nEnter."
    var before=edits.to_dict()
    assert(not Import.apply(edits,append,{"items":[],"shot_camera":"bad"}).ok)
    assert(edits.to_dict()==before)
    assert(Import.apply(edits,append,scene).ok)
    assert(edits.shots.size()==3 and edits.shots[2].start==scene and edits.shots[2].action=="Enter.")
    assert(edits.shots.slice(0,2)==expected)
    assert(loaded.from_dict(JSON.parse_string(JSON.stringify(edits.to_dict()))))
    assert(loaded.original_pasted_text==raw and loaded.shots==edits.shots)
    assert(Import.editable_sections(loaded)==Import.editable_sections(edits))
    print("H3_MASTER_IMPORT_TESTS_PASSED")
    quit(0)
