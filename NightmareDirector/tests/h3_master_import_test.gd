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
    print("H3_MASTER_IMPORT_TESTS_PASSED")
    quit(0)
