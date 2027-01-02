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
    # Simulate an interrupted authenticated Bluetooth transfer. The tablet
    # must preserve the durable chunk prefix across a new bridge instance,
    # reject conflicting retries and commit the exact original bytes.
    var resumed=packet.duplicate(true)
    resumed.id="abcdef0123456789abcdef0123456789"
    resumed.graph.nodes[0].params.prompt=prompt+"\\n"+("Long-running shot detail. ".repeat(4500))
    var encoded=JSON.stringify(resumed).to_utf8_buffer()
    var descriptor={"id":resumed.id,"sha256":Importer.digest(encoded),"bytes":encoded.size()}
    var staging=Bridge.new()
    staging.incoming_dir="user://workflow_resume_test"
    staging.processed_dir=""
    DirAccess.make_dir_recursive_absolute(staging.incoming_dir)
    var partial=staging._workflow_partial(descriptor)
    DirAccess.remove_absolute(partial)
    DirAccess.remove_absolute(partial+".meta")
    DirAccess.remove_absolute(staging.incoming_dir.path_join("PHONE_WORKFLOW_"+resumed.id+".json"))
    assert(encoded.size()>staging.Media.CHUNK_BYTES)
    assert(staging._workflow_begin(descriptor).next_offset==0)
    var chunk_size=staging.Media.CHUNK_BYTES
    var first={"id":resumed.id,"sha256":descriptor.sha256,"bytes":encoded.size(),"offset":0,"base64":Marshalls.raw_to_base64(encoded.slice(0,chunk_size))}
    assert(staging._workflow_chunk(first).next_offset==chunk_size)
    var reconnected=Bridge.new()
    reconnected.incoming_dir=staging.incoming_dir
    reconnected.processed_dir=""
    assert(reconnected._workflow_begin(descriptor).next_offset==chunk_size)
    assert(reconnected._workflow_chunk(first).next_offset==chunk_size)
    # Simulate process death during the second chunk's disk write. On the
    # next authenticated session the tablet must discard only that partial
    # chunk and preserve the already verified first chunk.
    var interrupted=FileAccess.open(partial,FileAccess.READ_WRITE)
    assert(interrupted!=null)
    interrupted.seek_end()
    interrupted.store_buffer(encoded.slice(chunk_size,chunk_size+131))
    interrupted.flush()
    interrupted.close()
    var after_crash=Bridge.new()
    after_crash.incoming_dir=staging.incoming_dir
    after_crash.processed_dir=""
    assert(after_crash._workflow_begin(descriptor).next_offset==chunk_size)
    assert(FileAccess.get_file_as_bytes(partial).size()==chunk_size)
    var conflicting=first.duplicate(true)
    var corrupted=encoded.slice(0,chunk_size)
    corrupted[0]=corrupted[0]^1
    conflicting.base64=Marshalls.raw_to_base64(corrupted)
    assert(reconnected._workflow_chunk(conflicting).type=="ERROR")
    var offset=chunk_size
    while offset<encoded.size():
        var end=mini(offset+chunk_size,encoded.size())
        var part={"id":resumed.id,"sha256":descriptor.sha256,"bytes":encoded.size(),"offset":offset,"base64":Marshalls.raw_to_base64(encoded.slice(offset,end))}
        assert(reconnected._workflow_chunk(part).next_offset==end)
        offset=end
    assert(reconnected._workflow_commit(descriptor).complete)
    assert(reconnected._workflow_begin(descriptor).complete)
    assert(reconnected._workflow_commit(descriptor).complete)
    assert(FileAccess.get_sha256(staging.incoming_dir.path_join("PHONE_WORKFLOW_"+resumed.id+".json"))==descriptor.sha256)
    DirAccess.remove_absolute(staging.incoming_dir.path_join("PHONE_WORKFLOW_"+resumed.id+".json"))
    print("DIRECTOR_BLUETOOTH_WORKFLOW_RESUME_AND_IDEMPOTENT_COMMIT_PASSED")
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
    # Exercise the actual receiver with an explicitly identified actor and
    # named props. All shot boundaries must share the same editable IDs.
    var candle_packet=packet.duplicate(true)
    candle_packet.name="Bedroom candle"
    candle_packet.graph.nodes[0].params.prompt="subject_definitions:\nS1: woman wearing a white T-shirt and blue jeans.\nsummary:\nBedroom.\ndetailed_description:\n[Shot 1] S1 walks to the nightstand and opens the drawer.\n[Shot 2] S1 retrieves the candle with her right hand."
    editor._open_phone_workflow(candle_packet)
    assert(editor.timeline.shots.size()==2)
    var candle_scene=editor.snapshot()
    assert(candle_scene.items.size()==4)
    assert(candle_scene.studio.get("setting","studio")=="studio" and not candle_scene.background.is_empty())
    assert(not editor.studio_room.location_set or not editor.studio_room.location_set.visible)
    assert(editor._find("prop_bed").preset=="Bed")
    var woman=editor._find("actor_s1")
    assert(woman.preset=="slim_woman" and woman.subject=="S1")
    assert(woman.wardrobe.top=="white t-shirt" and woman.wardrobe.bottom=="blue jeans")
    assert(woman.reference.is_empty())
    assert(editor._find("prop_nightstand").preset=="Nightstand")
    assert(editor._find("prop_candle").preset=="Candle")
    for shot in editor.timeline.shots:
        assert(shot.start.items.size()==4 and shot.end.items.size()==4)
        assert(shot.start.items[0].id=="actor_s1")
    var group_graph=graph.duplicate(true)
    group_graph.nodes[0].params.prompt="summary: Two women in a bedroom.\ndetailed_description:\n[Shot 1] Two women approach the nightstand.\n[Shot 2] Two women turn."
    var group_scene=Importer.draft_scene(group_graph,{"items":[]},[])
    assert(group_scene.items.size()==4)
    assert(group_scene.items[0].id=="actor_s1" and group_scene.items[1].id=="actor_s2")
    assert(group_scene.items[0].preset=="slim_woman" and group_scene.items[1].preset=="slim_woman")
    group_scene.items[0].position=[3,0,2]
    assert(Importer.draft_scene(group_graph,group_scene,[])==group_scene)
    print("DIRECTOR_CANDLE_SCENE_DRAFT_PASSED")
    # A fresh tablet project can construct geometry directly from a pasted
    # master prompt without needing an invented graph or a phone transfer.
    editor._new_project()
    var local_prompt="subject_definitions:\nS2: woman wearing a white hoodie and blue jeans.\nS1: muscular man wearing a black hoodie and blue jeans.\nsummary: A bedroom with a candle on the nightstand, a floor lamp and a baseball bat.\nretention_analysis: Retain identities.\ndetailed_description:\n[Shot 1] S1 approaches S2.\n[Shot 2] S2 turns.\noverall_soundscape: Quiet room.\nnon_diegetic_music: None."
    var blank=editor.snapshot()
    var invalid=local_prompt.replace("[Shot 2]","[Shot 1]")
    assert(not editor._apply_master_prompt(invalid))
    assert(editor.items.is_empty() and editor.timeline.shots.is_empty() and editor.snapshot()==blank)
    assert(editor._apply_master_prompt(local_prompt))
    assert(editor.timeline.shots.size()==2 and editor.timeline.original_pasted_text==local_prompt)
    assert(editor.items.size()==7)
    assert(editor.items[0].id=="actor_s1" and editor.items[1].id=="actor_s2")
    var lead=editor._find("actor_s1")
    var follower=editor._find("actor_s2")
    assert(lead.preset=="muscular_man" and follower.preset=="slim_woman")
    assert(lead.wardrobe.top=="black hoodie" and follower.wardrobe.top=="white hoodie")
    assert(is_equal_approx(lead.node.position.x,-0.6) and is_equal_approx(follower.node.position.x,0.6))
    var lamp=editor._find("prop_floor_lamp")
    var bat=editor._find("prop_baseball_bat")
    assert(lamp.preset=="Floor lamp" and bat.preset=="Baseball bat")
    var candle=editor._find("prop_candle")
    var nightstand=editor._find("prop_nightstand")
    assert(is_equal_approx(candle.node.position.y,0.61))
    assert(is_equal_approx(candle.node.position.x,nightstand.node.position.x) and is_equal_approx(candle.node.position.z,nightstand.node.position.z))
    var opening=editor.snapshot()
    for shot in editor.timeline.shots:
        assert(shot.start==opening and shot.end==opening)
    var local_saved=editor._read_saved_project(editor._project_save_path())
    assert(local_saved.scene.items.size()==7 and local_saved.timeline.shots.size()==2)
    # Explicit manual changes and stable identities survive subsequent pastes.
    lead.node.position=Vector3(-2,0,1)
    var changed=editor.snapshot()
    assert(editor.timeline.set_boundary(0,"start",changed,""))
    var before_edit=editor.timeline.shots[0].start.duplicate(true)
    assert(editor._apply_master_prompt(local_prompt.replace("approaches","greets")))
    assert(editor.timeline.shots[0].action=="S1 greets S2.")
    assert(editor.timeline.shots[0].start==before_edit)
    assert(editor._find("actor_s1").node.position==Vector3(-2,0,1))
    assert(editor.items.size()==7)
    var mixed=Importer.draft_prompt("summary: A muscular adult man wearing a black hoodie and a woman wearing a white hoodie in a dining room.",{"items":[]})
    assert(mixed.items.size()==4)
    assert(mixed.items[0].preset=="muscular_man" and mixed.items[0].wardrobe.top=="black hoodie")
    assert(mixed.items[1].preset=="slim_woman" and mixed.items[1].wardrobe.top=="white hoodie")
    var unassigned=Importer.draft_prompt("subject_definitions:\nS1: woman without a shirt.\nS2: dancer.",{"items":[]})
    assert(unassigned.items.size()==1 and not unassigned.items[0].wardrobe.has("top"))
    print("DIRECTOR_LOCAL_PROMPT_SCENE_CONSTRUCTION_PASSED")
    # A new received workflow must not inherit an unrelated shot camera.
    # Two explicitly mapped reference images follow the numbered subjects,
    # even when the subject declarations are written in reverse order.
    var pair=packet.duplicate(true)
    pair.name="Two actor references"
    pair.graph.nodes[0].params.prompt="subject_definitions:\nS2: woman wearing a white hoodie.\nS1: muscular man wearing a black hoodie.\ndetailed_description:\n[Shot 1] Approach.\n[Shot 2] Dance."
    pair.graph.nodes[3].inputs.erase("reference_environment")
    pair.graph.nodes[3].inputs.reference_character_2="environment:image"
    var other=Image.create_empty(64,64,false,Image.FORMAT_RGBA8)
    other.fill(Color.RED)
    var other_bytes=other.save_png_to_buffer()
    pair.images[1].base64=Marshalls.raw_to_base64(other_bytes)
    pair.images[1].sha256=Importer.digest(other_bytes)
    editor.render_camera.position=Vector3(8,9,10)
    editor._open_phone_workflow(pair)
    assert(editor.items.size()==2 and editor.snapshot().background=="")
    assert(editor._find("actor_s1").reference.is_empty())
    assert(editor._find("actor_s2").reference.is_empty())
    assert(not editor.imported_pose_overlay.visible and editor.imported_pose_node.is_empty())
    assert(editor._show_imported_pose_guide("ref"))
    assert(editor.imported_pose_overlay.visible and editor.imported_pose_node=="ref")
    assert(editor.imported_pose_overlay.mouse_filter==Control.MOUSE_FILTER_IGNORE)
    var pose_before=editor.snapshot()
    var shot_before=editor.timeline.shots.duplicate(true)
    var retained_photo=editor.timeline.source_workflow.photos[1].asset
    assert(editor._replace_workflow_photo("ref",retained_photo))
    assert(editor.snapshot()==pose_before and editor.timeline.shots==shot_before)
    assert(editor._remove_workflow_photo("ref"))
    assert(editor.timeline.source_workflow.photos.size()==1 and not editor.imported_pose_overlay.visible)
    assert(editor.snapshot()==pose_before and editor.timeline.shots==shot_before)
    assert(editor._assign_actor_reference("actor_s2",retained_photo))
    assert(editor._find("actor_s1").reference.is_empty())
    assert(editor._find("actor_s2").reference==retained_photo)
    assert(editor._assign_actor_reference("actor_s2",""))
    assert(editor.render_camera.position==Vector3(0,2,5))
    assert(editor.timeline.shots[0].start.shot_camera.position==[0.0,2.0,5.0])
    assert(editor.timeline.shots[1].start.items==editor.snapshot().items)
    print("DIRECTOR_DRAFT_REFERENCE_AND_CAMERA_PASSED")
    # The production phone prompt enhancer emits this exact subject header
    # for silent scenes. Visual actors and their photos still belong in the
    # scene, even without speakers. The explicit numbered descriptions are
    # deliberately reversed to catch order-dependent identity assignment.
    var silent=pair.duplicate(true)
    silent.name="Silent H3 scene"
    var silent_prompt="subject_definitions:\nN/A - no speaking character is defined.\nsummary: S2 (adult woman wearing a plain white hoodie, blue jeans and sneakers). S1 (adult man wearing a dark hoodie, blue jeans and dark shoes). A dining room with two chairs, a table, a ball, two boxes and no candle.\ndetailed_description:\n[Shot 1] S1 approaches S2 beside the two chairs.\n[Shot 2] S2 turns toward S1.\noverall_soundscape: Quiet.\nnon_diegetic_music: None."
    silent.graph.nodes[0].params.prompt=silent_prompt
    editor._open_phone_workflow(silent)
    assert(editor.timeline.original_pasted_text==silent_prompt)
    assert(editor.timeline.source_workflow.graph==silent.graph)
    assert(editor.timeline.shots.size()==2 and editor.items.size()==8)
    var silent_lead=editor._find("actor_s1")
    var silent_follower=editor._find("actor_s2")
    assert(silent_lead.preset=="slim_man" and silent_follower.preset=="slim_woman")
    assert(silent_lead.reference.is_empty())
    assert(silent_follower.reference.is_empty())
    assert(silent_lead.wardrobe=={"top":"dark hoodie","bottom":"blue jeans","footwear":"dark shoes"})
    assert(silent_follower.wardrobe=={"top":"plain white hoodie","bottom":"blue jeans","footwear":"sneakers"})
    assert(editor._find("prop_candle").is_empty())
    assert(editor._find("prop_ball").preset=="Ball")
    assert(editor._find("prop_box_2").node.position!=editor._find("prop_box").node.position)
    assert(editor._find("prop_chair_2").node.position!=editor._find("prop_chair").node.position)
    assert(editor._find("prop_chair_3").is_empty())
    var silent_opening=editor.snapshot()
    for shot in editor.timeline.shots:
        assert(shot.start==silent_opening and shot.end==silent_opening)
    editor._find("prop_chair_2").node.position.x+=1.5
    var manual_silent=editor.snapshot()
    assert(editor.timeline.set_boundary(0,"start",manual_silent,""))
    assert(editor._apply_master_prompt(silent_prompt.replace("turns toward","greets")))
    assert(editor.snapshot()==manual_silent and editor.timeline.shots[0].start==manual_silent)
    assert(editor.timeline.source_workflow.graph==silent.graph)
    var silent_saved=editor._read_saved_project(editor._project_save_path())
    assert(silent_saved.scene.items.size()==manual_silent.items.size())
    for i in range(manual_silent.items.size()):
        var original=manual_silent.items[i]
        var recovered=silent_saved.scene.items[i]
        assert(recovered.id==original.id and recovered.get("reference","")==original.get("reference",""))
        assert(recovered.get("wardrobe",{})==original.get("wardrobe",{}))
        for axis in range(3):assert(is_equal_approx(float(recovered.position[axis]),float(original.position[axis])))
    assert(silent_saved.timeline.source_workflow.photos.size()==2)
    # Multiline declarations and subject-local descriptors: unnamed photo
    # details are not guessed, and actions are not mistaken for a cast.
    var multiline=Importer.draft_prompt("subject_definitions:\n- Subject 2:\n  adult woman wearing a white hoodie and baseball cap.\n- [S1]:\n  Picture 1, retain identity.\nS3: dancer.\nsummary: S1 is a muscular man wearing a black hoodie.\ndetailed_description: S3 approaches the woman.",{"items":[]},{"S1":"one.png","S2":"two.png"})
    assert(multiline.items.size()==2 and multiline.items[0].preset=="muscular_man" and multiline.items[1].preset=="slim_woman")
    assert(multiline.items[0].wardrobe.top=="black hoodie" and multiline.items[1].wardrobe.accessories=="baseball cap")
    assert(multiline.items[0].reference=="one.png" and multiline.items[1].reference=="two.png")
    var prose_only=Importer.draft_prompt("subject_definitions: N/A - no speaking character is defined.\nsummary: A man wearing a dark hoodie and a woman wearing a white hoodie.\ndetailed_description: [Shot 1] A man and a woman dance.",{"items":[]})
    assert(prose_only.items.size()==2 and prose_only.items[0].preset=="slim_man" and prose_only.items[1].preset=="slim_woman")
    var excluded=Importer.draft_prompt("summary: An empty bedroom with no bed and no candle.",{"items":[]})
    assert(not excluded.items.any(func(item):return item.preset in ["Bed","Candle"]))
    var unknown=Importer.draft_prompt("subject_definitions: N/A - no speaking character is defined.\nsummary: S1 walks.",{"items":[]},{"S1":"one.png"})
    assert(unknown.items.is_empty())
    print("DIRECTOR_SILENT_H3_CAST_AND_EDITABLE_FURNISHINGS_PASSED")
    # Multiple explicitly cut locations are constructed independently, while
    # continuous shots inherit the precise preceding end and actor records.
    editor._new_project()
    editor.director_bridge.control_state.H3_SETTINGS={"width":384,"height":640,"frames":56,"fps":24.0}
    var locations="subject_definitions:\nS1: muscular man.\nS2: woman.\nS3: man.\nS4: woman.\nsummary: Four people visit three locations.\ndetailed_description:\n[Shot 1] S1 stands in the bedroom beside the nightstand.\n[Shot 2] S1 enters the dining room.\nTransition: cut\n[Shot 3] S2 approaches S1.\n[Shot 4] Snow-covered Victorian park at night with gas streetlamps and a park bench.\nTransition: cut"
    assert(editor._apply_master_prompt(locations))
    assert(editor.timeline.shots.size()==4 and editor.items.size()==6)
    var bedroom=editor.snapshot()
    assert(bedroom.studio.setting=="bedroom" and editor.studio_room.location_set.visible)
    assert(editor.studio_room.location_set.find_child("RoomBackWall",true,false)!=null)
    assert(not editor.studio_room.walls.visible and not editor.studio_room.guide_floor.visible)
    assert(editor._find("prop_table").is_empty() and not editor._find("prop_bed").is_empty())
    # Real actor mesh bounds must lie inside the portrait opening camera.
    var inv=editor.render_camera.global_transform.affine_inverse()
    var tangent=tan(deg_to_rad(editor.render_camera.fov*.5))
    assert(editor.render_camera.position!=Vector3(0,2,5))
    for item in editor.items:
        if item.kind!="actor":continue
        var bounds=item.node.global_transform*editor._mesh_bounds(item.node)
        for i in range(8):
            var projected=inv*bounds.get_endpoint(i)
            assert(projected.z<0 and absf(projected.x)<-projected.z*tangent*.6 and absf(projected.y)<-projected.z*tangent)
    var dining=editor.timeline.shots[1].start
    assert(dining.studio.setting=="dining_room" and editor.timeline.shots[1].transition=="cut")
    assert(editor.timeline.shots[2].start==editor.timeline.shots[1].end)
    assert(dining.items.slice(0,4)==bedroom.items.slice(0,4))
    assert(editor.restore_snapshot(dining))
    assert(not editor._find("prop_table").is_empty() and not editor._find("prop_chair").is_empty() and editor._find("prop_bed").is_empty())
    var park=editor.timeline.shots[3].start
    assert(park.studio.setting=="snowy_park_night" and park.items.slice(0,4)==bedroom.items.slice(0,4))
    assert(editor.restore_snapshot(park))
    assert(editor.studio_room.location_set.find_child("ParkGround",true,false)!=null)
    var first_lamp=editor._find("prop_streetlamp_1")
    var second_lamp=editor._find("prop_streetlamp_2")
    assert(first_lamp.preset=="Gas streetlamp" and first_lamp.node.position.x<0)
    assert(second_lamp.preset=="Gas streetlamp" and second_lamp.node.position.x>0)
    assert(editor._find("prop_park_bench").preset=="Park bench")
    assert(not editor._find("prop_park_bench").is_empty() and editor._find("prop_table").is_empty())
    # Manual edit and a new paste cannot erase authored cut boundaries.
    first_lamp.node.position.x=-5.5
    var modified=editor.snapshot()
    assert(editor.timeline.set_boundary(3,"start",modified,""))
    assert(editor._apply_master_prompt(locations.replace("approaches","greets")))
    assert(editor.timeline.shots[3].start==modified and editor._find("prop_streetlamp_1").node.position.x==-5.5)
    var saved_locations=editor._read_saved_project(editor._project_save_path())
    assert(saved_locations.timeline.shots[0].start.studio.setting=="bedroom")
    assert(saved_locations.timeline.shots[3].start.studio.setting=="snowy_park_night")
    var rejected=editor.snapshot()
    rejected.studio.setting="not_a_real_setting"
    assert(not editor.restore_snapshot(rejected))
    assert(editor.studio_options.setting=="snowy_park_night")
    # A scene with no cast or props can still open with a later explicit
    # location cut, without silently adding actors.
    editor._new_project()
    assert(editor._apply_master_prompt("detailed_description:\n[Shot 1] Fade from darkness.\n[Shot 2] Empty snowy park at night.\nTransition: cut"))
    assert(editor.items.is_empty() and editor.timeline.shots[0].start.studio.get("setting","studio")=="studio")
    assert(editor.timeline.shots[1].start.studio.setting=="snowy_park_night" and editor.timeline.shots[1].start.items.is_empty())
    print("DIRECTOR_LOCATION_CUTS_AND_PORTRAIT_FRAMING_PASSED")
    # Opening poses are constructed on the real rig, not only stored as prose.
    editor._new_project()
    var posed_prompt="subject_definitions:\nS1: man.\nS2: woman.\nsummary: Bedroom rehearsal.\nretention_analysis: Preserve identities.\ndetailed_description:\n[Shot 1] At the start, S1 is lying on the bed and S2 is kneeling on the floor. Then S2 stands up.\n[Shot 2] S1 remains still.\noverall_soundscape: Quiet.\nnon_diegetic_music: None."
    assert(editor._apply_master_prompt(posed_prompt))
    var initial=editor.snapshot()
    var initial_shot=editor.timeline.shots[0]
    var first_actor=editor._find("actor_s1")
    var second_actor=editor._find("actor_s2")
    assert(first_actor.get("support",{}).get("id","")=="prop_bed")
    assert(first_actor.support.mode=="lying")
    assert(initial_shot.start.items[0].support.mode=="lying")
    var second_rig=editor._rig(second_actor)
    var knee=editor.ContactPose.bone(second_rig,"LeftLeg")
    var ankle=editor.ContactPose.bone(second_rig,"LeftFoot")
    var knee_world: Vector3=second_rig.to_global(second_rig.get_bone_global_pose(knee).origin)
    var foot_world: Vector3=second_rig.to_global(second_rig.get_bone_global_pose(ankle).origin)
    assert(absf(knee_world.y-foot_world.y)<.13)
    assert(initial_shot.start.items[1].bones!=initial_shot.end.items[1].bones)
    assert(editor.timeline.shots[1].start==initial_shot.end)
    assert(editor.timeline.original_pasted_text==posed_prompt)
    assert(editor.snapshot().items==initial.items)
    # Phone workflow uses the same automatic body/furniture path.
    var pose_graph=graph.duplicate(true)
    pose_graph.nodes[0].params.prompt=posed_prompt
    editor._open_phone_workflow({"graph":pose_graph,"name":"Posed rehearsal","images":[]})
    assert(editor._find("actor_s1").get("support",{}).get("mode","")=="lying")
    assert(editor.timeline.shots[0].start.items[1].bones!=editor.timeline.shots[0].end.items[1].bones)
    print("DIRECTOR_IMPORTED_REAL_OPENING_AND_END_POSES_PASSED")

    # Explicit limb boundaries must affect both real rigs independently.
    var timed_graph=graph.duplicate(true)
    timed_graph.nodes[0].params.prompt="subject_definitions:\nS1: man.\nS2: woman.\ndetailed_description:\n[Shot 1] At the start, S1 bends left knee to 35 degrees. At the start, S2 bends right knee to 45 degrees. S1 raises right arm. At the end, S1 bends left knee to 65 degrees. At the end, S2 bends right knee to 75 degrees.\n[Shot 2] S1 remains still."
    editor._open_phone_workflow({"graph":timed_graph,"name":"Two timed actors","images":[]})
    var timed=editor.timeline.shots[0]
    assert(timed.start.items[0].bones!=timed.end.items[0].bones)
    assert(timed.start.items[1].bones!=timed.end.items[1].bones)
    assert(editor.timeline.shots[1].start==timed.end)
    assert(timed.action.contains("S1 raises right arm"))
    var movement=preload("res://movement_plan.gd")
    var cast=timed.start.items.filter(func(row):return row.kind=="actor")
    var starts=movement.boundary_states(timed.action,cast)
    var ends=movement.boundary_states(timed.action,cast,true)
    assert(starts.size()==2 and ends.size()==2)
    assert(starts[0].actor_id=="actor_s1" and starts[1].actor_id=="actor_s2")
    assert(ends[0].actor_id=="actor_s1" and ends[1].actor_id=="actor_s2")
    assert(not starts.any(func(state):return state.text.contains("raises right arm")))
    print("DIRECTOR_TWO_ACTOR_TIMED_BOUNDARIES_PASSED")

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
    legacy.nodes[0].params.prompt="summary: Keep the dancer in frame.\ndetailed_description:\n[Shot 1] Approach.\n[Shot 1] Turn.\nnon_diegetic_music: Tango"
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
