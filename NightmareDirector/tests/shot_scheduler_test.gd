extends SceneTree
const Editor=preload("res://scene_editor.gd")
const Exchange=preload("res://shot_exchange.gd")
const Scheduler=preload("res://shot_scheduler.gd")

# No network, inference or video encoder. Only the test owns a private queue
# and supplies fixtures in place of a phone. Never ships a readiness override.
class FixtureEditor extends Editor:
    func _render_block_reason() -> String:
        return ""

func receipt(editor,index: int) -> Dictionary:
    var record=editor.exchange_manifest.shots[index]
    var folder=editor.EXCHANGE_ASSETS.path_join(editor.project_id).path_join(record.shot_id).path_join("r%d" % record.revision)
    assert(DirAccess.make_dir_recursive_absolute(ProjectSettings.globalize_path(folder))==OK)
    var clip=folder.path_join("clip.mp4")
    var file=FileAccess.open(clip,FileAccess.WRITE)
    file.store_string("Non-video test bytes for "+record.shot_id)
    file.close()
    var frame=folder.path_join("frame_000.png")
    assert(Image.create_empty(2,2,false,Image.FORMAT_RGB8).save_png(frame)==OK)
    return {"type":"SHOT_COMPLETE","version":1,"project_id":editor.project_id,"shot_id":record.shot_id,
        "revision":record.revision,"clip_uri":"phone://"+record.shot_id,"clip_path":clip,
        "clip_sha256":FileAccess.get_sha256(clip),"ending_frames":[frame]}

func _initialize():
    var production=Editor.new()
    assert(not production._render_block_reason().is_empty()) # No authenticated phone: fail closed
    production._render_project()
    assert(production.exchange_manifest.is_empty())
    production.free()
    var editor=FixtureEditor.new()
    editor.project_id=editor._new_project_id()
    editor.camera=Camera3D.new()
    editor.render_camera=Camera3D.new()
    editor.add_child(editor.camera)
    editor.add_child(editor.render_camera)
    for folder in [editor.ASSET_DIR,editor.EXCHANGE_OUTGOING]:
        assert(DirAccess.make_dir_recursive_absolute(ProjectSettings.globalize_path(folder))==OK)
    var guide=editor.ASSET_DIR.path_join(editor.project_id+".png")
    assert(Image.create_empty(2,2,false,Image.FORMAT_RGB8).save_png(guide)==OK)
    var timeline=editor.timeline
    timeline.prompt_sections.detailed_description="Old paste"
    timeline.summary="Current summary"
    timeline.music="Current instructions"
    timeline.ambience="Current soundscape"
    for i in range(3):
        assert(timeline.append_shot({"items":[]},i==2)==i)
        timeline.shots[i].start_guide=guide
        timeline.shots[i].end_guide=guide
    editor.shot_index=2
    editor._render_project()
    assert(editor.shot_index==2 and editor.exchange_manifest.shots[0].status=="generating")
    var first=editor._exchange_original_request_path(editor.exchange_manifest.shots[0])
    var original=FileAccess.get_file_as_string(first)
    var initial=JSON.parse_string(original)
    assert(initial.prompt_sections.summary=="Current summary")
    assert(initial.prompt_sections.non_diegetic_music==timeline.music)
    assert(initial.prompt_sections.overall_soundscape==timeline.ambience)
    assert(not initial.prompt_sections.has("detailed_description"))
    timeline.shots[1].action="Changed while shot one was active"
    editor.exchange_manifest=Exchange.load_manifest(editor._project_manifest_path())
    var wire=timeline.wire_dict()
    assert(Scheduler.plan(editor.exchange_manifest,wire,Scheduler.NATIVE_BLOCK).action=="blocked")
    assert(Scheduler.plan(editor.exchange_manifest,wire,"").action=="wait")
    editor._advance_schedule(true)
    assert(FileAccess.get_file_as_string(first)==original)
    editor._pause_schedule()
    var result=receipt(editor,0)
    var wrong=result.duplicate(true)
    wrong.clip_path="user://../other.mp4"
    assert(not Exchange.accept_complete(editor.exchange_manifest,wrong))
    var legacy=result.duplicate(true)
    legacy.erase("clip_path")
    legacy.erase("clip_sha256")
    var manual=editor.exchange_manifest.duplicate(true)
    assert(not Exchange.accept_complete(manual,legacy))
    manual.schedule="idle"
    assert(Exchange.accept_complete(manual,legacy))
    manual.schedule="running"
    assert(Scheduler.plan(manual,wire,"").action=="blocked")
    assert(Exchange.accept_complete(editor.exchange_manifest,result))
    assert(Exchange.accept_complete(editor.exchange_manifest,result))
    assert(editor._save_schedule(editor.exchange_manifest))
    editor._advance_schedule()
    assert(editor.exchange_manifest.shots[1].status=="pending")
    var damaged=editor.exchange_manifest.duplicate(true)
    damaged.schedule="running"
    damaged.shots[0].clip_sha256="0".repeat(64)
    assert(Scheduler.plan(damaged,wire,"").action=="blocked")
    editor._render_project()
    for i in [1,2]:
        var record=editor.exchange_manifest.shots[i]
        assert(record.status=="generating" and editor.exchange_manifest.shots[i-1].status=="approved")
        var payload=JSON.parse_string(FileAccess.get_file_as_string(editor._exchange_original_request_path(record)))
        assert(payload.shot.action==wire.shots[i].action and editor.shot_index==2)
        if i==1:assert(payload.previous_ending_frames==result.ending_frames)
        else:assert(payload.previous_ending_frames.is_empty())
        assert(not Exchange.accept_complete(editor.exchange_manifest,result))
        assert(Exchange.accept_complete(editor.exchange_manifest,receipt(editor,i)))
        assert(editor._save_schedule(editor.exchange_manifest))
        editor.exchange_manifest=Exchange.load_manifest(editor._project_manifest_path())
        editor._advance_schedule()
    var final=Exchange.load_manifest(editor._project_manifest_path())
    assert(final.assembly_status=="queued" and final.schedule=="idle")
    assert(final.assembly_id==Exchange.assembly_key(Exchange.assemble_request(final)))
    var report=editor.EXCHANGE_INCOMING.path_join("PROJECT_COMPLETE_%s.json" % final.assembly_id)
    assert(DirAccess.make_dir_recursive_absolute(ProjectSettings.globalize_path(editor.EXCHANGE_INCOMING))==OK)
    assert(editor._exchange_write_json(report,{"type":"PROJECT_COMPLETE","assembly_id":final.assembly_id,"project_id":final.project_id,"sha256":"b".repeat(64),"bytes":2000}))
    editor._exchange_poll_incoming()
    final=Exchange.load_manifest(editor._project_manifest_path())
    assert(final.assembly_status=="completed" and final.film_sha256=="b".repeat(64))
    # Completion receipts are now archived after durable checkpointing.
    # A missing inbox file is expected; never delete the processed receipt.
    assert(not FileAccess.file_exists(report))
    assert(FileAccess.file_exists(editor.EXCHANGE_PROCESSED.path_join(report.get_file())))
    var clips=Exchange.assemble_request(final).clips
    assert(clips.size()==3 and clips[0].sha256==final.shots[0].clip_sha256)
    assert(clips[0].transition=="cut" and clips[1].transition=="continuous" and clips[2].transition=="cut")
    var completed=final.shots[1]
    assert(Scheduler.verified_output(completed))
    var replacement=Image.create_empty(2,2,false,Image.FORMAT_RGB8)
    replacement.fill(Color.RED)
    assert(replacement.save_png(completed.ending_frames[0])==OK)
    assert(not Scheduler.verified_output(completed))
    assert(Scheduler.plan(final,wire,"").action=="idle")
    assert(Exchange.revise_shot(final,1,wire))
    assert(not final.has("assembly_id") and not final.has("film_sha256"))
    assert(final.shots[0].status=="approved" and final.shots[2].status=="approved")
    assert(not final.shots[1].has("clip_path") and final.shots[1].history[0].has("clip_path"))
    assert(not final.shots[1].has("ending_sha256") and final.shots[1].history[0].has("ending_sha256"))
    assert(Exchange.validate_manifest(final))
    editor.free()
    print("DIRECTOR_SHOT_SCHEDULER_TESTS_PASSED")
    quit(0)
