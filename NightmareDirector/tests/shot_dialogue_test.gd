extends SceneTree
const Timeline=preload("res://shot_timeline.gd")
const Bundle=preload("res://project_bundle.gd")
const Exchange=preload("res://shot_exchange.gd")
var failures=0

func check(condition: bool, message: String) -> void:
    if not condition:
        failures+=1
        push_error(message)

func _initialize():
    var a={"kind":"actor","id":"actor_a","subject":"Alex","reference":"","asset":""}
    var b={"kind":"actor","id":"actor_b","subject":"Alex","reference":"","asset":""}
    var c={"kind":"actor","id":"actor_c","subject":"Chris","reference":"","asset":""}
    var scene={"items":[a,b],"background":"","camera":{"position":[1,2,3]}}
    var second={"items":[c],"background":""}
    var t=Timeline.new()
    t.append_shot(scene,true)
    t.append_shot(second,true)
    t.set_keyframe(0,27,scene,"","Pose")
    t.shots[0].camera="Wide"
    t.shots[0].action="Walk"
    t.shots[0].dialogue="Legacy pasted words"
    var physical=t.shots[0].duplicate(true)
    var options=t.shot_speakers(0)
    check(options.size()==2 and options[0].code=="S1" and options[1].code=="S2","same-named actors have distinct speaker identities")
    var lines=[{"actor_id":"actor_b","text":"First words"},{"actor_id":"actor_a","text":"Second words"}]
    check(t.set_dialogue_lines(0,lines),"save two ordered speakers")
    check(t.shots[0].start==physical.start and t.shots[0].end==physical.end and t.shots[0].keyframes==physical.keyframes and t.shots[0].camera==physical.camera and t.shots[0].action==physical.action,"dialogue save never changes physical or camera data")
    check(not t.set_dialogue_lines(0,[{"actor_id":"actor_c","text":"Wrong scene"}]),"reject actor from a different scene")
    check(t.shots[0].dialogue_lines==lines,"rejected mapping preserves existing lines")
    check(t.set_dialogue_lines(1,[{"actor_id":"actor_c","text":"New scene words"}]),"second scene speaker mapping")
    var effective=t.dialogue_for_shot(0)
    check(effective=="S2 (Alex) says: First words\nS1 (Alex) says: Second words\nAdditional dialogue text: Legacy pasted words","ordered speaker codes and original legacy words")
    check(t.dialogue_for_shot(1)=="S3 (Chris) says: New scene words","global identity numbering persists across scenes")
    var draft=t.to_dict()
    check(draft.shots[0].dialogue=="Legacy pasted words","editable save retains original free text")
    var wire=t.wire_dict()
    check(wire.shots[0].dialogue==effective and wire.shots[0].dialogue_legacy=="Legacy pasted words","phone wire includes ready-to-render speaker text")
    check(Exchange.shot_ready(Exchange.new_manifest("dialogue_test",wire),wire,0,{}).shot.dialogue==effective,"bridge handoff carries compiled mapping")
    var restored=Timeline.new()
    check(restored.from_dict(JSON.parse_string(JSON.stringify(wire))),"reopen exported timeline")
    check(restored.dialogue_for_shot(0)==effective and restored.shots[0].dialogue=="Legacy pasted words","no duplicated dialogue when reopening wire data")
    var saved=Timeline.new()
    check(saved.from_dict(JSON.parse_string(JSON.stringify(draft))) and saved.dialogue_for_shot(0)==effective,"editable project JSON roundtrip")
    var prompt=t.compile_prompt()
    check(prompt.find("S2 (Alex) says: First words")<prompt.find("S1 (Alex) says: Second words"),"prompt preserves line order")
    var root="user://director_dialogue_"+Crypto.new().generate_random_bytes(8).hex_encode()
    check(DirAccess.make_dir_recursive_absolute(ProjectSettings.globalize_path(root))==OK,"create test directory")
    var guide=root.path_join("guide.png")
    check(Image.create_empty(2,2,false,Image.FORMAT_RGB8).save_png(guide)==OK,"write valid PNG fixture")
    for shot in t.shots:
        shot.start_guide=guide
        shot.end_guide=guide
        for key in shot.keyframes:key.guide=guide
    var path=root.path_join("dialogue.zip")
    check(Bundle.write(path,t,scene,"").begins_with("Director project exported"),"export mapped dialogue")
    var zip=ZIPReader.new()
    if zip.open(path)==OK:
        var zipped=JSON.parse_string(zip.read_file("Workflow/timeline.json").get_string_from_utf8())
        check(zipped.shots[0].dialogue==effective,"ZIP timeline carries compiled speaker mapping")
        check(zip.read_file("Workflow/prompt.txt").get_string_from_utf8().contains("S2 (Alex) says: First words"),"ZIP H3 prompt carries speaker mapping")
        zip.close()
    else:check(false,"ZIP opens")
    # Removing a mapped actor from every stored pose must not silently
    # remap their words onto the other same-named actor.
    t.shots[0].start.items=[a]
    t.shots[0].end.items=[a]
    t.shots[0].keyframes[0].scene.items=[a]
    check(not t.dialogue_issues().is_empty(),"orphaned speaker is reported")
    check(Bundle.write(root.path_join("invalid.zip"),t,scene,"").begins_with("Export failed: shot 1"),"export rejects orphaned speaker mapping")
    check(t.set_dialogue_lines(0,[]),"clear mapped lines explicitly")
    check(t.dialogue_for_shot(0)=="Legacy pasted words","clear mapping does not delete pasted text")
    print("Director mapped dialogue regression: ", "PASS" if failures==0 else "FAIL ("+str(failures)+")")
    quit(0 if failures==0 else 1)
