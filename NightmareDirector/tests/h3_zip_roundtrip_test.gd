extends SceneTree
const Import=preload("res://h3_prompt_import.gd")
const Timeline=preload("res://shot_timeline.gd")
const Bundle=preload("res://project_bundle.gd")
func _initialize():
    var scene={"items":[],"background":""}
    var timeline=Timeline.new()
    var prompt="subject_definitions:\nS1 is Alice.\nsummary:\nA dance.\nretention_analysis:\nReference 1 defines identity.\ndetailed_description:\n[Shot 1]\nAlice steps.\nCamera: Wide.\noverall_soundscape:\nWind.\nnon_diegetic_music:\nOne continuous tango."
    assert(Import.apply(timeline,prompt,scene).ok)
    var guide="user://test_guide.png"
    var f=FileAccess.open(guide,FileAccess.WRITE)
    assert(f!=null)
    f.store_buffer(PackedByteArray([137,80,78,71,13,10,26,10]))
    f.close()
    timeline.shots[0].start_guide=guide
    timeline.shots[0].end_guide=guide
    var output="user://test_h3_project.zip"
    var result=Bundle.write(output,timeline,scene,"")
    assert(result.begins_with("Director project exported"),result)
    var zip=ZIPReader.new()
    assert(zip.open(output)==OK)
    var names=zip.get_files()
    assert("Workflow/prompt.txt" in names)
    assert("Workflow/timeline.json" in names)
    assert("Metadata/manifest.json" in names)
    var compiled=zip.read_file("Workflow/prompt.txt").get_string_from_utf8()
    assert(compiled.contains("S1 is Alice."))
    assert(compiled.contains("[Shot 1]"))
    var restored=JSON.parse_string(zip.read_file("Workflow/timeline.json").get_string_from_utf8())
    assert(restored is Dictionary)
    assert(restored.prompt_sections.retention_analysis=="Reference 1 defines identity.")
    assert(restored.original_pasted_text==prompt)
    zip.close()
    print("H3_ZIP_ROUNDTRIP_TESTS_PASSED")
    quit(0)
