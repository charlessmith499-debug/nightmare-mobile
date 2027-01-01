extends SceneTree
const Character=preload("res://photo_character.gd")
const Appearance=preload("res://actor_appearance.gd")
const Bundle=preload("res://project_bundle.gd")
const D=Character.DETAIL
class PhotoDouble extends RefCounted:
    signal photo_analysis_complete(ticket: String,encoded: String)
    signal android_character_photos_selected(encoded: String)
    var id=""
    var views={}
    func analyse_director_character_views(ticket: String,encoded: String) -> void:
        id=ticket
        views=JSON.parse_string(encoded)
func _initialize():call_deferred("_run")

func _run():
    var editor=load("res://main.tscn").instantiate()
    editor.skip_project_restore=true
    root.add_child(editor)
    await process_frame
    var actor: Dictionary=editor.items[0]
    var id: String=actor.id
    var photos={}
    var swatches=[Color.RED,Color.GREEN,Color.BLUE,Color.CYAN,Color("#b78266")]
    for i in range(Appearance.PHOTO_VIEWS.size()):
        var photo=Image.create_empty(64,64,false,Image.FORMAT_RGBA8)
        photo.fill(swatches[i])
        photos[Appearance.PHOTO_VIEWS[i]]=editor._store_asset(photo.save_png_to_buffer(),"png")
    assert(Appearance.valid_photo_views(photos,photos.front))
    assert(not Appearance.valid_photo_views({"left":photos.left},photos.front))
    assert(not Appearance.valid_photo_views({"front":photos.front,"side":photos.left},photos.front))
    assert(editor.timeline.append_shot(editor.snapshot())==0)
    var double=PhotoDouble.new()
    editor.wifi_direct=double
    var instance=actor.node.get_instance_id()
    # The actual multi-selection flow installs explicit role assignments
    # atomically on the selected actor and calls the native multi-view API.
    assert(editor._apply_character_views(id,photos,editor.project_id,instance))
    assert(double.views.size()==5 and not double.id.is_empty())
    for role in photos:assert(double.views[role]==ProjectSettings.globalize_path(photos[role]))
    var atlas=Image.create_empty(Character.COLUMNS*D,Character.ROWS*D,false,Image.FORMAT_RGBA8)
    atlas.fill(Color.TRANSPARENT)
    for i in range(4):atlas.fill_rect(Rect2i(0,i*D,D,D),swatches[i])
    # Only front trousers; unknown shoes must be neutral and unobserved
    # back trousers must use measured colour, not a copied front texture.
    atlas.fill_rect(Rect2i(D,0,D,D),Color("#735d40"))
    atlas.fill_rect(Rect2i(3*D,0,D,D),Color("#b78266"))
    atlas.fill_rect(Rect2i(4*D,0,D,D),Color("#452c20"))
    atlas.set_pixel(5*D,0,Color.RED) # short sleeves
    atlas.set_pixel(5*D+1,0,Color(2.55/3.0,.75/1.5,0,1))
    atlas.set_pixel(5*D+2,0,Color(.85,0,0,1))
    atlas.set_pixel(5*D+3,0,Color(.95/1.5,0,0,1))
    atlas.set_pixel(5*D+3,D,Color(.85/1.5,0,0,1))
    var path=ProjectSettings.globalize_path("user://director-character-view-test.png")
    assert(atlas.save_png(path)==OK)
    var head=actor.node.find_child("Body",true,false) as MeshInstance3D
    var neutral=head.mesh
    var skin=head.skin
    head.set_blend_shape_value(2,.31)
    var top=actor.node.find_child("Top_tee",true,false) as MeshInstance3D
    var top_original=top.mesh
    var pose=editor._bone_snapshot(actor)
    editor._photo_analysis_complete(double.id,JSON.stringify({"points":[.31,.4,.69,.4,.5,.75],"atlas":path,"views_used":["front","left","right","back","face"]}))
    assert(editor.photo_analysis_job.is_empty())
    assert(actor.photo_views==photos and actor.reference==photos.front)
    assert( editor._bone_snapshot(actor)==pose )
    assert(head.mesh!=neutral and head.skin==skin and head.get_blend_shape_count()==52)
    assert(is_equal_approx(head.get_blend_shape_value(2),.31))
    var before=neutral.surface_get_arrays(0)
    var after=head.mesh.surface_get_arrays(0)
    assert(before[Mesh.ARRAY_VERTEX]!=after[Mesh.ARRAY_VERTEX])
    assert(before[Mesh.ARRAY_BONES]==after[Mesh.ARRAY_BONES] and before[Mesh.ARRAY_WEIGHTS]==after[Mesh.ARRAY_WEIGHTS] and before[Mesh.ARRAY_INDEX]==after[Mesh.ARRAY_INDEX])
    # Normalized morph deltas must remain identical after contour fit.
    var shape_before=neutral.surface_get_blend_shape_arrays(0)[2][Mesh.ARRAY_VERTEX]
    var shape_after=head.mesh.surface_get_blend_shape_arrays(0)[2][Mesh.ARRAY_VERTEX]
    for j in range(shape_before.size()):
        assert((shape_before[j]-before[Mesh.ARRAY_VERTEX][j]).distance_to(shape_after[j]-after[Mesh.ARRAY_VERTEX][j])<.00001)
    var tone: Color=head.material_override.get_shader_parameter("slate")
    assert(tone.r>.65 and tone.b<.5)
    assert(top.visible and top.material_override is ShaderMaterial)
    assert(top.material_override.get_shader_parameter("observed")==Vector4.ONE)
    var old=top_original.surface_get_arrays(0)
    var fitted=top.mesh.surface_get_arrays(0)
    assert(old[Mesh.ARRAY_VERTEX]!=fitted[Mesh.ARRAY_VERTEX])
    assert(old[Mesh.ARRAY_BONES]==fitted[Mesh.ARRAY_BONES] and old[Mesh.ARRAY_WEIGHTS]==fitted[Mesh.ARRAY_WEIGHTS])
    assert(fitted[Mesh.ARRAY_TEX_UV2].size()==fitted[Mesh.ARRAY_VERTEX].size())
    var trousers=actor.node.find_child("Trousers",true,false)
    assert(trousers.material_override.get_shader_parameter("observed")==Vector4(1,0,0,0))
    var hair=actor.node.find_child("Hair",true,false)
    assert(hair.visible and hair.material_override is ShaderMaterial)
    assert(hair.material_override.get_shader_parameter("observed")==Vector4(1,0,0,0))
    assert(hair.material_override.get_shader_parameter("unknown_color").r<.35)
    var shoes=actor.node.find_child("Shoes",true,false)
    assert(shoes.material_override.albedo_texture==null)
    if DisplayServer.get_name()!="headless":
        # Render the real dressed rig through the production shot viewport
        # from opposite sides. The dominant front/back colours must differ.
        var center=top.to_global(top.mesh.get_aabb().get_center())
        var axis=top.global_basis.z.normalized()
        for direction in [1.0,-1.0]:
            editor.render_camera.global_position=center+axis*direction*.68
            editor.render_camera.look_at(center)
            editor.render_camera.fov=42
            var guide=await editor._capture_guide()
            assert(not guide.is_empty())
            var img=Image.load_from_file(guide)
            var red=0
            var cyan=0
            for y in range(img.get_height()/4,img.get_height()*3/4,3):
                for x in range(img.get_width()/4,img.get_width()*3/4,3):
                    var c=img.get_pixel(x,y)
                    if c.r>.22 and c.r>c.g*1.5 and c.r>c.b*1.5:red+=1
                    if c.g>.20 and c.b>.20 and c.g>c.r*1.45 and c.b>c.r*1.45:cyan+=1
            print("DIRECTIONAL_GARMENT_PIXELS ",direction," ",red," ",cyan)
            if direction>0:assert(red>50 and red>cyan*2)
            else:assert(cyan>50 and cyan>red*2)
        print("DIRECTOR_MULTI_VIEW_DIRECTIONAL_PIXELS_PASSED")
    # Two actual production rigs, distinct photographs, a single-view
    # actor with only trousers observed, and a persisted manual fit.
    # A late automatic face result must not replace a manual registration.
    var second: Dictionary=editor.items[1]
    var second_id: String=second.id
    var single_photo=Image.create_empty(96,128,false,Image.FORMAT_RGBA8)
    single_photo.fill(Color("#815446"))
    var single_path=editor._store_asset(single_photo.save_png_to_buffer(),"png")
    assert(single_path!=photos.front)
    editor._character_photos_chosen([single_path],second_id,editor.project_id,second.node.get_instance_id())
    assert(second.reference==single_path and second.photo_views=={"front":single_path})
    assert(editor.photo_analysis_job.actor==second_id)
    var manual_points=[.32,.39,.68,.39,.50,.74]
    assert(editor._set_photo_points(second,manual_points))
    var single_atlas=Image.create_empty(Character.COLUMNS*D,Character.ROWS*D,false,Image.FORMAT_RGBA8)
    single_atlas.fill(Color.TRANSPARENT)
    single_atlas.fill_rect(Rect2i(D,0,D,D),Color("#271c82"))
    single_atlas.fill_rect(Rect2i(3*D,0,D,D),Color("#815446"))
    single_atlas.fill_rect(Rect2i(4*D,0,D,D),Color("#281a19"))
    var single_atlas_path=ProjectSettings.globalize_path("user://director-single-fit-atlas.png")
    assert(single_atlas.save_png(single_atlas_path)==OK)
    editor._photo_analysis_complete(double.id,JSON.stringify({"points":[.25,.38,.75,.38,.50,.65],"atlas":single_atlas_path,"views_used":["front"]}))
    assert(editor.photo_analysis_job.is_empty() and second.photo_points==manual_points and second.manual_face_fit)
    var second_body=second.node.find_child("AnatomyBody",true,false) as MeshInstance3D
    var second_trousers=second.node.find_child("Trousers",true,false) as MeshInstance3D
    assert(second_body.visible and second_trousers.visible)
    assert(not second.node.find_child("Top_tee",true,false).visible and not second.node.find_child("Top_shirt",true,false).visible and not second.node.find_child("Shoes",true,false).visible)
    assert(second_body.material_override.albedo_color.r>.4 and second_body.material_override.albedo_color.b<.4)
    assert(second_trousers.material_override is ShaderMaterial)
    # A native atlas with reliable limb observations can tint the fitted
    # anatomy even without a garment; a face-only atlas cannot.
    var body_tone=single_atlas.duplicate()
    body_tone.fill_rect(Rect2i(D,0,D,D),Color.TRANSPARENT)
    assert(not Character.has_body_skin(body_tone))
    body_tone.set_pixel(5*D+5,0,Color.WHITE)
    assert(Character.has_body_skin(body_tone))
    var observed_body=body_tone.save_png_to_buffer()
    assert(not observed_body.is_empty())
    var original_atlas=second.asset
    second.asset=editor._store_asset(observed_body,"png")
    editor._apply_actor_appearance(second)
    assert(second_body.visible and not second_trousers.visible)
    assert(second_body.material_override.albedo_color.r>.4 and second_body.material_override.albedo_color.b<.4)
    second.asset=original_atlas
    editor._apply_actor_appearance(second)
    var rig=editor._rig(second)
    var arm=rig.find_bone("mixamorig_LeftForeArm")
    assert(arm>=0)
    rig.set_bone_pose_rotation(arm,Quaternion(Vector3.FORWARD,.42)*rig.get_bone_pose_rotation(arm))
    second.locked_joints={str(rig.get_bone_name(arm)):true}
    rig.force_update_all_bone_transforms()
    var second_pose=editor._bone_snapshot(second)
    var position=second.node.position
    var original_body=second_body.mesh
    var original_bones=original_body.surface_get_arrays(0)[Mesh.ARRAY_BONES]
    var original_weights=original_body.surface_get_arrays(0)[Mesh.ARRAY_WEIGHTS]
    var fit={"width":1.12,"depth":.92,"hair_length":.85,"skin":"#a67552","hair":"#36261f"}
    assert(editor._set_actor_personalization(second_id,fit,"photo"))
    assert(second_body.mesh!=original_body and second_body.mesh.surface_get_arrays(0)[Mesh.ARRAY_VERTEX]!=original_body.surface_get_arrays(0)[Mesh.ARRAY_VERTEX])
    assert(second_body.mesh.surface_get_arrays(0)[Mesh.ARRAY_BONES]==original_bones and second_body.mesh.surface_get_arrays(0)[Mesh.ARRAY_WEIGHTS]==original_weights)
    var fitted_body=second_body.mesh
    var fitted_skin=second_body.material_override
    var skin_resource=second_body.skin
    var fitted_trousers=second_trousers.material_override
    for mode in ["gray","rig","photo"]:
        assert(editor._set_actor_personalization(second_id,fit,mode))
        assert(editor._rig(second)==rig and second_body.mesh==fitted_body and second_body.skin==skin_resource)
        assert(editor._bone_snapshot(second)==second_pose and second.node.position==position)
        assert(second.locked_joints.has(str(rig.get_bone_name(arm))) and second.reference==single_path and second.photo_points==manual_points)
        if mode=="gray":assert(second_body.material_override.albedo_color.is_equal_approx(Color("#687D89")))
        elif mode=="rig":assert(second_body.material_overlay is ShaderMaterial)
        else:
            assert(second_body.material_override==fitted_skin)
            assert(second_trousers.material_override==fitted_trousers)
    # The visible dialog saves the selected actor only. Cancel is inert.
    editor._select(second_id)
    editor._edit_actor_personalization()
    var fit_dialog=editor.find_child("ActorPersonalization",true,false) as ConfirmationDialog
    assert(fit_dialog!=null)
    fit_dialog.find_child("Fit_width",true,false).value=.89
    fit_dialog.canceled.emit()
    await process_frame
    assert(second.appearance_fit==fit)
    editor._edit_actor_personalization()
    fit_dialog=editor.find_child("ActorPersonalization",true,false) as ConfirmationDialog
    fit_dialog.find_child("AppearanceDisplay",true,false).select(2)
    fit_dialog.confirmed.emit()
    await process_frame
    assert(second.appearance_mode=="rig" and second_body.mesh==fitted_body)
    assert(actor.reference==photos.front and actor.photo_views==photos and not actor.has("appearance_fit"))
    # Both actor IDs and authored wardrobe survive every editable boundary,
    # including the current mode. The mode is excluded from phone wire data.
    assert(editor.timeline.set_boundary(0,"end",editor.snapshot(),""))
    assert(editor.timeline.append_shot(editor.snapshot())==1)
    for shot in editor.timeline.shots:
        for state in [shot.start,shot.end]:
            var row=state.items[1]
            assert(row.id==second_id and row.reference==single_path and row.photo_points==manual_points)
            assert(row.appearance_fit==fit and row.appearance_mode=="rig" and row.manual_face_fit)
    assert(not editor.timeline.wire_dict().shots[0].start.items[1].has("appearance_mode"))
    assert(editor.timeline.identity_issues().is_empty())
    var conflict=editor.timeline.to_dict()
    conflict.shots[1].end.items[0].photo_views.face=single_path
    var duplicate_timeline=preload("res://shot_timeline.gd").new()
    assert(duplicate_timeline.from_dict(conflict))
    assert(duplicate_timeline.identity_issues().any(func(issue):return issue.actor_id==id and issue.field=="photo_face"))
    if DisplayServer.get_name()!="headless":
        editor.render_camera.global_position=second.node.global_position+Vector3(0,.95,3.0)
        editor.render_camera.look_at(second.node.global_position+Vector3(0,.95,0))
        var rig_guide=await editor._capture_guide()
        assert(not rig_guide.is_empty() and second_body.material_overlay is ShaderMaterial)
        assert(editor._set_actor_personalization(second_id,fit,"photo"))
        var photo_guide=await editor._capture_guide()
        assert(photo_guide==rig_guide)
        assert(editor._set_actor_personalization(second_id,fit,"rig"))
    assert(editor.save_scene())
    print("DIRECTOR_TWO_PERSONALIZED_ACTORS_AND_NONDESTRUCTIVE_FIT_PASSED")
    var scene=editor.snapshot()
    var backup=ProjectSettings.globalize_path("user://multi_view_backup.zip")
    var saved=editor._read_saved_project(editor._project_save_path())
    assert(Bundle.write_backup(backup,saved)=="Editable backup saved.")
    var recovered=Bundle.read_backup(backup,editor.ASSET_DIR)
    assert(not recovered.is_empty())
    assert(recovered.scene.items[0].photo_views.size()==5)
    for role in photos:assert(FileAccess.get_sha256(recovered.scene.items[0].photo_views[role])==FileAccess.get_sha256(photos[role]))
    assert(recovered.timeline.shots[0].start.items[0].photo_views==recovered.scene.items[0].photo_views)
    assert(recovered.scene.items[1].appearance_fit==fit and recovered.scene.items[1].appearance_mode=="rig")
    assert(recovered.scene.items[1].reference==single_path and recovered.scene.items[1].manual_face_fit)
    assert(editor.restore_snapshot(scene))
    second=editor._find(second_id)
    assert(second.appearance_fit==fit and second.appearance_mode=="rig" and second.photo_points==manual_points)
    assert(second.node.find_child("AnatomyBody",true,false).material_overlay is ShaderMaterial)

    actor=editor._find(id)
    assert(actor.photo_views==photos)
    top=actor.node.find_child("Top_tee",true,false)
    assert(top.visible and top.material_override is ShaderMaterial)
    assert(editor._set_actor_wardrobe(id,{"top":"white shirt"}))
    assert(actor.node.find_child("Top_shirt",true,false).material_override is StandardMaterial3D)
    assert(editor._set_actor_wardrobe(id,{}))
    assert(top.visible and top.material_override is ShaderMaterial)
    assert(editor._assign_actor_reference(id,""))
    assert(not actor.has("photo_views") and not actor.has("photo_points"))
    DirAccess.remove_absolute(backup)
    # Real phone-workflow receiver: the two already-bound identity photos
    # enter the same native analysis pipeline sequentially, without a
    # second picker or identity reassignment. The original prompt wardrobe
    # stays with each actor. The native test double supplies bounded atlas
    # observations just as the Android callback does.
    var phone_prompt="subject_definitions:\nS1: man wearing a blue shirt.\nS2: woman wearing a white hoodie.\ndetailed_description:\n[Shot 1] S1 approaches S2.\n[Shot 2] S2 turns."
    var graph={"format":2,"nodes":[
        {"id":"p","type":"core.prompt","params":{"prompt":phone_prompt},"inputs":{}},
        {"id":"a","type":"core.image","params":{"uri":"phone/a.png"},"inputs":{}},
        {"id":"b","type":"core.image","params":{"uri":"phone/b.png"},"inputs":{}},
        {"id":"v","type":"h3.sample","params":{"width":"640","height":"384"},"inputs":{"prompt":"p:prompt","reference":"a:image","reference_character_2":"b:image"}}
    ]}
    var packet_photos=[]
    for entry in [{"node":"a","asset":photos.front},{"node":"b","asset":single_path}]:
        var bytes=FileAccess.get_file_as_bytes(entry.asset)
        packet_photos.append({"node":entry.node,"base64":Marshalls.raw_to_base64(bytes),"sha256":preload("res://phone_workflow.gd").digest(bytes)})
    editor._open_phone_workflow({"name":"Two reference actors","graph":graph,"images":packet_photos})
    assert(editor.items.size()==2 and editor.imported_actor_photo_queue.size()==2)
    editor._advance_imported_actor_photos()
    assert(editor.photo_analysis_job.actor=="actor_s1")
    var lead_ref=editor._find("actor_s1").reference
    var follower_ref=editor._find("actor_s2").reference
    assert(lead_ref!=follower_ref)
    var first_atlas=ProjectSettings.globalize_path("user://director-imported-actor-a.png")
    var measured=atlas.duplicate()
    measured.fill_rect(Rect2i(4*D+D/4,D/2,D/2,D/3),Color.TRANSPARENT)
    measured.set_pixel(5*D+8,0,Color.WHITE)
    measured.set_pixel(5*D+6,0,Color(.95/3.0,2.0/4.0,(.5+1)/4.0))
    measured.set_pixel(5*D+7,0,Color(.5,0,0))
    assert(Character.has_slot(measured,4) and Character.hair_masked(measured,0))
    assert(measured.save_png(first_atlas)==OK)
    editor._photo_analysis_complete(double.id,JSON.stringify({"atlas":first_atlas,"points":[.31,.4,.69,.4,.5,.75]}))
    editor._advance_imported_actor_photos()
    assert(editor.photo_analysis_job.actor=="actor_s2")
    var next_atlas=ProjectSettings.globalize_path("user://director-imported-actor-b.png")
    assert(single_atlas.save_png(next_atlas)==OK)
    editor._photo_analysis_complete(double.id,JSON.stringify({"atlas":next_atlas,"points":[.32,.39,.68,.39,.50,.74]}))
    assert(editor.imported_actor_photo_queue.is_empty() and editor.photo_analysis_job.is_empty())
    assert(editor._find("actor_s1").reference==lead_ref and editor._find("actor_s2").reference==follower_ref)
    assert(editor._find("actor_s1").wardrobe.top=="blue shirt" and editor._find("actor_s2").wardrobe.top=="white hoodie")
    assert(editor._find("actor_s1").asset!=editor._find("actor_s2").asset)
    var imported_lead=editor._find("actor_s1")
    var imported_follow=editor._find("actor_s2")
    assert(imported_lead.wardrobe_from_prompt and imported_follow.wardrobe_from_prompt)
    var imported_top=imported_lead.node.find_child("Top_tee",true,false)
    assert(imported_top.visible and imported_top.material_override is ShaderMaterial)
    assert(not imported_lead.node.find_child("Outfit_original",true,false).visible)
    assert(not imported_follow.node.find_child("Top_shirt",true,false).visible)
    assert(not imported_follow.node.find_child("Outfit_original",true,false).visible)
    var measured_hair=imported_lead.node.find_child("Hair",true,false)
    assert(measured_hair.visible and measured_hair.material_override.get_shader_parameter("masked")==Vector4(1,0,0,0))
    assert(absf(measured_hair.mesh.get_aabb().size.y-measured_hair.get_meta("photo_original_mesh").get_aabb().size.y)>.03)
    # A later deliberate wardrobe override still takes priority.
    assert(editor._set_actor_wardrobe(imported_lead.id,{"top":"white shirt"}))
    assert(not imported_lead.has("wardrobe_from_prompt"))
    assert(imported_lead.node.find_child("Top_shirt",true,false).visible)
    assert(not imported_lead.node.find_child("Top_shirt",true,false).material_override is ShaderMaterial)
    for shot in editor.timeline.shots:
        for state in [shot.start,shot.end]:
            assert(state.items[0].reference==lead_ref and state.items[1].reference==follower_ref)
            assert(state.items[0].photo_points!=state.items[1].photo_points)
    print("DIRECTOR_IMPORTED_WORKFLOW_AUTOMATIC_APPEARANCE_PASSED")
    print("DIRECTOR_MULTI_VIEW_CHARACTER_PERSISTENCE_AND_RIG_PASSED")
    quit()
