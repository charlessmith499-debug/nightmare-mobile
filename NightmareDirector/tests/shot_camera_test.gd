extends SceneTree
# Test real scene callbacks with a tiny rig fixture, plus actual shot PNG
# pixels under a graphical renderer. Headless mode verifies state/geometry.
const Timeline=preload("res://shot_timeline.gd")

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
    mesh.position.y=.8
    node.add_child(mesh)
    mesh.owner=node
    var packed=PackedScene.new()
    assert(packed.pack(node)==OK)
    node.free()
    return packed

func _run():
    var editor=load("res://main.tscn").instantiate()
    var fixture=_fixture()
    editor.loaded_assets={"slim_man":fixture,"slim_woman":fixture}
    root.add_child(editor)
    await process_frame
    await physics_frame
    assert(not editor.render_preview and not editor.render_preview_panel.visible)
    assert(editor.get_viewport().get_camera_3d()==editor.camera)
    assert(editor.render_viewport.get_camera_3d()==editor.render_camera)
    assert(editor.render_viewport.world_3d==editor.get_world_3d())
    assert(editor.render_viewport.render_target_update_mode==SubViewport.UPDATE_DISABLED)
    assert(editor.render_preview_image.texture==editor.render_viewport.get_texture())
    assert(editor.render_camera.cull_mask & editor.EDITOR_GIZMO_LAYER==0)
    assert(editor.selection_marker.layers==editor.EDITOR_GIZMO_LAYER)
    assert(editor.render_camera_marker.layers==editor.EDITOR_GIZMO_LAYER)
    assert(not editor.render_camera_marker.visible and editor.camera_pick_body.collision_layer==0)
    for part in editor.render_camera_marker.find_children("*","MeshInstance3D",true,false):
        assert(part.layers==editor.EDITOR_GIZMO_LAYER)
    # Camera markers are hidden and unpickable until the user enters camera mode.
    # Enter via the existing Camera action, then exercise the pick callback.
    editor._toggle_render_camera_preview()
    assert(editor.render_camera_marker.visible and editor.camera_pick_body.collision_layer!=0)
    editor.render_camera.position=Vector3(0,1.4,1.4)
    editor.render_camera.rotation=Vector3.ZERO
    editor._sync_render_camera_marker()
    await physics_frame
    await physics_frame
    var button=InputEventMouseButton.new()
    button.button_index=MOUSE_BUTTON_LEFT
    button.pressed=true
    button.position=editor.camera.unproject_position(editor.render_camera_marker.global_position)
    editor._unhandled_input(button)
    assert(editor.render_preview and editor.render_preview_panel.visible)
    assert(editor.selected_id.is_empty())
    assert(editor.render_camera_marker.visible)
    assert(editor.camera.current)
    var before=editor.render_camera.global_position
    assert(editor.dragging_render_camera)
    var motion=InputEventMouseMotion.new()
    motion.position=button.position+Vector2(24,12)
    editor._unhandled_input(motion)
    assert(not editor.render_camera.global_position.is_equal_approx(before))
    button.pressed=false
    editor._unhandled_input(button)
    assert(not editor.dragging_render_camera and editor.render_preview)
    # Orbit and lens controls are independent while the preview is live.
    editor._nudge_render_camera(Vector3(0,.2,0))
    editor.shot_camera_fields[1].value=30
    editor.shot_camera_fields[3].value=48
    assert(is_equal_approx(editor.render_camera.rotation_degrees.y,30))
    assert(is_equal_approx(editor.render_camera.fov,48))
    var shot_transform=editor.render_camera.global_transform
    editor.camera_yaw+=.35
    editor._update_camera()
    assert(editor.render_camera.global_transform.is_equal_approx(shot_transform))
    assert(editor.get_viewport().get_camera_3d()==editor.camera)
    assert(editor.render_camera_marker.global_transform.is_equal_approx(shot_transform))
    # Phone aspect controls preview/capture framing, not the editor orbit.
    editor.director_bridge.control_state={"H3_SETTINGS":{"width":1920,"height":1088,"frames":39,"fps":24}}
    editor._refresh_render_viewport_size()
    assert(editor.render_viewport.size==Vector2i(768,435))
    assert(editor.render_preview_label.text.contains("last phone"))
    editor.director_bridge.control_state.H3_SETTINGS.width=384
    editor.director_bridge.control_state.H3_SETTINGS.height=640
    editor._refresh_render_viewport_size()
    assert(editor.render_viewport.size==Vector2i(384,640))
    editor.director_bridge.control_state.H3_SETTINGS.width=2147483647
    editor._refresh_render_viewport_size()
    assert(editor.render_preview_label.text.contains("invalid phone aspect"))
    assert(editor.render_viewport.size.x<=editor.SHOT_GUIDE_MAX_EDGE)
    assert(editor._guide_capture_size()==Vector2i.ZERO)
    editor.director_bridge.control_state.H3_SETTINGS.width=1152
    assert(editor._guide_capture_size()==Vector2i(1152,640))
    editor.director_bridge.control_state.H3_SETTINGS.width=384
    editor._refresh_render_viewport_size()
    var baseline=editor.snapshot()
    var orbit=editor.camera.global_transform
    var actor=editor.items[0]
    editor._select(actor.id)
    editor._track_subjects(false)
    assert(editor.render_preview and editor.tracked_subjects==[actor.id])
    var before_move=editor.render_camera.global_basis
    actor.node.position.x+=1
    await process_frame
    editor._update_tracking()
    assert(not editor.render_camera.global_basis.is_equal_approx(before_move))
    assert(editor.camera.global_transform.is_equal_approx(orbit))
    editor._track_subjects(true)
    var group=editor.snapshot()
    assert(group.shot_camera.track.size()==2)
    assert(editor.restore_snapshot(group))
    assert(editor.tracked_subjects==group.shot_camera.track)
    editor.shot_camera_fields[3].value=51
    assert(editor.tracked_subjects.size()==2)
    editor.shot_camera_fields[1].value=33
    assert(editor.tracked_subjects.is_empty())
    group.shot_camera.track.append("unknown")
    assert(not editor.restore_snapshot(group))
    assert(editor.restore_snapshot(baseline))
    editor._set_render_camera_selected(true)
    var snapshot=editor.snapshot()
    var timeline=Timeline.new()
    assert(timeline.append_shot(snapshot,true)==0)
    assert(timeline.wire_dict().shots[0].start.shot_camera==snapshot.shot_camera)
    for invalid_value in [{},null,{"position":[0,0,0],"rotation":[0,0,0],"fov":"39"},{"position":[INF,0,0],"rotation":[0,0,0],"fov":39},{"position":[0,0,0],"rotation":[0,0,0],"fov":180}]:
        var invalid=snapshot.duplicate(true)
        invalid.shot_camera=invalid_value
        var prior=editor.snapshot()
        assert(not editor.restore_snapshot(invalid))
        assert(editor.snapshot()==prior)
        assert(timeline.append_shot(invalid,true)==-1)
        assert(not timeline.set_boundary(0,"end",invalid))
        assert(not timeline.set_keyframe(0,20,invalid))
        var invalid_timeline=timeline.to_dict()
        invalid_timeline.shots[0].end=invalid
        assert(not timeline.from_dict(invalid_timeline))
        assert(timeline.shots[0].end==snapshot)
    var close=editor.render_preview_panel.find_child("CloseShotPreview",true,false)
    assert(close is Button)
    close.pressed.emit()
    assert(not editor.render_preview and not editor.render_preview_panel.visible)
    assert(editor.render_viewport.render_target_update_mode==SubViewport.UPDATE_DISABLED)
    editor._set_render_camera_selected(true)
    editor._select(editor.items[0].id)
    assert(not editor.render_preview and not editor.render_preview_panel.visible)
    editor._set_render_camera_selected(true)
    assert(editor.restore_snapshot(snapshot))
    assert(not editor.render_preview and not editor.render_preview_panel.visible)
    assert(editor.render_camera.global_transform.is_equal_approx(shot_transform))
    assert(editor.render_camera_marker.global_transform.is_equal_approx(shot_transform))
    assert(is_equal_approx(editor.render_camera.fov,48))
    var legacy=snapshot.duplicate(true)
    legacy.erase("shot_camera")
    assert(editor.restore_snapshot(legacy))
    assert(editor.render_camera.global_position.is_equal_approx(Vector3(0,2,5)))
    assert(is_equal_approx(editor.render_camera.fov,39))
    assert(editor.restore_snapshot(snapshot))
    # The same source background is bound in both viewport canvases.
    var background=Image.create_empty(16,16,false,Image.FORMAT_RGB8)
    background.fill(Color("#248c53"))
    var path="user://shot_camera_fixture_"+str(Time.get_ticks_usec())+".png"
    assert(background.save_png(path)==OK)
    assert(editor.set_background(path))
    assert(editor.render_background_rect.visible)
    assert(editor.render_background_rect.texture==editor.background_rect.texture)
    # An offline guide must not masquerade as a full-size phone guide.
    var saved=Timeline.new()
    var pose=editor.snapshot()
    assert(saved.append_shot(pose,true)==0)
    assert(saved.append_shot(pose)==1)
    saved.shots[0].start_guide=path
    saved.shots[0].end_guide=path
    saved.shots[1].start_guide=path
    saved.shots[1].end_guide=path
    assert(saved.guide_readiness_report().ready)
    var phone_size=Vector2i(384,640)
    var missing=saved.guide_readiness_report(false,phone_size)
    assert(not missing.ready and missing.tasks.size()==3)
    assert(missing.tasks[0].side=="start" and missing.tasks[1].side=="end")
    assert(missing.tasks[2].shot==1 and missing.tasks[2].side=="end")
    assert(saved.guide_readiness_report(false,phone_size,[1]).tasks.size()==1)
    assert(saved.guide_readiness_report(false,phone_size,[]).ready)
    assert(Timeline.guide_matches_size(path,Vector2i(16,16)))
    assert(not Timeline.guide_matches_size(path,phone_size))
    var damaged_path=path+".invalid.png"
    var damaged=FileAccess.open(damaged_path,FileAccess.WRITE)
    damaged.store_string("not a PNG")
    damaged.close()
    assert(not Timeline.guide_matches_size(damaged_path))
    DirAccess.remove_absolute(ProjectSettings.globalize_path(damaged_path))
    if DisplayServer.get_name()!="headless":
        # Real capture batch replaces wrong-size guides from the saved scene,
        # preserving both poses and current editor selection.
        editor.timeline=saved
        editor.shot_index=1
        assert(await editor._render_missing_pose_guides())
        assert(saved.guide_readiness_report(false,phone_size).ready)
        assert(saved.shots[0].start==pose and saved.shots[1].end==pose)
        assert(saved.shots[1].start_guide==saved.shots[0].end_guide)
        assert(editor.shot_index==1 and editor.background_path==pose.background)
        assert(Image.load_from_file(saved.shots[0].start_guide).get_size()==phone_size)
        assert(Image.load_from_file(saved.shots[0].end_guide).get_size()==phone_size)
        assert(Image.load_from_file(saved.shots[1].end_guide).get_size()==phone_size)
        print("DIRECTOR_PHONE_GUIDE_REGENERATION_PASSED")
        # Aim above normal scene items at a shared-world colored mesh.
        # The camera gizmo's blue forward ray must not contaminate the PNG.
        editor.render_camera.position=Vector3(0,8,0)
        editor.render_camera.rotation=Vector3.ZERO
        editor._sync_render_camera_marker()
        var subject=editor.box(editor.stage,Vector3(.8,.8,.8),Vector3(0,8,-3),Color("#b84a37"))
        assert(subject.layers & editor.EDITOR_GIZMO_LAYER==0)
        await process_frame
        var guide=await editor._capture_guide()
        assert(not guide.is_empty())
        var actual=Image.load_from_file(guide)
        assert(actual!=null and not actual.is_empty())
        assert(actual.get_size()==Vector2i(384,640))
        var corner=actual.get_pixel(5,5)
        var center=actual.get_pixel(192,320)
        assert(corner.g>corner.r+.1 and corner.g>corner.b+.1)
        assert(center.r>center.g+.06 and center.r>center.b+.06)
        assert(not editor.render_preview and editor.camera.current)
        assert(not editor.render_camera_marker.visible and editor.render_viewport.render_target_update_mode==SubViewport.UPDATE_DISABLED)
        # Capture exactly the same view while the preview is open; the
        # editor remains independent and live preview resumes afterwards.
        editor._set_render_camera_selected(true)
        await process_frame
        await RenderingServer.frame_post_draw
        var preview=editor.render_preview_image.texture.get_image()
        assert(preview.get_size()==actual.get_size())
        assert(preview.get_pixel(5,5).is_equal_approx(corner))
        assert(preview.get_pixel(192,320).is_equal_approx(center))
        var selected_guide=await editor._capture_guide()
        assert(not selected_guide.is_empty())
        var selected_img=Image.load_from_file(selected_guide)
        assert(selected_img.get_size()==actual.get_size())
        assert(selected_img.get_pixel(192,320).is_equal_approx(center))
        assert(editor.render_preview_panel.visible and editor.camera.current)
        assert(editor.render_viewport.render_target_update_mode==SubViewport.UPDATE_ALWAYS)
        editor.director_bridge.control_state.H3_SETTINGS.width=1152
        var large=Image.load_from_file(await editor._capture_guide())
        assert(large.get_size()==Vector2i(1152,640))
        assert(large.get_pixel(576,320).r>large.get_pixel(576,320).g+.06)
        assert(editor.render_viewport.size.x==768)
        print("DIRECTOR_FULL_SIZE_GUIDE_PASSED ",large.get_size())
        editor._set_render_camera_selected(false)
        print("DIRECTOR_SHOT_CAMERA_PNG_PIXELS_PASSED ",actual.get_size()," background=",corner," subject=",center)
    else:
        assert(await editor._capture_guide()=="")
    assert(editor.set_background(""))
    assert(not editor.render_background_rect.visible and editor.render_background_rect.texture==null)
    DirAccess.remove_absolute(ProjectSettings.globalize_path(path))
    # Field regression: Reset View must recover malformed saved orbit
    # fields, below-floor views and stale angles without editing any shot.
    var original_scene=editor.snapshot()
    var original_shot: Transform3D=editor.render_camera.global_transform
    var original_fov: float=editor.render_camera.fov
    var broken=original_scene.duplicate(true)
    broken.camera={"yaw":NAN,"pitch":-.1,"distance":18,"target":[0,.1,0]}
    assert(editor.restore_snapshot(broken))
    assert(editor.camera.global_position.is_finite() and editor.camera.position.y>=.15)
    assert(editor.render_camera.global_transform.is_equal_approx(original_shot))
    assert(is_equal_approx(editor.render_camera.fov,original_fov))
    editor.camera_target=Vector3(0,.15,0)
    editor.camera_pitch=-.1
    editor.camera_distance=18
    editor._update_camera()
    assert(editor.camera.position.y>=.149)
    editor.camera_target=Vector3(80,.8,80)
    editor.camera_yaw=PI
    editor.frame_all()
    assert(editor.camera_target.distance_to(Vector3(0,1,0))<4)
    assert(editor.render_camera.global_transform.is_equal_approx(original_shot))
    assert(editor.get_viewport().get_camera_3d()==editor.camera)
    # A new shot or a changed boundary must not force the artist's editor
    # orbit to match the previous shot's saved navigation state.
    editor.timeline=Timeline.new()
    editor.timeline.append_shot(editor.snapshot(),true)
    editor.shot_index=0
    editor.camera_yaw=.65
    editor.camera_pitch=.45
    editor._update_camera()
    var current_view: Transform3D=editor.camera.global_transform
    editor._load_boundary("start")
    assert(editor.camera.global_transform.is_equal_approx(current_view))
    editor.timeline.append_shot(editor.snapshot(),false)
    editor._switch_shot(1)
    assert(editor.camera.global_transform.is_equal_approx(current_view))
    print("DIRECTOR_RESET_VIEW_AND_SHOT_NAVIGATION_PASSED")
    editor._nudge_render_camera(Vector3(3,1,0))
    editor._new_project()
    assert(not editor.render_preview_panel.visible)
    assert(editor.render_camera.global_position.is_equal_approx(Vector3(0,2,5)))
    assert(is_equal_approx(editor.render_camera.fov,39))
    assert(not editor.selection_marker.visible and editor.items.is_empty())
    # The actual Godot project previously defaulted to fixed landscape
    # orientation and letterboxing. Test the approved sensor orientation
    # and the actual compact controls at landscape and portrait sizes.
    assert(ProjectSettings.get_setting("display/window/handheld/orientation")==DisplayServer.SCREEN_SENSOR)
    assert(ProjectSettings.get_setting("display/window/stretch/aspect")=="expand")
    for dimensions in [Vector2(1100,750),Vector2(540,900),Vector2(420,780),Vector2(900,540)]:
        var safe=Rect2(Vector2.ZERO,dimensions)
        var layout=editor._edge_layout(safe,true)
        assert(safe.encloses(layout.leading) and safe.encloses(layout.trailing))
        assert(not layout.leading.intersects(layout.trailing))
        assert(not layout.stage.intersects(layout.leading) and not layout.stage.intersects(layout.trailing))
        assert(layout.stage.get_area()>safe.get_area()*.5)
        assert(layout.stage.encloses(layout.preview))
    if DisplayServer.get_name()=="headless":
        root.content_scale_mode=Window.CONTENT_SCALE_MODE_DISABLED
        for dimensions in [Vector2i(540,900),Vector2i(420,780),Vector2i(900,540)]:
            root.size=dimensions
            await process_frame
            editor._fit_ui()
            await process_frame
            await process_frame
            var safe=Rect2(Vector2.ZERO,Vector2(dimensions))
            var leading=editor.top_panel.get_rect()
            var trailing=editor.bottom_panel.get_rect()
            assert(safe.encloses(leading) and safe.encloses(trailing))
            assert(not leading.intersects(trailing))
            assert(not editor.render_preview_panel.get_rect().intersects(leading))
            assert(not editor.render_preview_panel.get_rect().intersects(trailing))
            assert(safe.get_area()-leading.get_area()-trailing.get_area()>safe.get_area()*.5)
    print("DIRECTOR_RESPONSIVE_EDGE_LAYOUT_PASSED")
    print("DIRECTOR_SHOT_CAMERA_REGRESSIONS_PASSED")
    quit(0)
