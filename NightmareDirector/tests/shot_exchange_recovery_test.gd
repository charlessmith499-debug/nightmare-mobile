extends SceneTree
const Exchange=preload("res://shot_exchange.gd")
var failures=0

func check(condition: bool, message: String) -> void:
    if not condition:
        failures+=1
        push_error(message)

func _initialize():
    var root="user://director_manifest_test_"+str(Time.get_ticks_usec())
    check(DirAccess.make_dir_recursive_absolute(ProjectSettings.globalize_path(root))==OK,"create test directory")
    var path=root.path_join("manifest.json")
    var timeline={"shots":[{"transition":"cut"},{"transition":"continuous"}]}
    var manifest=Exchange.new_manifest("project-recovery",timeline)
    check(Exchange.mark_generating(manifest,0),"first shot starts")
    var response={"type":"SHOT_COMPLETE","version":1,"project_id":"project-recovery","shot_id":"shot_0001","revision":1,"clip_uri":"phone://clip1","ending_frames":["user://end1.png"]}
    check(Exchange.accept_complete(manifest,response),"record completed shot")
    check(Exchange.approve_shot(manifest,0),"approve completed shot")
    check(Exchange.save_manifest(manifest,path),"save completed checkpoint")
    var loaded=Exchange.load_manifest(path)
    check(not loaded.is_empty(),"JSON roundtrip reloads manifest")
    if loaded.is_empty():
        quit(1)
        return
    check(loaded.shots[0].revision is int and loaded.shots[0].result_revision is int and loaded.shots[0].index is int,"JSON counters normalized to integers")
    check(loaded.shots[0].status=="approved" and loaded.shots[0].clip_uri=="phone://clip1","completed clip survives restart")
    check(Exchange.mark_generating(loaded,1),"next shot can resume from checkpoint")
    check(Exchange.save_manifest(loaded,path),"save active shot")
    var active=Exchange.load_manifest(path)
    check(not active.is_empty() and active.shots[1].status=="generating","active state survives restart")
    # Simulate corruption after a previous good save. Recovery preserves
    # the first shot and does not copy the broken primary over the backup.
    var broken=FileAccess.open(path,FileAccess.WRITE)
    broken.store_string("{")
    broken.close()
    var recovered=Exchange.load_manifest(path)
    check(not recovered.is_empty(),"recover prior valid checkpoint from backup")
    if recovered.is_empty():
        quit(1)
        return
    check(recovered.shots[0].status=="approved" and recovered.shots[0].clip_uri=="phone://clip1","backup retains completed clip")
    check(Exchange.save_manifest(recovered,path),"recover manifest to primary")
    check(FileAccess.file_exists(path+".corrupt"),"corrupt primary retained for diagnosis")
    var restored=Exchange.load_manifest(path)
    check(not restored.is_empty() and restored.shots[0].clip_uri=="phone://clip1","recovered primary valid")
    check(DirAccess.remove_absolute(ProjectSettings.globalize_path(path))==OK,"simulate interrupted primary replacement")
    var backup=Exchange.load_manifest(path)
    check(not backup.is_empty() and backup.shots[0].status=="approved","missing primary recovers valid backup")
    var payload={"revision":1,"shot":{"frames":[0,27,55],"angle":0.12345678901234567}}
    var roundtrip=JSON.parse_string(JSON.stringify(payload))
    check(Exchange.same_wire_payload(payload,roundtrip),"same request is recognized after numeric JSON roundtrip")
    var changed=roundtrip.duplicate(true)
    changed.shot.frames[1]=28
    check(not Exchange.same_wire_payload(payload,changed),"changed timed guide is never treated as a duplicate")
    check(Exchange.valid_revision(1.0) and not Exchange.valid_revision(1.25) and not Exchange.valid_revision(true),"wire revision accepts only exact positive integers")
    var invalid=recovered.duplicate(true)
    invalid.shots[0].revision=1.25
    check(not Exchange.validate_manifest(invalid),"fractional revision rejected")
    invalid=recovered.duplicate(true)
    invalid.shots[1].depends_on="wrong-shot"
    check(not Exchange.validate_manifest(invalid),"wrong dependency rejected")
    invalid=recovered.duplicate(true)
    invalid.shots[0].clip_uri=""
    check(not Exchange.validate_manifest(invalid),"approved shot with missing clip rejected")
    invalid=recovered.duplicate(true)
    invalid.shots[1].index=0
    check(not Exchange.validate_manifest(invalid),"duplicate index rejected")
    # Simulate a process restart followed by a duplicate completion receipt.
    # A persisted receipt cannot hide missing or corrupted output bytes.
    var clip_path=root.path_join("clip.mp4")
    var frame_path=root.path_join("ending.png")
    var clip_file=FileAccess.open(clip_path,FileAccess.WRITE)
    clip_file.store_string("verified clip bytes")
    clip_file.close()
    var frame_file=FileAccess.open(frame_path,FileAccess.WRITE)
    frame_file.store_string("verified frame bytes")
    frame_file.close()
    var durable=Exchange.new_manifest("durable-project",{"shots":[{"transition":"cut"}]})
    durable.schedule="running"
    check(Exchange.mark_generating(durable,0),"durable shot starts")
    var durable_result={"type":"SHOT_COMPLETE","version":1,"project_id":"durable-project",
        "shot_id":"shot_0001","revision":1,"clip_uri":"phone://durable",
        "clip_path":"user://shot_exchange_queue/assets/durable-project/shot_0001/r1/clip.mp4",
        "clip_sha256":FileAccess.get_sha256(clip_path),"ending_frames":[frame_path]}
    # Use the protocol's immutable clip path for a genuine accepted receipt.
    check(DirAccess.make_dir_recursive_absolute(ProjectSettings.globalize_path(durable_result.clip_path.get_base_dir()))==OK,"create immutable clip slot")
    var copied=DirAccess.copy_absolute(ProjectSettings.globalize_path(clip_path),ProjectSettings.globalize_path(durable_result.clip_path))
    check(copied==OK,"copy verified clip to immutable slot")
    check(Exchange.accept_complete(durable,durable_result),"accept durable completion")
    check(Exchange.accept_complete(durable,durable_result),"idempotent duplicate completion")
    var tampered=FileAccess.open(durable_result.clip_path,FileAccess.WRITE)
    tampered.store_string("changed clip bytes")
    tampered.close()
    check(not Exchange.accept_complete(durable,durable_result),"reject duplicate after clip corruption")
    check(DirAccess.copy_absolute(ProjectSettings.globalize_path(clip_path),ProjectSettings.globalize_path(durable_result.clip_path))==OK,"restore clip bytes")
    check(DirAccess.remove_absolute(ProjectSettings.globalize_path(frame_path))==OK,"simulate missing ending frame")
    check(not Exchange.accept_complete(durable,durable_result),"reject duplicate after ending frame loss")
    # A selected soundtrack is mandatory: never silently drop continuous music.
    var final_manifest={"project_id":"project-recovery","shots":[{"status":"approved","revision":1,"result_revision":1,"shot_id":"shot_0001","clip_uri":"phone://clip1","depends_on":""}],"soundtrack_uri":"user://missing-score.wav"}
    check(Exchange.assemble_request(final_manifest).is_empty(),"missing soundtrack blocks final assembly")
    var soundtrack=root.path_join("score.wav")
    var music_file=FileAccess.open(soundtrack,FileAccess.WRITE)
    music_file.store_buffer(PackedByteArray([82,73,70,70,1,2,3,4]))
    music_file.close()
    final_manifest.soundtrack_uri=soundtrack
    var audio_request=Exchange.assemble_request(final_manifest)
    check(not audio_request.is_empty() and audio_request.get("soundtrack_sha256","")==FileAccess.get_sha256(soundtrack),"assembly binds existing soundtrack digest")
    final_manifest.soundtrack_uri=root.path_join("empty.wav")
    var empty_file=FileAccess.open(final_manifest.soundtrack_uri,FileAccess.WRITE)
    empty_file.close()
    check(Exchange.assemble_request(final_manifest).is_empty(),"empty soundtrack cannot silently disappear")
    print("Director checkpoint recovery regression: ", "PASS" if failures==0 else "FAIL ("+str(failures)+")")
    quit(0 if failures==0 else 1)
