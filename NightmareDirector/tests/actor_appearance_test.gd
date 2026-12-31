extends SceneTree
const Appearance=preload("res://actor_appearance.gd")
const Timeline=preload("res://shot_timeline.gd")
const Bundle=preload("res://project_bundle.gd")
const Exchange=preload("res://shot_exchange.gd")

class NativeFilePickerDouble extends RefCounted:
    signal android_file_selected(path: String)
    signal android_file_cancelled
    signal android_file_saved
    signal android_file_error(message: String,terminal: bool)
    var picks: Array[String]=[]
    var saves: Array[Dictionary]=[]
    func pick_android_file(role: String):
        picks.append(role)
    func save_android_file(path: String,filename: String):
        saves.append({"path":path,"filename":filename})
    func stop_group_recovery():
        pass

func _initialize():
    call_deferred("_run")

func _fixture() -> PackedScene:
    var node=Node3D.new()
    var rig=Skeleton3D.new()
    node.add_child(rig)
    rig.owner=node
    rig.add_bone("Hips")
    var mesh=MeshInstance3D.new()
    mesh.mesh=BoxMesh.new()
    node.add_child(mesh)
    mesh.owner=node
    var packed=PackedScene.new()
    assert(packed.pack(node)==OK)
    node.free()
    return packed

func _photo(color: Color) -> String:
    var img=Image.create_empty(8,8,false,Image.FORMAT_RGB8)
    img.fill(color)
    var path="user://appearance_"+str(Time.get_ticks_usec())+".png"
    assert(img.save_png(path)==OK)
    return path

func _actor(scene: Dictionary,id: String) -> Dictionary:
    for item in scene.items:
        if item.id==id:return item
    return {}

func _run():
    var editor=load("res://main.tscn").instantiate()
    var fixture=_fixture()
    editor.loaded_assets={"slim_man":fixture,"slim_woman":fixture}
    root.add_child(editor)
    await process_frame
    var a: String=editor.items[0].id
    var b: String=editor.items[1].id
    var red=_photo(Color.RED)
    var green=_photo(Color.GREEN)
    assert(editor.timeline.append_shot(editor.snapshot(),true)==0)
    assert(editor.timeline.append_shot(editor.snapshot(),false)==1)
    editor.shot_index=0
    editor._refresh_shots()
    var project: String=editor.project_id
    var instance_id: int=editor._find(a).node.get_instance_id()
    # The Android JNISingleton dispatches through its own method map, which
    # Object.has_method() does not inspect in Godot 4.4.1. A headless scripted
    # double does expose its own methods, so enforce this native ABI rule
    # separately instead of letting the test double conceal a production bug.
    var editor_source=FileAccess.get_file_as_string("res://scene_editor.gd")
    # Ambiguous atlas body slots must not fabricate an unrequested shirt.
    assert(not editor_source.contains('display.top=cut if not cut.is_empty() else "shirt"'))
    assert(editor_source.contains('if not display.has("top") and not cut.is_empty():'))
    assert(not editor_source.contains('wifi_direct.has_method("pick_android_file")'))
    assert(not editor_source.contains('wifi_direct.has_method("save_android_file")'))
    assert(not editor_source.contains('wifi_direct.has_method("analyse_director_character_views")'))
    # A missing or incompatible plugin fails closed without leaving a request busy.
    assert(not editor._launch_native_pick("character",a,project,instance_id))
    assert(not editor._native_save_file(red,"project.json"))
    editor.wifi_direct=RefCounted.new()
    assert(not editor._launch_native_pick("character",a,project,instance_id))
    assert(not editor._native_save_file(red,"project.json"))
    assert(not editor._native_picker_busy())
    # Exercise the native picker dispatch and result lifecycle.
    var native_picker=NativeFilePickerDouble.new()
    editor.wifi_direct=native_picker
    assert(editor._native_picker_available())
    assert(editor._launch_native_pick("character",a,project,instance_id))
    assert(native_picker.picks==["character"])
    assert(not editor._launch_native_pick("background","",project,0))
    assert(not editor._native_save_file(red,"project.json"))
    assert(editor.android_pick_role=="character")
    editor._android_file_error("Picker busy",false)
    assert(editor.android_pick_role=="character")
    editor._select(b)
    editor._android_file_selected(red)
    assert(not editor._native_picker_busy())
    # A duplicate or late callback cannot change the currently selected actor.
    editor._android_file_selected(green)
    var ref_a: String=editor._find(a).reference
    assert(not ref_a.is_empty() and FileAccess.file_exists(ref_a))
    assert(editor._find(b).get("reference","").is_empty())
    for shot in editor.timeline.shots:
        assert(_actor(shot.start,a).reference==ref_a and _actor(shot.end,a).reference==ref_a)
    assert(editor._launch_native_pick("character",b,"different_project",editor._find(b).node.get_instance_id()))
    editor._android_file_selected(green)
    assert(editor._find(b).get("reference","").is_empty())
    assert(editor._launch_native_pick("character",b,project,editor._find(b).node.get_instance_id()))
    editor._android_file_cancelled()
    assert(not editor._native_picker_busy())
    editor._android_file_selected(green)
    assert(editor._find(b).get("reference","").is_empty())
    assert(editor._native_save_file(editor._project_save_path(),"project.json"))
    assert(native_picker.saves.size()==1)
    assert(not editor._launch_native_pick("character",b,project,editor._find(b).node.get_instance_id()))
    editor._android_file_selected(green)
    assert(editor.android_save_pending)
    editor._android_file_error("File provider rejected save",true)
    assert(not editor._native_picker_busy())
    assert(editor._native_save_file(editor._project_save_path(),"project.json"))
    editor._android_file_saved()
    assert(not editor._native_picker_busy())
    assert(editor._launch_native_pick("character",b,project,editor._find(b).node.get_instance_id()))
    editor._android_file_selected(green)
    var ref_b: String=editor._find(b).reference
    assert(ref_b!=ref_a)
    for i in range(editor.items.size()):
        var item=editor.items[i]
        if item.id in [a,b]:
            assert(editor.item_menu.get_item_icon(i)!=null)
            assert(editor.item_menu.get_item_icon(i).get_width()<=40)
    assert(editor._actor_reference_thumbnail(ref_a)!=editor._actor_reference_thumbnail(ref_b))
    var invalid_path=editor.ASSET_DIR.path_join("invalid_reference.png")
    var invalid_file=FileAccess.open(invalid_path,FileAccess.WRITE)
    invalid_file.store_string("not an image")
    invalid_file.close()
    assert(not editor._assign_actor_reference(a,invalid_path))
    assert(editor._find(a).reference==ref_a)
    DirAccess.remove_absolute(ProjectSettings.globalize_path(invalid_path))

    editor._select(a)
    var before=editor.snapshot()
    editor._edit_wardrobe()
    var dialog: ConfirmationDialog
    for candidate in editor.find_children("*","ConfirmationDialog",true,false):
        if candidate.title.begins_with("Character wardrobe"):dialog=candidate
    assert(dialog!=null)
    assert(dialog.find_child("ActorIdentityThumbnail",true,false).texture!=null)
    dialog.find_child("Wardrobe_top",true,false).text="plain blue jacket"
    dialog.canceled.emit()
    await process_frame
    assert(editor.snapshot()==before)
    editor._edit_wardrobe()
    for candidate in editor.find_children("*","ConfirmationDialog",true,false):
        if candidate.title.begins_with("Character wardrobe"):dialog=candidate
    dialog.find_child("Wardrobe_top",true,false).text="plain white hoodie"
    dialog.find_child("Wardrobe_bottom",true,false).text="blue jeans"
    dialog.find_child("Wardrobe_footwear",true,false).text="sneakers"
    dialog.confirmed.emit()
    await process_frame
    assert(editor._find(a).wardrobe.top=="plain white hoodie")
    assert(not editor._find(b).has("wardrobe"))
    assert(editor._find(a).reference==ref_a)
    assert(editor._bone_snapshot(editor._find(a))==_actor(before,a).bones)
    assert(not editor._set_actor_wardrobe(a,{"top":"one\ntwo"}))
    assert(not editor._set_actor_wardrobe(a,{"body_type":"different"}))
    # Explicit clothing at an interior pose, then explicit return to
    # reference outfit at the ending pose.
    var first=editor.snapshot()
    assert(editor.timeline.set_boundary(0,"start",first,red))
    assert(editor._set_actor_wardrobe(a,{"top":"black coat","bottom":"blue jeans"}))
    assert(editor.timeline.set_keyframe(0,27,editor.snapshot(),red,"clothing change"))
    assert(editor._set_actor_wardrobe(a,{}))
    assert(editor.timeline.set_boundary(0,"end",editor.snapshot(),green))
    assert(editor.timeline.set_boundary(1,"end",editor.snapshot(),green))
    editor.timeline.shots[0].action="Walk across the park."
    var wire=editor.timeline.wire_dict()
    var compiled: String=wire.shots[0].action
    assert(compiled.contains("S1") and compiled.contains("plain white hoodie") and compiled.contains("black coat") and compiled.contains("return to the clothing defined") and compiled.contains("preserve face, hair and body proportions"))
    assert(wire.shots[0].action_legacy=="Walk across the park.")
    assert(not wire.shots[1].action.contains("black coat"))
    var imported=Timeline.new()
    assert(imported.from_dict(JSON.parse_string(JSON.stringify(wire))))
    assert(imported.wire_dict().shots[0].action==compiled)
    assert(imported.characters()[0].reference==ref_a and imported.characters()[1].reference==ref_b)
    # Timeline restore rejects malformed wardrobe independently of identity.
    var invalid=first.duplicate(true)
    _actor(invalid,a).wardrobe={"top":123}
    assert(not editor.restore_snapshot(invalid))
    assert(not editor.timeline.set_boundary(0,"end",invalid))
    # Conflicting legacy references may be inspected but never exported or sent.
    var conflict=editor.timeline.to_dict()
    # Keep the new explicit front-view metadata coherent while injecting
    # the original conflicting identity regression.
    var conflicting_actor=_actor(conflict.shots[0].keyframes[0].scene,a)
    conflicting_actor.reference=ref_b
    if conflicting_actor.has("photo_views"):conflicting_actor.photo_views.front=ref_b
    assert(imported.from_dict(conflict))
    assert(not imported.identity_issues().is_empty())
    var destination="user://appearance_test_"+str(Time.get_ticks_usec())+".zip"
    assert(Bundle.write(destination,imported,editor.snapshot(),"").contains("conflicting actor"))
    assert(imported.set_actor_reference(a,ref_a))
    assert(imported.identity_issues().is_empty())
    assert(Bundle.write(destination,imported,editor.snapshot(),"").begins_with("Director project exported"))
    var zip=ZIPReader.new()
    assert(zip.open(destination)==OK)
    var archived=JSON.parse_string(zip.read_file("Workflow/timeline.json").get_string_from_utf8())
    assert(_actor(archived.shots[0].start,a).reference.begins_with("Assets/"))
    assert(_actor(archived.shots[0].start,a).wardrobe.top=="plain white hoodie")
    assert(archived.shots[0].action.contains("black coat"))
    zip.close()
    # Active/finished requests protect a stable identity; wardrobe edits
    # remain separately editable and do not rewrite immutable request state.
    editor.exchange_manifest=Exchange.new_manifest(project,editor.timeline.to_dict())
    assert(Exchange.mark_generating(editor.exchange_manifest,0))
    assert(not editor._assign_actor_reference(a,ref_b))
    assert(editor._find(a).reference==ref_a)
    editor.exchange_manifest={}
    assert(editor.restore_snapshot(first))
    assert(editor._find(a).wardrobe.top=="plain white hoodie")
    editor._accept_picked_file("character",a,green,project,instance_id)
    assert(editor._find(a).reference==ref_a) # old actor instance replaced
    # A fresh actor can intentionally duplicate an outfit, not share mutable wardrobe data.
    editor._select(a)
    editor.duplicate_selected()
    var duplicate_id: String=editor.selected_id
    assert(duplicate_id!=a and editor._find(duplicate_id).wardrobe==editor._find(a).wardrobe)
    assert(editor._set_actor_wardrobe(duplicate_id,{"top":"red shirt"}))
    assert(editor._find(a).wardrobe.top=="plain white hoodie")
    # Open a real portable editable backup through the editor, retaining
    # identities and wardrobe while isolating the new copy's render journal.
    var portable="user://appearance_backup_"+str(Time.get_ticks_usec())+".zip"
    var saved={"schema":3,"project_id":project,"scene":editor.snapshot(),"timeline":editor.timeline.to_dict(),"soundtrack":""}
    assert(Bundle.write_backup(portable,saved)=="Editable backup saved.")
    assert(editor._launch_native_pick("project","",project,0))
    editor._android_file_selected(portable)
    assert(not editor._native_picker_busy())
    assert(editor.project_id!=project and editor.exchange_manifest.is_empty())
    assert(editor._find(a).reference==ref_a and editor._find(a).wardrobe.top=="plain white hoodie")
    assert(editor._find(duplicate_id).wardrobe.top=="red shirt")
    assert(editor.timeline.shots[0].keyframes[0].note=="clothing change")
    assert(editor.timeline.shots[0].action=="Walk across the park.")
    assert(FileAccess.file_exists(editor._project_save_path()))
    DirAccess.remove_absolute(ProjectSettings.globalize_path(portable))
    DirAccess.remove_absolute(ProjectSettings.globalize_path(destination))
    DirAccess.remove_absolute(ProjectSettings.globalize_path(red))
    DirAccess.remove_absolute(ProjectSettings.globalize_path(green))
    # The native double must not remain installed during ordinary shutdown.
    editor.wifi_direct=null
    print("DIRECTOR_NATIVE_FILE_PICKER_REGRESSIONS_PASSED")
    print("DIRECTOR_ACTOR_APPEARANCE_REGRESSIONS_PASSED")
    quit(0)
