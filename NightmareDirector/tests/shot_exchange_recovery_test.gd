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
    print("Director checkpoint recovery regression: ", "PASS" if failures==0 else "FAIL ("+str(failures)+")")
    quit(0 if failures==0 else 1)
