extends SceneTree
const Studio=preload("res://studio_environment.gd")
const Timeline=preload("res://shot_timeline.gd")
const Bundle=preload("res://project_bundle.gd")
const Exchange=preload("res://shot_exchange.gd")
const Media=preload("res://director_media_transfer.gd")

class GalleryDouble extends RefCounted:
    signal android_file_selected(path: String)
    signal android_file_cancelled
    signal android_file_saved
    signal android_file_error(message: String,terminal: bool)
    var role=""
    func pick_android_file(value: String):role=value

func _initialize():
    call_deferred("_run")

func _photo(path: String,first: Color,second: Color) -> void:
    var image=Image.create_empty(128,128,false,Image.FORMAT_RGB8)
    image.fill(first)
    image.fill_rect(Rect2i(64,0,64,128),second)
    assert(image.save_png(path)==OK)

func _pixels(image: Image,predicate: Callable) -> int:
    var count=0
    for y in range(0,image.get_height(),4):
        for x in range(0,image.get_width(),4):
            if predicate.call(image.get_pixel(x,y)):count+=1
    return count

func _run():
    assert(DisplayServer.get_name()!="headless")
    var editor=load("res://main.tscn").instantiate()
    editor.skip_project_restore=true
    root.add_child(editor)
    await process_frame
    var studio=editor.studio_room
    assert(studio.oak_floor.visible and studio.walls.visible)
    assert(not editor.background_backing.visible and not editor.render_background_backing.visible)
    assert(not studio.grid.visible and not studio.mirror.visible)
    assert(studio.mirror_viewport.render_target_update_mode==SubViewport.UPDATE_DISABLED)
    assert(editor.camera.cull_mask & Studio.GUIDE_LAYER==0)
    assert(editor.render_camera.cull_mask & Studio.FLOOR_LAYER==0)
    assert(editor.render_camera.cull_mask & Studio.EDITOR_LAYER==0)
    # Actual oak floor in the main viewport, not merely a named material.
    editor.camera.position=Vector3(5,3,4)
    editor.camera.look_at(Vector3(5,0,0),Vector3.UP)
    await process_frame
    await RenderingServer.frame_post_draw
    var room=root.get_texture().get_image()
    var oak=room.get_pixel(room.get_width()/2,room.get_height()/2)
    print("Studio floor sample: ",oak)
    assert(oak.r>oak.g+.06 and oak.g>oak.b+.025 and oak.r<.88)
    print("DIRECTOR_STUDIO_OAK_PIXELS_PASSED ",oak)
    # Activate the real settings dialog and check both independent toggles.
    editor._edit_studio()
    var dialog: ConfirmationDialog
    for candidate in editor.find_children("*","ConfirmationDialog",true,false):
        if candidate.title=="Background and studio":dialog=candidate
    assert(dialog!=null)
    dialog.find_child("StudioGrid",true,false).button_pressed=true
    assert(studio.grid.visible)
    dialog.find_child("StudioFloor",true,false).button_pressed=false
    assert(not studio.oak_floor.visible and studio.grid.visible)
    dialog.canceled.emit()
    await process_frame
    assert(studio.oak_floor.visible and not studio.grid.visible)
    # Mirror's reflection camera includes real scene geometry, but excludes
    # the wall itself and editor controls. Verify actual reflected pixels.
    editor.camera.position=Vector3(0,1.5,3)
    editor.camera.look_at(Vector3(0,1.5,Studio.WALL_Z),Vector3.UP)
    var probe=editor.box(editor.stage,Vector3(.8,.8,.8),Vector3(2,1.5,4.5),Color.MAGENTA)
    var probe_mat=StandardMaterial3D.new()
    probe_mat.albedo_color=Color.MAGENTA
    probe_mat.shading_mode=BaseMaterial3D.SHADING_MODE_UNSHADED
    probe.material_override=probe_mat
    var mirror_state=editor.studio_options.duplicate(true)
    mirror_state.mirror=true
    assert(editor.apply_studio_options(mirror_state))
    await process_frame
    await RenderingServer.frame_post_draw
    await process_frame
    await RenderingServer.frame_post_draw
    assert(studio.mirror.visible)
    assert(studio.mirror_viewport.render_target_update_mode==SubViewport.UPDATE_ALWAYS)
    assert(studio.mirror_viewport.size.x<=512 and studio.mirror_viewport.size.y<=512)
    assert(studio.mirror_camera.global_position.z<Studio.WALL_Z)
    var magenta=func(p: Color):return p.r>.60 and p.b>.60 and p.g<.3
    var reflected=studio.mirror_viewport.get_texture().get_image()
    print("Mirror viewport magenta pixels: ",_pixels(reflected,magenta))
    assert(_pixels(reflected,magenta)>5)
    var reflected_room=root.get_texture().get_image()
    print("Mirror main viewport magenta pixels: ",_pixels(reflected_room,magenta))
    assert(_pixels(reflected_room,magenta)>5)
    mirror_state.mirror=false
    assert(editor.apply_studio_options(mirror_state))
    await process_frame
    await RenderingServer.frame_post_draw
    assert(not studio.mirror.visible and studio.mirror_viewport.render_target_update_mode==SubViewport.UPDATE_DISABLED)
    assert(_pixels(root.get_texture().get_image(),magenta)==0)
    probe.queue_free()
    print("DIRECTOR_STUDIO_MIRROR_PIXELS_PASSED")
    var suffix=str(Time.get_ticks_usec())
    var path="user://studio_background_"+suffix+".png"
    var second_path="user://studio_background_next_"+suffix+".png"
    _photo(path,Color(0,1,0),Color(0,0,1))
    _photo(second_path,Color(1,0,0),Color(1,1,0))
    var picker=GalleryDouble.new()
    editor.wifi_direct=picker
    assert(editor._launch_native_pick("background","",editor.project_id,0))
    assert(picker.role=="background")
    editor._android_file_selected(path)
    assert(not editor._native_picker_busy())
    var stored: String=editor.background_path
    assert(stored!=path and FileAccess.file_exists(stored))
    assert(not studio.walls.visible and not studio.oak_floor.visible and not studio.grid.visible)
    assert(editor.background_rect.texture==editor.render_background_rect.texture)
    for candidate in editor.find_children("*","ConfirmationDialog",true,false):
        if candidate.title=="Background and studio":dialog=candidate
    assert(dialog!=null)
    # Actual pixel orientation changes in a guide with the photo rotated,
    # shifted and zoomed by the dialog, while the actors remain independent.
    dialog.find_child("BackgroundRotation",true,false).value=180
    dialog.find_child("BackgroundZoom",true,false).value=130
    dialog.find_child("BackgroundX",true,false).value=10
    dialog.find_child("BackgroundY",true,false).value=-5
    assert(is_equal_approx(editor.render_background_rect.rotation_degrees,180))
    assert(is_equal_approx(editor.studio_options.offset[0],.1))
    dialog.confirmed.emit()
    await process_frame
    assert(is_equal_approx(editor.studio_options.zoom,1.3))
    editor.tracked_subjects.clear()
    editor.render_camera.position=Vector3(0,8,0)
    editor.render_camera.rotation=Vector3.ZERO
    editor.director_bridge.control_state.H3_SETTINGS={"width":640,"height":384,"frames":56,"fps":24.0}
    await process_frame
    var guide: String=await editor._capture_guide()
    assert(not guide.is_empty())
    var rendered=Image.load_from_file(guide)
    assert(rendered.get_size()==Vector2i(640,384))
    var left=rendered.get_pixel(80,192)
    var right=rendered.get_pixel(560,192)
    print("Background samples: ",left," ",right)
    assert(left.b>.75 and left.g<.25 and right.g>.75 and right.b<.25)
    # Normalized offsets and zoom are recomputed after resizing a preview,
    # not accidentally fixed to the screen dimensions of the first import.
    assert(editor.render_background_rect.position.is_equal_approx((Vector2(editor.render_viewport.size)-editor.render_background_rect.size)*.5+Vector2(editor.render_viewport.size)*Vector2(.10,-.05)))
    var authored=editor.snapshot()
    var no_photo=authored.duplicate(true)
    no_photo.background=""
    no_photo.studio=Studio.defaults()
    var invalid=authored.duplicate(true)
    invalid.studio.zoom=0
    assert(not editor.restore_snapshot(invalid))
    assert(editor.background_path==stored)
    assert(not editor.timeline.valid_capture(invalid))
    assert(editor.restore_snapshot(no_photo))
    assert(studio.oak_floor.visible and not editor.background_rect.visible)
    assert(editor.restore_snapshot(authored))
    assert(editor.studio_options==authored.studio and editor.render_background_rect.rotation_degrees==180)
    var with_floor=editor.studio_options.duplicate(true)
    with_floor.floor=true
    with_floor.grid=true
    assert(editor.apply_studio_options(with_floor))
    assert(studio.oak_floor.visible and studio.grid.visible)
    assert(editor.render_camera.cull_mask & Studio.FLOOR_LAYER!=0)
    assert(editor.render_camera.cull_mask & Studio.EDITOR_LAYER==0)
    editor.render_camera.position=Vector3(5,3,4)
    editor.render_camera.look_at(Vector3(5,0,0),Vector3.UP)
    var floor_guide=Image.load_from_file(await editor._capture_guide())
    var oak_shot=floor_guide.get_pixel(floor_guide.get_width()/2,floor_guide.get_height()/2)
    print("Shot floor sample: ",oak_shot)
    assert(oak_shot.r>oak_shot.g+.06 and oak_shot.g>oak_shot.b+.025)
    assert(editor.restore_snapshot(authored))
    # Save individual backgrounds with each shot. Editing the next scene
    # cannot overwrite the prior shot’s environment reference payload.
    assert(editor.timeline.append_shot(authored,true)==0)
    assert(editor.timeline.set_boundary(0,"start",authored,guide))
    assert(editor.timeline.set_boundary(0,"end",authored,guide))
    var next=editor.import_photo(second_path)
    assert(editor.set_background(next))
    var next_scene=editor.snapshot()
    assert(editor.timeline.append_shot(next_scene,true)==1)
    var second_guide: String=await editor._capture_guide()
    assert(editor.timeline.set_boundary(1,"start",next_scene,second_guide))
    assert(editor.timeline.set_boundary(1,"end",next_scene,second_guide))
    assert(editor._shot_dispatch_references(0).background==stored)
    assert(editor._shot_dispatch_references(1).background==next)
    var wire=editor.timeline.wire_dict()
    var manifest=Exchange.new_manifest(editor.project_id,wire)
    var payload=Exchange.shot_ready(manifest,wire,0,editor._shot_dispatch_references(0))
    assert(payload.references.background==stored and payload.shot.start.studio==authored.studio)
    var media=Media.stage(payload,"user://studio_media_"+suffix)
    assert(Media.valid_manifest(media))
    var found=false
    for item in media.assets:
        if item.sources.has(stored):found=true
        assert(not item.sources.has(next))
    assert(found)
    var archive="user://studio_export_"+suffix+".zip"
    assert(Bundle.write(archive,editor.timeline,next_scene,"").begins_with("Director project exported"))
    var zip=ZIPReader.new()
    assert(zip.open(archive)==OK)
    var exported=JSON.parse_string(zip.read_file("Workflow/timeline.json").get_string_from_utf8())
    assert(exported.shots[0].start.studio==authored.studio)
    assert(exported.shots[0].start.background!=exported.shots[1].start.background)
    assert(zip.file_exists(exported.shots[0].start.background))
    zip.close()
    var backup="user://studio_backup_"+suffix+".zip"
    assert(Bundle.write_backup(backup,{"schema":3,"project_id":editor.project_id,"scene":next_scene,"timeline":editor.timeline.to_dict(),"soundtrack":""})=="Editable backup saved.")
    editor._load_project_path(backup)
    assert(editor.timeline.shots.size()==2)
    assert(editor.restore_snapshot(editor.timeline.shots[0].start))
    assert(editor.background_path==stored and editor.studio_options==authored.studio)
    assert(editor.restore_snapshot(editor.timeline.shots[1].start))
    assert(editor.background_path==next)
    assert(editor.set_background(""))
    assert(studio.oak_floor.visible and not studio.grid.visible and not editor.render_background_rect.visible)
    editor.wifi_direct=null
    print("DIRECTOR_STUDIO_BACKGROUND_TRANSFORM_AND_PERSISTENCE_PASSED")
    # Generated location sets are part of the real shared 3D world and
    # therefore must appear in guide PNGs, not just in the editor's UI.
    editor._new_project()
    editor._edit_studio()
    dialog=null
    for candidate in editor.find_children("*","ConfirmationDialog",true,false):
        if candidate.title=="Background and studio":dialog=candidate
    assert(dialog!=null)
    var location_picker=dialog.find_child("SceneLocation",true,false)
    assert(location_picker!=null and not location_picker.disabled)
    var bedroom_index=Studio.SETTINGS.keys().find("bedroom")
    location_picker.select(bedroom_index)
    location_picker.item_selected.emit(bedroom_index)
    assert(editor.studio_options.setting=="bedroom" and studio.location_set.visible)
    dialog.confirmed.emit()
    await process_frame
    assert(not studio.oak_floor.visible and not studio.guide_floor.visible and not studio.walls.visible)
    assert(editor.render_camera.cull_mask & Studio.SET_LAYER!=0)
    # Aim directly into the blue window inset, off the trim crossbar.
    editor.render_camera.position=Vector3(0,2.1,5)
    editor.render_camera.look_at(Vector3(-2.45,2.55,-5.2))
    editor.director_bridge.control_state.H3_SETTINGS={"width":640,"height":384,"frames":56,"fps":24.0}
    await process_frame
    var set_guide=await editor._capture_guide()
    assert(not set_guide.is_empty())
    var set_image=Image.load_from_file(set_guide)
    var blue=func(p: Color):return p.b>p.r+.06 and p.g>p.r+.035 and p.r>.30
    var blue_pixels=_pixels(set_image,blue)
    print("Location window pixels: ",blue_pixels)
    assert(blue_pixels>20)
    var saved_set=editor.snapshot()
    assert(editor.timeline.append_shot(saved_set)==0)
    assert(editor.set_background(stored))
    var hidden=editor.studio_options.duplicate(true)
    hidden.setting="bedroom"
    assert(editor.apply_studio_options(hidden) and not studio.location_set.visible)
    assert(editor.restore_snapshot(saved_set) and studio.location_set.visible)
    var winter=editor.studio_options.duplicate(true)
    winter.setting="snowy_park_night"
    assert(editor.apply_studio_options(winter))
    assert(studio.location_set.find_child("ParkGround",true,false)!=null)
    assert(editor.stage_env.background_color==Studio.sky_color("snowy_park_night"))
    editor.render_camera.position=Vector3(0,2.4,5)
    editor.render_camera.look_at(Vector3(0,1.0,-4.0))
    await process_frame
    var winter_guide=await editor._capture_guide()
    assert(not winter_guide.is_empty())
    var winter_image=Image.load_from_file(winter_guide)
    assert(winter_image.get_size()==set_image.get_size())
    var differences=0
    for y in range(0,winter_image.get_height(),8):
        for x in range(0,winter_image.get_width(),8):
            var first_pixel=winter_image.get_pixel(x,y)
            var second_pixel=set_image.get_pixel(x,y)
            if absf(first_pixel.r-second_pixel.r)+absf(first_pixel.g-second_pixel.g)+absf(first_pixel.b-second_pixel.b)>.15:differences+=1
    assert(differences>100)
    assert(editor.timeline.shots[0].start.studio.setting=="bedroom")
    print("DIRECTOR_LOCATION_SET_GUIDE_PIXELS_PASSED ",differences)
    quit(0)
