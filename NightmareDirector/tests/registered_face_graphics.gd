extends SceneTree
const Registration=preload("res://face_registration.gd")

func _initialize() -> void:
    call_deferred("_run")

func _run() -> void:
    var editor=load("res://main.tscn").instantiate()
    # Exercise the first-run mannequin assets independently of saved projects.
    editor.skip_project_restore=true
    root.add_child(editor)
    await process_frame
    var pattern=Image.create_empty(128,128,false,Image.FORMAT_RGB8)
    pattern.fill(Color.MAGENTA)
    var photo=editor._store_asset(pattern.save_png_to_buffer(),"png")
    assert(photo!="")
    var points=[0.31,0.4,0.69,0.4,0.5,0.75]
    assert(Registration.valid(points))
    for bad in [[0,0],[0.6,0.2,0.3,0.2,0.5,0.8],[0.3,0.3,0.6,0.3,0.5,0.1],[-1,0,1,0,0.5,0.8]]:
        assert(not Registration.valid(bad))
    assert(editor.timeline.append_shot(editor.snapshot(),true)==0)
    for actor in editor.items:
        if actor.kind!="actor":continue
        var head=actor.node.find_child("Body",true,false)
        var neutral=head.mesh
        var skin=head.skin
        var pose=editor._bone_snapshot(actor)
        assert(head.get_blend_shape_count()==52)
        head.set_blend_shape_value(2,0.35)
        assert(editor._assign_actor_reference(actor.id,photo))
        editor._select(actor.id)
        editor._fit_photo()
        await process_frame
        await process_frame
        var popup: ConfirmationDialog
        for child in editor.find_children("*","ConfirmationDialog",true,false):
            if child.title=="Fit face to photo" and not child.is_queued_for_deletion():popup=child
        assert(popup!=null and popup.get_ok_button().disabled)
        var picture=popup.find_child("PhotoLandmarks",true,false)
        var side=minf(picture.size.x,picture.size.y)
        for i in range(0,6,2):
            var tap=InputEventMouseButton.new()
            tap.button_index=MOUSE_BUTTON_LEFT
            tap.pressed=true
            tap.position=(picture.size-Vector2.ONE*side)*0.5+Vector2(points[i],points[i+1])*side
            picture.gui_input.emit(tap)
        assert(not popup.get_ok_button().disabled)
        popup.confirmed.emit()
        await process_frame
        for i in range(6):assert(is_equal_approx(actor.photo_points[i],points[i]))
        points=actor.photo_points.duplicate()
        assert(head.get_blend_shape_count()==52 and is_equal_approx(head.get_blend_shape_value(2),0.35))
        assert(head.mesh!=neutral and head.skin==skin)
        assert(head.material_override is ShaderMaterial)
        var before=neutral.surface_get_arrays(0)
        var after=head.mesh.surface_get_arrays(0)
        for field in [Mesh.ARRAY_VERTEX,Mesh.ARRAY_BONES,Mesh.ARRAY_INDEX]:
            assert(before[field]==after[field])
        var count=0
        for i in range(after[Mesh.ARRAY_VERTEX].size()):
            if after[Mesh.ARRAY_COLOR][i].r>0.8 and Rect2(0,0,1,1).has_point(after[Mesh.ARRAY_TEX_UV][i]):count+=1
        assert(count>40)
        assert(editor._set_actor_wardrobe(actor.id,{"top":"blue tee"}))
        assert(editor._bone_snapshot(actor)==pose and actor.photo_points==points)
        for state in [editor.timeline.shots[0].start,editor.timeline.shots[0].end]:
            for row in state.items:
                if row.id==actor.id:assert(row.photo_points==points)
        if DisplayServer.get_name()!="headless":
            var rig=editor._rig(actor)
            var neck=rig.find_bone("mixamorig_Head")
            assert(neck>=0)
            rig.set_bone_pose_rotation(neck,rig.get_bone_pose_rotation(neck)*Quaternion(Vector3.UP,0.12))
            await process_frame
            var index=rig.find_bone("Bip01 MNose")
            assert(index>=0)
            var center=rig.to_global(rig.get_bone_global_pose(index).origin)
            editor.render_camera.global_position=center+Vector3(0,0,0.39)
            editor.render_camera.look_at(center)
            editor.render_camera.fov=42
            var guide=await editor._capture_guide()
            assert(guide!="")
            var image=Image.load_from_file(guide)
            var pink=0
            for y in range(0,image.get_height(),4):
                for x in range(0,image.get_width(),4):
                    var pixel=image.get_pixel(x,y)
                    if pixel.r>0.35 and pixel.b>0.35 and pixel.g<0.25:pink+=1
            print("REGISTERED_PIXELS ",actor.preset," ",pink)
            assert(pink>40)
        assert(editor._set_photo_points(actor,[]))
        assert(head.mesh==neutral and head.skin==skin and not actor.has("photo_points"))
        assert(head.material_overlay is ShaderMaterial)
        assert(editor._set_photo_points(actor,points))
    var saved=editor.snapshot()
    assert(editor.restore_snapshot(saved))
    for actor in editor.items:
        if actor.kind=="actor":
            assert(Registration.valid(actor.photo_points) and actor.node.find_child("Top_tee",true,false).visible)
            assert(editor._assign_actor_reference(actor.id,""))
            assert(not actor.has("photo_points"))
    editor.queue_free()
    await process_frame
    print("DIRECTOR_REGISTERED_FACE_PASSED")
    quit()
