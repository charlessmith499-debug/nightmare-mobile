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
    var scene=editor.snapshot()
    var backup=ProjectSettings.globalize_path("user://multi_view_backup.zip")
    var saved=editor._read_saved_project(editor._project_save_path())
    assert(Bundle.write_backup(backup,saved)=="Editable backup saved.")
    var recovered=Bundle.read_backup(backup,editor.ASSET_DIR)
    assert(not recovered.is_empty())
    assert(recovered.scene.items[0].photo_views.size()==5)
    for role in photos:assert(FileAccess.get_sha256(recovered.scene.items[0].photo_views[role])==FileAccess.get_sha256(photos[role]))
    assert(recovered.timeline.shots[0].start.items[0].photo_views==recovered.scene.items[0].photo_views)
    assert(editor.restore_snapshot(scene))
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
    print("DIRECTOR_MULTI_VIEW_CHARACTER_PERSISTENCE_AND_RIG_PASSED")
    quit()
