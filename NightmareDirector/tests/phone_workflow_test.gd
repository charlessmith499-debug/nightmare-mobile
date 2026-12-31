extends SceneTree
const Importer=preload("res://phone_workflow.gd")
const Timeline=preload("res://shot_timeline.gd")
const Bridge=preload("res://director_tcp_bridge.gd")
const Bundle=preload("res://project_bundle.gd")

func _initialize():
    call_deferred("_run")

func _run():
    # Actual WorkflowIo format 2, native H3 port bindings, including inline
    # markers produced by the phone's H3Prompt builder.
    var prompt="subject_definitions:\nS1: dancer\nsummary:\nDance in the snow.\nretention_analysis:\nPicture 1: preserve identity.\ndetailed_description:\nThe target video lasts 4.6 seconds.\n[Shot 1] Turn left.\nCamera: Full body\n[Shot 2] Return.\nDialogue: Hello\noverall_soundscape:\nSnowy wind\nnon_diegetic_music:\nTango"
    var graph={"format":2,"requires":[],"nodes":[
        {"id":"prompt","type":"core.prompt","params":{"prompt":prompt,"negative":""},"inputs":{},"x":0,"y":0},
        {"id":"ref","type":"core.image","params":{"uri":"/phone/private/ref.png"},"inputs":{},"x":0,"y":200},
        {"id":"environment","type":"core.image","params":{"uri":"/phone/private/environment.png"},"inputs":{},"x":0,"y":400},
        {"id":"video","type":"h3.sample","params":{"width":"640","height":"384","seconds":"2.3","seed":"99","parts":"2"},"inputs":{"prompt":"prompt:prompt","reference":"ref:image","reference_environment":"environment:image"},"x":400,"y":0},
        {"id":"output","type":"core.output","params":{},"inputs":{"media":"video:video"},"x":700,"y":0}]}
    assert(Importer.describe(graph).prompt==prompt)
    var image=Image.create_empty(64,64,false,Image.FORMAT_RGBA8)
    image.fill(Color.BLUE)
    var bytes=image.save_png_to_buffer()
    var packet={"version":1,"id":"0123456789abcdef0123456789abcdef","name":"Saved tango","graph":graph,"images":[{"node":"ref","base64":Marshalls.raw_to_base64(bytes),"sha256":Importer.digest(bytes)},{"node":"environment","base64":Marshalls.raw_to_base64(bytes),"sha256":Importer.digest(bytes)}],"missing":[]}
    assert(Importer.validate_envelope(packet))
    assert(Importer.validate_envelope(JSON.parse_string(JSON.stringify(packet))))
    var bad=packet.duplicate(true);bad.images[0].sha256="wrong"
    assert(not Importer.validate_envelope(bad))
    var editor=load("res://main.tscn").instantiate()
    editor.skip_project_restore=true
    root.add_child(editor)
    await process_frame
    editor.exchange_poll.stop()
    assert(editor.items.size()==3)
    var original_id: String=editor.project_id
    var bridge=Bridge.new()
    bridge.incoming_dir=editor.EXCHANGE_INCOMING
    bridge.processed_dir=editor.EXCHANGE_PROCESSED
    var name="PHONE_WORKFLOW_"+packet.id+".json"
    for folder in [bridge.incoming_dir,bridge.processed_dir]:DirAccess.remove_absolute(folder.path_join(name))
    assert(bridge._receive_phone_workflow(packet).type=="ACK")
    assert(bridge._receive_phone_workflow(packet).type=="ACK")
    editor._exchange_poll_incoming()
    assert(editor.project_id==original_id and editor.items.size()==3)
    editor._receive_from_phone()
    print("IMPORT STATUS ",editor.status.text)
    assert(editor.project_id!=original_id and editor.items.is_empty())
    assert(editor.timeline.shots.size()==2)
    assert(editor.timeline.shots[0].action=="Turn left.")
    assert(editor.timeline.shots[0].camera=="Full body")
    assert(editor.timeline.shots[1].action=="Return.")
    assert(editor.timeline.shots[1].dialogue=="Hello")
    assert(editor.timeline.music=="Tango" and editor.timeline.ambience=="Snowy wind")
    assert(editor.timeline.original_pasted_text==prompt)
    assert(editor.timeline.source_workflow.graph==JSON.parse_string(JSON.stringify(graph)))
    assert(editor.timeline.source_workflow.photos.size()==2)
    assert(editor.snapshot().background==editor.timeline.source_workflow.photos[1].asset)
    assert(editor.timeline.shots[0].start.background==editor.snapshot().background)
    assert(FileAccess.file_exists(editor.timeline.source_workflow.photos[0].asset))
    assert(editor.timeline.shots[0].start_guide.is_empty() and editor.timeline.shots[1].end_guide.is_empty())
    assert(FileAccess.file_exists(bridge.processed_dir.path_join(name)))
    assert(bridge._receive_phone_workflow(packet).type=="ACK")
    assert(not FileAccess.file_exists(bridge.incoming_dir.path_join(name)))
    var saved=editor._read_saved_project(editor._project_save_path())
    assert(not saved.is_empty() and saved.timeline.source_workflow.graph==JSON.parse_string(JSON.stringify(graph)))
    var archive="user://phone_workflow_test.zip"
    assert(Bundle.write_backup(archive,saved)=="Editable backup saved.")
    var backup=Bundle.read_backup(archive,editor.ASSET_DIR)
    assert(not backup.is_empty() and backup.timeline.source_workflow.photos.size()==2)
    assert(FileAccess.file_exists(backup.timeline.source_workflow.photos[0].asset))
    # Native Parts repeat previous when blank, and preserve explicit override.
    var simple=graph.duplicate(true)
    simple.nodes[0].params.prompt="Walk forward."
    simple.nodes[3].params.parts="3"
    simple.nodes[3].params.part_prompts="Stop.\n"
    var timeline=Timeline.new()
    assert(Importer.populate(timeline,simple,editor.snapshot()))
    assert(timeline.shots.size()==3 and timeline.shots[0].action=="Walk forward." and timeline.shots[1].action=="Stop." and timeline.shots[2].action=="Stop.")
    # Production H3 Studio supports inline official three-section headers.
    var official=graph.duplicate(true)
    official.nodes[0].params.prompt="integrated_multimodal_description: Both actors stay in frame.\n[Shot 1] Approach.\n[Shot 2] Dance.\noverall_soundscape: Snow falling\nnon_diegetic_music: Tango"
    var official_timeline=Timeline.new()
    assert(Importer.populate(official_timeline,official,editor.snapshot()))
    assert(official_timeline.shots.size()==2 and official_timeline.shots[1].action=="Dance.")
    assert(official_timeline.music=="Tango" and official_timeline.ambience=="Snow falling")
    assert(official_timeline.summary.contains("Both actors stay in frame."))
    # A legacy prompt with a broken shot header must still arrive as an
    # editable shot rather than losing the entire received workflow.
    var legacy=graph.duplicate(true)
    legacy.nodes[0].params.prompt="summary: Keep the dancer in frame.\\ndetailed_description:\\n[Shot 1] Approach.\\n[Shot 1] Turn.\\nnon_diegetic_music: Tango"
    var legacy_timeline=Timeline.new()
    assert(Importer.populate(legacy_timeline,legacy,editor.snapshot()))
    assert(not legacy_timeline.shots.is_empty())
    assert(legacy_timeline.original_pasted_text==legacy.nodes[0].params.prompt)
    print("DIRECTOR_LEGACY_WORKFLOW_FALLBACK_PASSED")
    assert(Importer.photo_label(graph,"ref").begins_with("Character 1"))
    DirAccess.remove_absolute(archive)
    DirAccess.remove_absolute(bridge.processed_dir.path_join(name))
    print("DIRECTOR_PHONE_WORKFLOW_IMPORT_PASSED")
    quit(0)
