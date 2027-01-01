extends SceneTree
class PhotoDouble extends RefCounted:
    signal photo_analysis_complete(ticket: String,encoded: String)
    signal android_character_photos_selected(encoded: String)
    var views={}
    var ticket=""
    func analyse_director_character_views(id: String,encoded: String) -> void:
        ticket=id
        views=JSON.parse_string(encoded)

func _initialize():call_deferred("_run")

func _layout():
    for i in range(3):await process_frame

func _assert_visible_in_scroll(button: Control,scroll: ScrollContainer) -> void:
    assert(button.is_visible_in_tree())
    scroll.ensure_control_visible(button)
    await _layout()
    var bounds=button.get_global_rect()
    var viewport=scroll.get_global_rect()
    assert(bounds.size.y>=44)
    assert(viewport.grow(2).encloses(bounds),"Unreachable: %s: %s vs %s" % [button.name,bounds,viewport])

func _all_sliders(node: Node) -> Array[Slider]:
    var result: Array[Slider]=[]
    if node is Slider:result.append(node)
    # Internal ColorPicker children are omitted by find_children().
    for child in node.get_children(true):result.append_array(_all_sliders(child))
    return result

func _run():
    root.content_scale_mode=Window.CONTENT_SCALE_MODE_DISABLED
    root.size=Vector2i(1100,750)
    var editor=load("res://main.tscn").instantiate()
    editor.skip_project_restore=true
    root.add_child(editor)
    var actor: Dictionary=editor.items[0]
    var prop: Dictionary=editor.items[2]
    await _layout()
    editor.status.text="Project saved. "+ "A long diagnostic message that must not displace controls. ".repeat(18)
    editor.bridge_status_label.text="Phone: "+ "A long connection status. ".repeat(12)
    for dimensions in [Vector2i(1536,960),Vector2i(900,540),Vector2i(540,900),Vector2i(420,780)]:
        root.size=dimensions
        await _layout()
        var safe=root.get_visible_rect()
        editor._fit_ui()
        await _layout()
        assert(safe.grow(1).encloses(editor.top_panel.get_global_rect()),str(editor.top_panel.get_global_rect()))
        assert(safe.grow(1).encloses(editor.bottom_panel.get_global_rect()),str(editor.bottom_panel.get_global_rect()))
        editor._show_tool_group(0)
        await _layout()
        for section in editor.tool_groups:
            for button in section.find_children("*","Button",true,false):
                if button.is_visible_in_tree():
                    await _assert_visible_in_scroll(button,editor.tools_scroll)
        editor._select(actor.id)
        editor._show_panel(false)
        await _layout()
        for button in editor.actor_controls.find_children("*","Button",true,false):
            if button.is_visible_in_tree():await _assert_visible_in_scroll(button,editor.inspector_scroll)
        editor._select(prop.id)
        await _layout()
        for button in editor.object_controls.find_children("*","Button",true,false):
            if button.is_visible_in_tree():await _assert_visible_in_scroll(button,editor.inspector_scroll)
        editor._set_render_camera_selected(true)
        await _layout()
        for button in editor.camera_controls.find_children("*","Button",true,false):
            if button.is_visible_in_tree():await _assert_visible_in_scroll(button,editor.inspector_scroll)
        editor._show_panel(true)
        await _layout()
        for button in editor.shot_controls.find_children("*","Button",true,false):
            if button.is_visible_in_tree():await _assert_visible_in_scroll(button,editor.inspector_scroll)
    print("DIRECTOR_REAL_CONTROL_SCROLL_LAYOUT_PASSED")
    editor._select(prop.id)
    editor._show_panel(false)
    editor.camera_pitch=.04
    editor.camera_distance=12.0
    editor._update_camera()
    var start=Vector2(200,300)
    var original: Vector3=prop.node.position
    editor.pointer_start=start
    editor._start_floor_drag(prop,start)
    editor._pointer_move(start+Vector2(100,80),Vector2(100,80))
    var one: Vector3=prop.node.position
    assert(one.is_finite() and one.distance_to(original)<3 and one.distance_to(original)>.05)
    assert(is_equal_approx(one.y,original.y))
    editor._pointer_move(start+Vector2(40,32),Vector2(-60,-48))
    editor._pointer_move(start+Vector2(100,80),Vector2(60,48))
    assert(prop.node.position.is_equal_approx(one))
    editor._pointer_end(start+Vector2(100,80),false)
    prop.node.rotation_degrees=Vector3(1.34,12.56,3.78)
    editor._select(prop.id)
    var before: Vector3=prop.node.position
    var rotation: Vector3=prop.node.rotation_degrees
    editor.scale_box.value=.5
    assert(is_equal_approx(prop.node.position.x,before.x) and is_equal_approx(prop.node.position.z,before.z))
    assert(prop.node.rotation_degrees.is_equal_approx(rotation))
    for slider in editor.find_children("TouchSlider","HSlider",true,false):
        assert(slider.custom_minimum_size.y>=48)
        assert(slider.get_theme_icon("grabber").get_width()>=36)
    print("DIRECTOR_FLOOR_DRAG_AND_SLIDER_REGRESSION_PASSED")
    editor._select(actor.id)
    editor._edit_actor_personalization()
    await _layout()
    var fit_dialog: ConfirmationDialog
    for candidate in editor.find_children("*","ConfirmationDialog",true,false):
        if candidate.find_child("Fit_width",true,false)!=null:fit_dialog=candidate
    assert(is_instance_valid(fit_dialog))
    for slider in fit_dialog.find_children("*","HSlider",true,false):
        assert(slider.get_theme_icon("grabber")==editor.slider_grabber)
        assert(slider.get_theme_icon("grabber").get_width()>=36)
        assert(slider.custom_minimum_size.y>=48)
        assert(slider.get_theme_stylebox("grabber_area").bg_color==editor.scale_box.get_parent().get_parent().get_node("TouchSlider").get_theme_stylebox("grabber_area").bg_color)
    # Also inspect the engine-created sliders inside actual color popups.
    # The original 16px ColorPicker thumbs must now use the object-size
    # control's 36px handle, just like any slider created by a future tool.
    var color_picker=fit_dialog.find_child("FitColor_skin",true,false).get_picker()
    var dynamic=HSlider.new()
    dynamic.name="FutureSlider"
    editor.add_child(dynamic)
    var vertical=VSlider.new()
    editor.add_child(vertical)
    await _layout()
    assert(not _all_sliders(color_picker).is_empty())
    for mode in [ColorPicker.MODE_RGB,ColorPicker.MODE_HSV,ColorPicker.MODE_RAW]:
        color_picker.color_mode=mode
        await _layout()
        for slider in _all_sliders(editor):
            assert(slider.get_theme_icon("grabber").get_width()>=36,str(slider.get_path()))
            assert(slider.get_theme_icon("grabber_highlight").get_width()>=36)
            assert(slider.custom_minimum_size.x>=48 if slider is VSlider else slider.custom_minimum_size.y>=48)
            assert(slider.get_theme_stylebox("grabber_area").bg_color==editor.scale_box.get_parent().get_parent().get_node("TouchSlider").get_theme_stylebox("grabber_area").bg_color)
    # Reproduce a later engine/theme override explicitly even on Godot
    # versions whose ColorPicker no longer resets the handle on mode change.
    var small_image=Image.create_empty(16,16,false,Image.FORMAT_RGBA8)
    small_image.fill(Color.WHITE)
    var small_handle=ImageTexture.create_from_image(small_image)
    for late_slider in [_all_sliders(color_picker)[0],dynamic,vertical]:
        late_slider.add_theme_icon_override("grabber",small_handle)
        late_slider.add_theme_icon_override("grabber_highlight",small_handle)
        var other_style=StyleBoxFlat.new()
        other_style.bg_color=Color.RED
        late_slider.add_theme_stylebox_override("grabber_area",other_style)
    await _layout()
    for slider in _all_sliders(editor):
        assert(slider.get_theme_icon("grabber")==editor.slider_grabber,str(slider.get_path()))
        assert(slider.get_theme_icon("grabber_highlight")==editor.slider_grabber)
        assert(slider.get_theme_icon("grabber_disabled")==editor.slider_grabber)
        assert(slider.get_theme_stylebox("grabber_area").bg_color==editor.scale_box.get_parent().get_parent().get_node("TouchSlider").get_theme_stylebox("grabber_area").bg_color)
    print("DIRECTOR_LATE_SLIDER_THEME_OVERRIDE_RESTORED_PASSED")
    dynamic.queue_free()
    vertical.queue_free()
    fit_dialog.canceled.emit()
    await _layout()
    print("DIRECTOR_UNIFORM_FIT_AND_OBJECT_SLIDERS_PASSED")
    editor._edit_actor_face()
    await _layout()
    var face_dialog: ConfirmationDialog
    for candidate in editor.find_children("*","ConfirmationDialog",true,false):
        if candidate.title.begins_with("Facial expression"):face_dialog=candidate
    assert(is_instance_valid(face_dialog))
    var settings_scroll=face_dialog.find_child("SettingsScroll",true,false)
    assert(settings_scroll.size.y>200)
    for slider in settings_scroll.find_children("TouchSlider","HSlider",true,false):
        await _assert_visible_in_scroll(slider,settings_scroll)
    assert(Rect2(Vector2.ZERO,Vector2(face_dialog.size)).encloses(face_dialog.get_ok_button().get_global_rect()))
    face_dialog.canceled.emit()
    await _layout()
    editor._select(actor.id)
    var native=PhotoDouble.new()
    editor.wifi_direct=native
    var paths=[]
    for i in range(5):
        var image=Image.create_empty(64,64,false,Image.FORMAT_RGBA8)
        image.fill(Color.from_hsv(float(i)/5.0,.8,.8))
        var path="user://photo-dialog-%d.png" % i
        assert(image.save_png(path)==OK)
        paths.append(path)
    for dimensions in [Vector2i(900,540),Vector2i(420,780)]:
        root.size=dimensions
        await _layout()
        editor._character_photos_chosen(paths,actor.id,editor.project_id,actor.node.get_instance_id())
        await _layout()
        var dialog=editor.find_child("CharacterPhotoAssignment",true,false) as Window
        assert(is_instance_valid(dialog) and dialog.visible)
        var ok=dialog.find_child("ApplyPhotos",true,false) as Button
        assert(ok.text=="Apply photos" and ok.visible and ok.size.y>=56)
        assert(Rect2(Vector2.ZERO,Vector2(dialog.size)).encloses(ok.get_global_rect()),str(ok.get_global_rect()))
        var assignments=dialog.find_children("*","OptionButton",true,false)
        assert(assignments.size()==5)
        var scroll=dialog.find_child("PhotoAssignmentScroll",true,false)
        await _assert_visible_in_scroll(assignments[4],scroll)
        assignments[1].select(0)
        ok.pressed.emit()
        await _layout()
        assert(dialog.visible and native.ticket.is_empty())
        assignments[1].select(1)
        if dimensions.x==900:
            dialog.find_child("CancelPhotos",true,false).pressed.emit()
            await _layout()
            assert(not is_instance_valid(dialog) and not actor.has("photo_views"))
        else:
            # Exercise the actual button's GUI input, not the reconstruction helper.
            var click=InputEventMouseButton.new()
            click.position=ok.get_global_rect().get_center()+Vector2(dialog.position)
            click.button_index=MOUSE_BUTTON_LEFT
            click.pressed=true
            click.button_mask=MOUSE_BUTTON_MASK_LEFT
            var motion=InputEventMouseMotion.new()
            motion.position=click.position
            root.push_input(motion,true)
            root.push_input(click,true)
            await process_frame
            click=click.duplicate()
            click.pressed=false
            click.button_mask=0
            root.push_input(click,true)
            await _layout()
            assert(not is_instance_valid(dialog),"Apply button did not commit")
            assert(native.views.size()==5 and not native.ticket.is_empty())
            assert(actor.photo_views.size()==5 and editor.photo_analysis_job.views==actor.photo_views)
    print("DIRECTOR_PHOTO_ASSIGNMENT_APPLY_BUTTON_PASSED")
    editor.queue_free()
    await process_frame
    quit()
