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
    # Editable backups may be saved before any guide has been rendered.
    var folder="user://editable_backup_test_"+Crypto.new().generate_random_bytes(8).hex_encode()
    assert(DirAccess.make_dir_recursive_absolute(ProjectSettings.globalize_path(folder))==OK)
    var background=folder.path_join("original.png")
    var img=Image.create_empty(16,16,false,Image.FORMAT_RGB8)
    img.fill(Color.CORNFLOWER_BLUE)
    assert(img.save_png(background)==OK)
    var source_hash=FileAccess.get_sha256(background)
    var edited_scene={"schema":1,"items":[],"background":background}
    var editable=Timeline.new()
    assert(Import.apply(editable,prompt,edited_scene).ok)
    assert(editable.set_keyframe(0,27,edited_scene,background,"halfway pose"))
    editable.shots[0].end_guide=""
    assert(editable.append_shot(edited_scene,false)==1)
    editable.shots[1].action="Second unfinished shot."
    var soundtrack=folder.path_join("original.wav")
    var sound_file=FileAccess.open(soundtrack,FileAccess.WRITE)
    sound_file.store_buffer("RIFF-test-audio-fixture".to_ascii_buffer())
    sound_file.close()
    var audio_hash=FileAccess.get_sha256(soundtrack)
    var project={"schema":3,"project_id":"director_backup_original","scene":edited_scene,"timeline":editable.to_dict(),"soundtrack":soundtrack}
    var backup=folder.path_join("backup.zip")
    assert(Bundle.write_backup(backup,project)=="Editable backup saved.")
    assert(DirAccess.remove_absolute(ProjectSettings.globalize_path(background))==OK)
    assert(DirAccess.remove_absolute(ProjectSettings.globalize_path(soundtrack))==OK)
    var copy=Bundle.read_backup(backup,folder.path_join("restored"))
    assert(not copy.is_empty())
    assert(copy.project_id==project.project_id)
    assert(FileAccess.get_sha256(copy.scene.background)==source_hash)
    assert(FileAccess.get_sha256(copy.soundtrack)==audio_hash)
    assert(copy.timeline.original_pasted_text==prompt)
    assert(copy.timeline.shots.size()==2 and copy.timeline.shots[1].action=="Second unfinished shot.")
    assert(copy.timeline.shots[0].end_guide=="" and copy.timeline.shots[1].start_guide=="")
    assert(copy.timeline.shots[0].keyframes[0].frame==27 and copy.timeline.shots[0].keyframes[0].note=="halfway pose")
    assert(copy.timeline.shots[0].keyframes[0].guide==copy.scene.background)
    assert(copy.timeline.shots[0].end==copy.timeline.shots[1].start)
    assert(not Bundle.read_backup(backup,folder.path_join("restored")).is_empty())
    # A new empty project can be saved at the user's chosen location too.
    var empty={"schema":3,"project_id":"director_blank","scene":{"schema":1,"items":[]},"timeline":Timeline.new().to_dict(),"soundtrack":""}
    var blank_path=folder.path_join("empty.zip")
    assert(Bundle.write_backup(blank_path,empty)=="Editable backup saved.")
    assert(Bundle.read_backup(blank_path,folder.path_join("restored")).timeline.shots.is_empty())
    # H3 interchange and editable project formats must never be confused.
    assert(Bundle.read_backup(output,folder.path_join("restored")).is_empty())
    # Corrupted local content must not be silently reused.
    var corrupt=FileAccess.open(copy.scene.background,FileAccess.WRITE)
    corrupt.store_string("corrupt")
    corrupt.close()
    assert(Bundle.read_backup(backup,folder.path_join("restored")).is_empty())
    print("DIRECTOR_EDITABLE_BACKUP_ROUNDTRIP_PASSED")
    print("H3_ZIP_ROUNDTRIP_TESTS_PASSED")
    quit(0)
