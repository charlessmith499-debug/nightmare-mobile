extends SceneTree
const Touch=preload("res://touch_pose.gd")
const Contact=preload("res://contact_pose.gd")

func _initialize():
    call_deferred("_run")

func _convert(screen: Vector2,image: Image) -> Vector2i:
    return Vector2i(screen*Vector2(image.get_size())/root.get_visible_rect().size)

func _sample(image: Image,point: Vector2i,predicate: Callable) -> int:
    var n=0
    for y in range(-8,9):
        for x in range(-8,9):
            var p=point+Vector2i(x,y)
            if Rect2i(Vector2i.ZERO,image.get_size()).has_point(p) and predicate.call(image.get_pixelv(p)):n+=1
    return n

func _run():
    assert(DisplayServer.get_name()!="headless")
    var editor=load("res://main.tscn").instantiate()
    editor.skip_project_restore=true
    root.add_child(editor)
    await process_frame
    var id: String=editor.items[0].id
    var actor=editor._find(id)
    var rig=editor._rig(actor)
    # Only the two original, detailed, skinned male/female mannequins.
    var other: String=editor.items[1].id
    editor._select(editor.items[2].id)
    editor.remove_selected()
    editor.move_item(id,Vector3(-.48,0,0))
    editor.move_item(other,Vector3(.48,0,0))
    editor._select(id)
    editor.camera_yaw=.15
    editor.camera_pitch=.035
    editor.camera_distance=3.8
    editor.camera_target=Vector3(0,.92,0)
    editor._update_camera()
    var knee=Contact.bone(rig,"RightLeg")
    var elbow=Contact.bone(rig,"LeftForeArm")
    assert(knee>=0 and elbow>=0)
    editor._toggle_touch_pin(actor,elbow)
    editor._choose_joint(knee)
    editor._update_touch_targets()
    await process_frame
    await RenderingServer.frame_post_draw
    var screenshot=root.get_texture().get_image()
    var selected=editor.camera.unproject_position(Touch.world(rig,knee))
    var locked=editor.camera.unproject_position(Touch.world(rig,elbow))
    var yellow=func(c: Color):return c.r>.80 and c.g>.60 and c.b<.30
    var black=func(c: Color):return c.r<.10 and c.g<.10 and c.b<.10
    var selected_count=_sample(screenshot,_convert(selected,screenshot),yellow)
    var locked_count=_sample(screenshot,_convert(locked,screenshot),black)
    print("DIRECTOR_TOUCH_TARGET_PIXEL_COUNTS ",selected_count," ",locked_count)
    assert(selected_count>8 and locked_count>4)
    # Keep editor-only markers out of the actual H3 guide.
    editor.render_camera.global_transform=editor.camera.global_transform
    editor.render_camera.fov=editor.camera.fov
    var guide=Image.load_from_file(await editor._capture_guide())
    var guide_joint=editor.render_camera.unproject_position(Touch.world(rig,knee))
    assert(_sample(guide,Vector2i(guide_joint),yellow)==0)
    # A software-rendered view of the real project models, rather than
    # a generated concept picture. No user photos or private data.
    var factor=minf(1.0,1000.0/maxi(screenshot.get_width(),screenshot.get_height()))
    screenshot.resize(roundi(screenshot.get_width()*factor),roundi(screenshot.get_height()*factor),Image.INTERPOLATE_LANCZOS)
    print("DIRECTOR_TOUCH_PREVIEW_JPEG ",Marshalls.raw_to_base64(screenshot.save_jpg_to_buffer(.82)))
    print("DIRECTOR_TOUCH_VISUAL_MARKERS_PASSED")
    # A second, high-resolution capture from the actual production shot
    # viewport. No UI or synthetic concept image obscures the geometry.
    editor.move_item(id,Vector3(-.67,0,0))
    editor.move_item(other,Vector3(.67,0,0))
    editor.render_camera.global_position=Vector3(.22,.99,3.65)
    editor.render_camera.look_at(Vector3(0,.90,0))
    editor.render_camera.fov=43
    editor.render_viewport.size=Vector2i(1280,900)
    editor._layout_backgrounds()
    editor.render_viewport.render_target_update_mode=SubViewport.UPDATE_ONCE
    await RenderingServer.frame_post_draw
    var anatomy=editor.render_viewport.get_texture().get_image()
    assert(anatomy.get_width()==1280 and anatomy.get_height()==900)
    var body=actor.node.find_child("AnatomyBody",true,false) as MeshInstance3D
    assert(body!=null and body.visible)
    var chest=rig.to_global(rig.get_bone_global_pose(Contact.bone(rig,"Spine2")).origin+Vector3(0,0,.1))
    var center=Vector2i(editor.render_camera.unproject_position(chest))
    var medium=0
    var low=1.0
    var high=0.0
    for py in range(-12,13):
        for px in range(-12,13):
            var point=center+Vector2i(px,py)
            if Rect2i(Vector2i.ZERO,anatomy.get_size()).has_point(point):
                var c=anatomy.get_pixelv(point)
                if c.r<.73 and c.b-c.r>.025 and c.r>.12:medium+=1
                low=minf(low,c.get_luminance())
                high=maxf(high,c.get_luminance())
    print("DIRECTOR_ANATOMY_RENDERED_SLATE_PIXELS ",medium," contrast ",high-low)
    assert(medium>20 and high-low>.035)
    print("DIRECTOR_ANATOMY_PREVIEW_JPEG ",Marshalls.raw_to_base64(anatomy.save_jpg_to_buffer(.85)))
    print("DIRECTOR_ANATOMY_VISUAL_PASSED")
    quit(0)

