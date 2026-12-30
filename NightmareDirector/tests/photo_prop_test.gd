extends SceneTree
const Photo=preload("res://photo_prop.gd")
const Contact=preload("res://contact_pose.gd")
const Timeline=preload("res://shot_timeline.gd")
const Bundle=preload("res://project_bundle.gd")
const Media=preload("res://director_media_transfer.gd")

class PickerDouble extends RefCounted:
    signal android_file_selected(path: String)
    signal android_file_cancelled
    signal android_file_saved
    signal android_file_error(message: String,terminal: bool)
    var role=""
    func pick_android_file(value: String):role=value

func _initialize():
    call_deferred("_run")

func _row(scene: Dictionary,id: String) -> Dictionary:
    for row in scene.items:
        if row.id==id:return row
    return {}

func _check_grip(editor,id: String,actor_id: String):
    var prop=editor._find(id)
    var hand=Contact.hand_marker(editor._rig(editor._find(actor_id)),prop.grip.hand)
    assert(not hand.is_empty())
    assert(prop.node.to_global(Contact.point(prop.grip.anchor)).distance_to(hand.transform.origin)<.005)

func _check_support(editor,id: String,actor_id: String):
    var actor=editor._find(actor_id)
    var rig=editor._rig(actor)
    rig.force_update_all_bone_transforms()
    var actual=rig.to_global(rig.get_bone_global_pose(Contact.pelvis(rig)).origin)
    assert(actual.distance_to(editor._find(id).node.to_global(Contact.point(actor.support.anchor)))<.005)

func _run():
    var editor=load("res://main.tscn").instantiate()
    editor.skip_project_restore=true
    root.add_child(editor)
    await process_frame
    assert(editor.items.size()==3)
    var actor: String=editor.items[0].id
    var other: String=editor.items[1].id
    var suffix=str(Time.get_ticks_usec())
    var source="user://photo_object_"+suffix+".png"
    var image=Image.create_empty(80,40,false,Image.FORMAT_RGBA8)
    image.fill(Color(1,0,1))
    image.fill_rect(Rect2i(0,0,40,40),Color(0,1,0))
    assert(image.save_png(source)==OK)
    # The bridge is not involved in image picking: use the real Godot
    # callback and a test double solely for the Android Activity handoff.
    var picker=PickerDouble.new()
    editor.wifi_direct=picker
    assert(editor._launch_native_pick("object_image","",editor.project_id,0))
    assert(picker.role=="object_image")
    editor._android_file_cancelled()
    editor._android_file_selected(source)
    assert(editor.items.size()==3)
    assert(editor._launch_native_pick("object_image","","obsolete-project",0))
    editor._android_file_selected(source)
    assert(editor.items.size()==3)
    assert(editor._launch_native_pick("object_image","",editor.project_id,0))
    editor._android_file_selected(source)
    assert(not editor._native_picker_busy() and editor.items.size()==4)
    editor._android_file_selected(source)
    assert(editor.items.size()==4)
    var id: String=editor.selected_id
    var prop=editor._find(id)
    assert(prop.preset==Photo.PRESET and prop.asset!=source)
    assert(Photo.load_image(prop.asset).get_size()==Vector2i(80,40))
    assert(is_equal_approx(float(prop.photo_prop.dimensions[0])/float(prop.photo_prop.dimensions[1]),2.0))
    assert(editor.item_menu.get_item_icon(editor.item_menu.selected)!=null)
    var mesh=prop.node.get_node("PhotoGeometry/PhotoFront")
    var texture=mesh.material_override.albedo_texture
    assert(texture.get_image().get_pixel(2,2).g>.9)
    assert(texture.get_image().get_pixel(75,2).r>.9)
    DirAccess.remove_absolute(ProjectSettings.globalize_path(source))
    var dialog: ConfirmationDialog
    for candidate in editor.find_children("*","ConfirmationDialog",true,false):
        if candidate.title=="Photo object settings":dialog=candidate
    assert(dialog!=null)
    dialog.find_child("PhotoObjectName",true,false).text="Personal sign"
    dialog.find_child("PhotoWidth",true,false).value=1.2
    dialog.find_child("PhotoHeight",true,false).value=.6
    dialog.find_child("PhotoDepth",true,false).value=.08
    dialog.confirmed.emit()
    await process_frame
    assert(prop.label=="Personal sign")
    assert(Photo.dimensions(prop.photo_prop).is_equal_approx(Vector3(1.2,.6,.08)))
    var collider=prop.node.find_children("*","CollisionShape3D",true,false)[0]
    assert(collider.shape.size.is_equal_approx(Vector3(1.2,.6,.08)))
    editor.move_item(id,Vector3(5,.25,0))
    editor._select(id)
    editor.rotation_boxes[1].value=25
    editor.scale_box.value=1.25
    assert(prop.node.position.is_equal_approx(Vector3(5,.25,0)))
    assert(is_equal_approx(prop.node.rotation_degrees.y,25))
    assert(prop.node.scale.is_equal_approx(Vector3.ONE*1.25))
    editor.rotation_boxes[1].value=0
    editor.tracked_subjects.clear()
    assert(DisplayServer.get_name()!="headless")
    editor.render_camera.position=Vector3(5,.625,3)
    editor.render_camera.look_at(Vector3(5,.625,0),Vector3.UP)
    await process_frame
    var guide: String=await editor._capture_guide()
    assert(not guide.is_empty())
    var rendered=Image.load_from_file(guide)
    var green=0
    var magenta=0
    for y in range(0,rendered.get_height(),4):
        for x in range(0,rendered.get_width(),4):
            var pixel=rendered.get_pixel(x,y)
            if pixel.g>.65 and pixel.r<.25 and pixel.b<.25:green+=1
            if pixel.r>.65 and pixel.b>.65 and pixel.g<.25:magenta+=1
    assert(green>30 and magenta>30)
    print("DIRECTOR_PHOTO_PROP_PIXELS_PASSED ",green," ",magenta)
    assert(editor.attach_hand_grip(actor,id,"right",[.3,.3,.04]))
    _check_grip(editor,id,actor)
    editor.move_item(actor,Vector3(-1,0,1))
    _check_grip(editor,id,actor)
    editor._select(id)
    editor.rotation_boxes[0].value=40
    editor.scale_box.value=.75
    _check_grip(editor,id,actor)
    assert(not editor.set_photo_prop(id,{"face":"top","dimensions":[1,.5,2]},"Changed"))
    # A second photo-object uses a horizontal image and an authored
    # furniture surface, not merely a billboard floating beside the actor.
    var bed: String=editor.add_prop(Photo.PRESET,Vector3(2,0,1),"","Personal platform",prop.asset,{"face":"top","dimensions":[1.3,.45,2]})
    assert(not bed.is_empty())
    assert(editor._find(bed).node.get_node("PhotoGeometry/PhotoTop").material_override.albedo_texture!=null)
    assert(not editor.pose_on_support(other,bed))
    var marker={"mode":"lying","surface":[0,.45,0],"rotation":[0,0,0,1],"clearance":.10}
    assert(not editor.set_support_marker(bed,{"mode":"lying","surface":[0,.2,0],"rotation":[0,0,0,1],"clearance":.10}))
    assert(editor.set_support_marker(bed,marker))
    assert(editor.pose_on_support(other,bed))
    _check_support(editor,bed,other)
    editor.move_item(bed,Vector3(3,.1,-1))
    editor._select(bed)
    editor.rotation_boxes[1].value=35
    editor.scale_box.value=1.25
    _check_support(editor,bed,other)
    _check_grip(editor,id,actor)
    assert(not editor.attach_hand_grip(actor,bed,"left",[0,.45,0]))
    assert(not editor.set_photo_prop(bed,{"face":"front","dimensions":[1,.5,2]},"Changed"))
    var saved=editor.snapshot()
    assert(Contact.valid_scene(saved))
    var prior_node=editor._find(bed).node
    var invalid=saved.duplicate(true)
    _row(invalid,bed).photo_prop.dimensions[0]=0
    assert(not editor.restore_snapshot(invalid))
    assert(editor._find(bed).node==prior_node)
    invalid=saved.duplicate(true)
    _row(invalid,id).asset="user://missing_photo.png"
    assert(not editor.restore_snapshot(invalid))
    assert(editor.restore_snapshot(saved))
    _check_support(editor,bed,other)
    _check_grip(editor,id,actor)
    editor._select(bed)
    editor.duplicate_selected()
    var copy=editor._find(editor.selected_id)
    assert(copy.id!=bed and copy.photo_prop==editor._find(bed).photo_prop and copy.asset==editor._find(bed).asset)
    assert(editor.set_support_marker(copy.id,{}))
    assert(editor.set_photo_prop(copy.id,{"face":"front","dimensions":[.5,.5,.5]},"Independent copy"))
    assert(editor._find(bed).photo_prop.face=="top")
    editor.remove_selected()
    var timeline=Timeline.new()
    assert(timeline.append_shot(saved,true)==0)
    timeline.shots[0].action="Hold the sign and rest on the platform."
    assert(timeline.set_boundary(0,"start",saved,guide))
    assert(timeline.set_boundary(0,"end",editor.snapshot(),guide))
    var wire=timeline.wire_dict()
    assert(wire.shots[0].action.contains("Personal sign") and wire.shots[0].action.contains("lies on Personal platform"))
    var reloaded=Timeline.new()
    assert(reloaded.from_dict(JSON.parse_string(JSON.stringify(wire))))
    assert(_row(reloaded.shots[0].start,id).photo_prop==_row(saved,id).photo_prop)
    var archive="user://photo_export_"+suffix+".zip"
    assert(Bundle.write(archive,timeline,saved,"").begins_with("Director project exported"))
    var zip=ZIPReader.new()
    assert(zip.open(archive)==OK)
    var archived=JSON.parse_string(zip.read_file("Workflow/timeline.json").get_string_from_utf8())
    var archived_prop=_row(archived.shots[0].start,id)
    assert(archived_prop.asset.begins_with("Assets/"))
    assert(zip.file_exists(archived_prop.asset))
    assert(archived_prop.photo_prop==_row(saved,id).photo_prop)
    zip.close()
    var path="user://photo_backup_"+suffix+".zip"
    assert(Bundle.write_backup(path,{"schema":3,"project_id":editor.project_id,"scene":saved,"timeline":timeline.to_dict(),"soundtrack":""})=="Editable backup saved.")
    editor._load_project_path(path)
    _check_support(editor,bed,other)
    _check_grip(editor,id,actor)
    assert(editor._find(id).label=="Personal sign" and editor.timeline.shots.size()==1)
    var media=Media.stage({"shot":wire.shots[0]},"user://photo_transfer_"+suffix)
    assert(Media.valid_manifest(media))
    var found=false
    for asset in media.assets:
        if asset.sha256==FileAccess.get_sha256(editor._find(id).asset):found=true
    assert(found)
    editor.wifi_direct=null
    print("DIRECTOR_PHOTO_PROP_INTERACTION_AND_PERSISTENCE_PASSED")
    quit(0)
