extends SceneTree
# Exercise the real editor's durable request queue and result ingestion without
# creating an Android package, starting a render or opening a network socket.
const Editor=preload("res://scene_editor.gd")
const Exchange=preload("res://shot_exchange.gd")
var failures=0

func check(condition: bool, message: String) -> void:
    if not condition:
        failures+=1
        push_error(message)

func _initialize() -> void:
    var editor=Editor.new()
    editor.project_id="director_test_"+Crypto.new().generate_random_bytes(8).hex_encode()
    for folder in [editor.EXCHANGE_PROCESSED,editor.EXCHANGE_INCOMING.path_join("assets"),editor.EXCHANGE_OUTGOING,editor.EXCHANGE_ASSETS]:
        check(DirAccess.make_dir_recursive_absolute(ProjectSettings.globalize_path(folder))==OK,"create exchange directory")
    var scene={"items":[]}
    editor.timeline.append_shot(scene,true)
    editor.timeline.set_keyframe(0,27,scene,"","test pose")
    editor.exchange_manifest=Exchange.new_manifest(editor.project_id,editor.timeline.to_dict())
    var payload=Exchange.shot_ready(editor.exchange_manifest,editor.timeline.to_dict(),0,{})
    var path=editor._exchange_original_request_path(editor.exchange_manifest.shots[0])
    check(editor._exchange_save_original(path,payload),"preserve first immutable request")
    check(editor._exchange_save_original(path,payload),"accept identical saved request containing integer guide frames")
    check(editor._exchange_queue_outgoing(payload),"queue first request")
    check(editor._exchange_queue_outgoing(payload),"idempotent retry accepts identical queued JSON")
    check(editor._exchange_require_manifest(),"same shot compares equal after original request roundtrip")
    var changed=payload.duplicate(true)
    changed.shot.keyframes[0].frame=28
    check(not editor._exchange_save_original(path,changed),"reject changed immutable original")
    check(not editor._exchange_queue_outgoing(changed),"reject changed queued request")
    editor.timeline.shots[0].keyframes[0].frame=28
    check(not editor._exchange_require_manifest(),"reject modified shot under old revision")
    check(editor._exchange_revision_plan(0).is_empty(),"do not supersede queued or leased request")
    var queued=editor.EXCHANGE_OUTGOING.path_join("SHOT_READY_%s_shot_0001_r1.json" % editor.project_id)
    check(DirAccess.remove_absolute(ProjectSettings.globalize_path(queued))==OK,"simulate completed transfer removal")
    var plan=editor._exchange_revision_plan(0)
    check(not plan.is_empty() and plan.candidate.shots[0].revision==2,"edited shot receives a new staged revision")
    check(FileAccess.file_exists(path),"old original request retained")
    check(editor.exchange_manifest.shots[0].revision==1,"revision planning does not mutate live checkpoint")
    var basename=editor.project_id+"_end.png"
    var source=editor.EXCHANGE_INCOMING.path_join("assets").path_join(basename)
    var image=Image.create_empty(2,2,false,Image.FORMAT_RGB8)
    check(image.save_png(source)==OK,"create actual PNG result fixture")
    var response=JSON.parse_string(JSON.stringify({"type":"SHOT_COMPLETE","version":1,"project_id":editor.project_id,"shot_id":"shot_0001","revision":1,"clip_uri":"phone://test","ending_frames":[basename]}))
    var result=editor._exchange_ingest_frames(response)
    check(not result.is_empty(),"accept JSON-decoded integer revision with returned PNG")
    if not result.is_empty():
        check(result.revision is int and result.revision==1,"normalize returned revision")
        check(FileAccess.file_exists(result.ending_frames[0]),"persist returned pose guide")
    var receipt=editor.project_id+".json"
    var inbox=editor.EXCHANGE_INCOMING.path_join(receipt)
    editor.exchange_manifest.shots[0].status="generating"
    check(editor._exchange_write_json(inbox,response),"write result receipt")
    editor._exchange_poll_incoming()
    check(editor.exchange_manifest.shots[0].status=="completed","consume accepted result")
    check(not FileAccess.file_exists(inbox) and FileAccess.file_exists(editor.EXCHANGE_PROCESSED.path_join(receipt)),"archive consumed receipt outside inbox")
    # A stopped-shot correction is never eligible until the matching phone
    # receipt is durable. The old request and unrelated output remain intact.
    var stopped=editor.exchange_manifest.duplicate(true)
    stopped.shots[0].revision=2
    stopped.shots[0].status="generating"
    stopped.shots[0].result_revision=0
    stopped.shots[0].clip_uri=""
    stopped.shots[0].ending_frames=[]
    stopped.schedule="running"
    editor.exchange_manifest=stopped
    var original=Exchange.shot_ready(stopped,editor.timeline.wire_dict(),0,{})
    check(editor._exchange_save_original(editor._exchange_original_request_path(stopped.shots[0]),original),"save stopped revision source")
    check(editor._exchange_queue_outgoing(original),"queue stopped revision")
    check(editor._queue_shot_correction("shot_0001",2),"request exact stopped revision")
    check(editor.exchange_manifest.schedule=="paused","pause queue before requesting cancellation")
    check(editor._exchange_revision_plan(0).is_empty(),"cannot revise before stop acknowledgement")
    var bridge=editor.director_bridge
    bridge.incoming_dir=editor.EXCHANGE_INCOMING
    bridge.outgoing_dir=editor.EXCHANGE_OUTGOING
    bridge.processed_dir=editor.EXCHANGE_PROCESSED
    var id={"project_id":editor.project_id,"shot_id":"shot_0001","revision":2}
    check(bridge._ack_cancellation(id).get("state")=="cancelled","commit stopped revision receipt")
    editor._exchange_poll_incoming()
    check(editor.exchange_manifest.shots[0].status=="failed","consume exact cancelled revision")
    var corrected=editor._exchange_revision_plan(0)
    check(not corrected.is_empty() and corrected.candidate.shots[0].revision==3,"plan corrected revision after ACK")
    check(corrected.candidate.shots[0].history.back().status=="failed","retain stopped revision history")
    check(FileAccess.file_exists(path),"retain earlier request")
    response["revision"]=1.5
    check(editor._exchange_ingest_frames(response).is_empty(),"reject fractional result revision")
    editor.free()
    print("Director editor wire recovery regression: ", "PASS" if failures==0 else "FAIL ("+str(failures)+")")
    quit(0 if failures==0 else 1)
