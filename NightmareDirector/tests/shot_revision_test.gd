extends SceneTree
const Exchange=preload("res://shot_exchange.gd")
var failures=0

func check(condition: bool, message: String) -> void:
    if not condition:
        failures+=1
        push_error(message)

func finish(manifest: Dictionary, index: int) -> bool:
    var record=manifest.shots[index]
    if not Exchange.mark_generating(manifest,index):return false
    var result={"type":"SHOT_COMPLETE","version":1,"project_id":manifest.project_id,
        "shot_id":record.shot_id,"revision":record.revision,
        "clip_uri":"phone://"+record.shot_id+"_r"+str(record.revision),
        "ending_frames":["user://"+record.shot_id+"_r"+str(record.revision)+".png"]}
    return Exchange.accept_complete(manifest,result) and Exchange.approve_shot(manifest,index)

func _initialize():
    var timeline={"shots":[{"transition":"cut"},{"transition":"continuous"},{"transition":"cut"},{"transition":"continuous"}]}
    var m=Exchange.new_manifest("revision_test",timeline)
    for i in range(4):
        check(finish(m,i),"complete original shot "+str(i+1))
    check(not Exchange.assemble_request(m).is_empty(),"original complete assembly")
    var independent=m.shots[2].duplicate(true)
    var fourth=m.shots[3].duplicate(true)
    check(Exchange.revision_scope(m,timeline,0)==[0,1],"only continuous chain affected")
    check(Exchange.revise_shot(m,0,timeline),"revise first chain")
    check(m.shots[0].revision==2 and m.shots[1].revision==2,"affected shots receive new revisions")
    check(m.shots[0].status=="pending" and m.shots[1].status=="pending","affected clips no longer current")
    check(m.shots[0].history[0].clip_uri=="phone://shot_0001_r1" and m.shots[1].history[0].ending_frames.size()==1,"prior completed clips retained in history")
    check(m.shots[2]==independent and m.shots[3]==fourth,"independent completed scene unchanged")
    check(Exchange.assemble_request(m).is_empty(),"assembly blocked until corrected shots rerender")
    check(not Exchange.mark_generating(m,1),"continuous dependent cannot precede corrected first shot")
    check(Exchange.mark_generating(m,0),"corrected first shot eligible")
    var stale={"type":"SHOT_COMPLETE","version":1,"project_id":m.project_id,"shot_id":"shot_0001","revision":1,"clip_uri":"phone://old","ending_frames":["user://old.png"]}
    check(not Exchange.accept_complete(m,stale),"stale completion rejected")
    var active=m.duplicate(true)
    check(not Exchange.revise_shot(m,0,timeline) and m==active,"active affected revision rejected without mutation")
    var cancelled=active.duplicate(true)
    var cancel_receipt={"type":"SHOT_CANCELLED","version":1,"project_id":m.project_id,"shot_id":"shot_0001","revision":2}
    var wrong=cancel_receipt.duplicate(true)
    wrong.revision=1
    check(not Exchange.accept_cancelled(cancelled,wrong) and cancelled==active,"stale cancellation cannot change active revision")
    check(Exchange.accept_cancelled(cancelled,cancel_receipt) and cancelled.schedule=="paused","matching cancellation pauses active revision")
    check(Exchange.accept_cancelled(cancelled,cancel_receipt),"duplicate cancellation is idempotent")
    check(Exchange.revise_shot(cancelled,0,timeline),"stopped revision can be corrected")
    check(cancelled.shots[0].revision==3 and cancelled.shots[0].history.back().status=="failed","preserve stopped source history")
    check(cancelled.shots[2]==active.shots[2],"unrelated completed scene preserved")
    check(not Exchange.accept_cancelled(cancelled,cancel_receipt),"late cancellation cannot change corrected revision")
    check(Exchange.revise_shot(m,2,timeline),"independent future scene editable during earlier generation")
    check(m.shots[0]==active.shots[0],"earlier active revision untouched")
    # Changing a cut to continuous expands the revision scope to previously
    # independent material because its old result no longer matches the boundary.
    var transition_change=timeline.duplicate(true)
    transition_change.shots[2].transition="continuous"
    check(Exchange.revision_scope(m,transition_change,1)==[1,2,3],"new dependency included in correction scope")
    check(Exchange.revise_shot(m,1,transition_change),"apply dependency correction")
    check(m.shots[2].depends_on=="shot_0002" and Exchange.dependencies_match(m,transition_change),"updated dependency graph persisted")
    var invalid=transition_change.duplicate(true)
    invalid.shots[1].transition="jump"
    check(Exchange.revision_scope(m,invalid,1).is_empty(),"invalid transition rejected")
    var root="user://director_revision_test_"+Crypto.new().generate_random_bytes(8).hex_encode()
    check(DirAccess.make_dir_recursive_absolute(ProjectSettings.globalize_path(root))==OK,"create revision test directory")
    var path=root.path_join("manifest.json")
    check(Exchange.save_manifest(m,path),"save corrected manifest")
    var reloaded=Exchange.load_manifest(path)
    check(not reloaded.is_empty() and reloaded.shots[2].history[0].clip_uri=="phone://shot_0003_r1" and reloaded.shots[2].history[0].revision is int,"historical result survives reload")
    print("Director checkpoint revision regression: ", "PASS" if failures==0 else "FAIL ("+str(failures)+")")
    quit(0 if failures==0 else 1)
