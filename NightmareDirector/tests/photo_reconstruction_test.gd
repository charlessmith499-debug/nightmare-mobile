extends SceneTree
const Reconstruction=preload("res://photo_reconstruction.gd")
const Character=preload("res://photo_character.gd")
const Timeline=preload("res://shot_timeline.gd")

class PickerDouble extends RefCounted:
    signal android_file_selected(path: String)
    signal android_file_cancelled
    signal android_file_saved
    signal android_file_error(message: String,terminal: bool)
    signal photo_analysis_complete(ticket: String,encoded: String)
    var role=""
    var ticket=""
    var analysis_role=""
    var analysis_path=""
    func pick_android_file(value: String):role=value
    func analyse_director_photo(id: String,value: String,path: String):
        ticket=id
        analysis_role=value
        analysis_path=path

func _initialize():
    call_deferred("_run")

func _run():
    var photo=Image.create_empty(96,96,false,Image.FORMAT_RGBA8)
    var mask=Image.create_empty(96,96,false,Image.FORMAT_RGBA8)
    var depth=Image.create_empty(96,96,false,Image.FORMAT_RGBA8)
    mask.fill(Color.BLACK)
    # An L-shaped cutout, with a genuine hole and non-planar depth. The
    # reconstruction must retain the silhouette, close the volume and
    # survive export as a portable, textured mesh.
    for y in range(96):
        for x in range(96):
            photo.set_pixel(x,y,Color(float(x)/96.0,float(y)/96.0,.3))
            if x>=12 and x<84 and y>=12 and y<84 and not (x>38 and x<58 and y>38 and y<58):
                mask.set_pixel(x,y,Color.WHITE)
            var z=float(x+y)/190.0
            depth.set_pixel(x,y,Color(z,z,z))
    var mesh=Reconstruction.build(photo,mask,depth)
    assert(mesh!=null and mesh.get_aabb().size.z>.18)
    var edges={}
    var faces=mesh.get_faces()
    assert(faces.size()>1000)
    # Every undirected edge of the reconstructed solid has exactly two
    # incident triangles; it is not an open depth relief or front quad.
    for i in range(0,faces.size(),3):
        for j in range(3):
            var a=str(faces[i+j]);var b=str(faces[i+(j+1)%3])
            var key=a+"|"+b if a<b else b+"|"+a
            edges[key]=edges.get(key,0)+1
    for count in edges.values():assert(count==2)
    var flat=depth.duplicate();flat.fill(Color.WHITE)
    assert(Reconstruction.build(photo,mask,flat)==null)
    # Slender-object field regression: noisy inverse-depth must not
    # stretch a utensil's back by half its entire length.
    var narrow_mask=Image.create_empty(96,96,false,Image.FORMAT_RGBA8)
    narrow_mask.fill(Color.BLACK)
    var noisy=Image.create_empty(96,96,false,Image.FORMAT_RGBA8)
    noisy.fill(Color.BLACK)
    for y in range(8,88):
        for x in range(44,52):
            narrow_mask.set_pixel(x,y,Color.WHITE)
            var z=.25+float(y-8)*.004
            if (x+y*13)%17==0:z=1.0
            noisy.set_pixel(x,y,Color(z,z,z))
    var utensil=Reconstruction.build(photo,narrow_mask,noisy)
    assert(utensil!=null)
    var utensil_bounds=utensil.get_aabb()
    assert(utensil_bounds.size.y>.85)
    assert(utensil_bounds.size.z<.13)
    print("DIRECTOR_SLENDER_PROP_DEPTH_SPIKE_REGRESSION_PASSED")
    # Ring-like foreground: discard detached matte specks, keep the open
    # center, round staircase corners, and retain a closed shell.
    var ring_mask=Image.create_empty(96,96,false,Image.FORMAT_RGBA8)
    ring_mask.fill(Color.BLACK)
    for y in range(96):
        for x in range(96):
            var radius=Vector2(x-47.5,y-47.5).length()
            if radius>16 and radius<31:ring_mask.set_pixel(x,y,Color.WHITE)
    ring_mask.set_pixel(2,2,Color.WHITE)
    var ring=Reconstruction.build(photo,ring_mask,depth)
    assert(ring!=null)
    var ring_bounds=ring.get_aabb()
    assert(absf(ring_bounds.position.y)<.00001)
    assert(absf(ring_bounds.size.x-ring_bounds.size.y)<.02)
    var ring_faces=ring.get_faces()
    var ring_edges={}
    var center=ring_bounds.get_center()
    var ray_origin=Vector3(center.x,center.y,ring_bounds.end.z+1)
    for i in range(0,ring_faces.size(),3):
        assert(Geometry3D.ray_intersects_triangle(ray_origin,Vector3.FORWARD,ring_faces[i],ring_faces[i+1],ring_faces[i+2])==null)
        for j in range(3):
            var a=str(ring_faces[i+j]);var b=str(ring_faces[i+(j+1)%3])
            var key=a+"|"+b if a<b else b+"|"+a
            ring_edges[key]=ring_edges.get(key,0)+1
    for count in ring_edges.values():assert(count==2)
    var clean=Reconstruction._clean_mask({Vector2i(4,4):true},96,96,ring_mask)
    assert(clean.is_empty())
    print("DIRECTOR_RING_HOLE_AND_CLEAN_CONTOUR_PASSED")

    var path=ProjectSettings.globalize_path("user://reconstruction_test.glb")
    assert(Reconstruction.save_glb(photo,mask,depth,path))
    var state=GLTFState.new()
    var doc=GLTFDocument.new()
    assert(doc.append_from_file(path,state)==OK)
    var reconstructed=doc.generate_scene(state)
    var instances=reconstructed.find_children("*","MeshInstance3D",true,false)
    assert(not instances.is_empty())
    var restored=instances[0] as MeshInstance3D
    assert(restored.name=="ReconstructedSurface")
    assert(restored.mesh.get_aabb().size.z>.18)
    assert(restored.mesh.surface_get_material(0).albedo_texture!=null)
    reconstructed.free()
    DirAccess.remove_absolute(path)
    # A skinned garment is retextured in rest space, without replacing its
    # skeleton or changing any vertex positions, skin weights or bone IDs.
    var actor=Node3D.new()
    root.add_child(actor)
    var skeleton=Skeleton3D.new()
    actor.add_child(skeleton)
    skeleton.add_bone("spine")
    var garment=MeshInstance3D.new()
    garment.name="Top_shirt"
    skeleton.add_child(garment)
    var arrays=[]
    arrays.resize(Mesh.ARRAY_MAX)
    arrays[Mesh.ARRAY_VERTEX]=PackedVector3Array([Vector3(-.2,.6,.1),Vector3(.2,.6,.1),Vector3(0,1,.1)])
    arrays[Mesh.ARRAY_NORMAL]=PackedVector3Array([Vector3.FORWARD,Vector3.FORWARD,Vector3.FORWARD])
    arrays[Mesh.ARRAY_BONES]=PackedInt32Array([0,0,0,0,0,0,0,0,0,0,0,0])
    arrays[Mesh.ARRAY_WEIGHTS]=PackedFloat32Array([1,0,0,0,1,0,0,0,1,0,0,0])
    var original=ArrayMesh.new()
    original.add_surface_from_arrays(Mesh.PRIMITIVE_TRIANGLES,arrays)
    garment.mesh=original
    garment.skin=skeleton.create_skin_from_rest_transforms()
    garment.skeleton=garment.get_path_to(skeleton)
    var atlas=Image.create_empty(384,128,false,Image.FORMAT_RGBA8)
    atlas.fill(Color.TRANSPARENT)
    atlas.fill_rect(Rect2i(0,0,128,128),Color.RED)
    assert(Character.apply(actor,atlas,{}))
    var changed=garment.mesh.surface_get_arrays(0)
    assert(changed[Mesh.ARRAY_VERTEX]==arrays[Mesh.ARRAY_VERTEX])
    assert(changed[Mesh.ARRAY_BONES]==arrays[Mesh.ARRAY_BONES])
    assert(changed[Mesh.ARRAY_WEIGHTS]==arrays[Mesh.ARRAY_WEIGHTS])
    assert(garment.material_override.albedo_texture.get_image().get_pixel(64,64).r>.9)
    assert(not Character.apply(actor,atlas,{"top":"blue shirt"}))
    assert(garment.mesh==original)
    actor.free()
    print("DIRECTOR_3D_MESH_AND_RIGGED_PHOTO_TEXTURE_PASSED")
    if ResourceLoader.exists("res://assets/slim_man.glb"):
        await _editor_integration(photo,mask,depth,atlas)
    quit(0)

func _editor_integration(photo: Image,mask: Image,depth: Image,atlas: Image) -> void:
    var editor=load("res://main.tscn").instantiate()
    editor.skip_project_restore=true
    root.add_child(editor)
    await process_frame
    assert(editor.items.size()>=2)
    var actor: Dictionary=editor.items[0]
    var id: String=actor.id
    var ref: String=editor._store_asset(photo.save_png_to_buffer(),"png")
    assert(editor._assign_actor_reference(id,ref))
    var atlas_file=ProjectSettings.globalize_path("user://analysis_test_atlas.png")
    assert(atlas.save_png(atlas_file)==OK)
    var job={"actor":id,"instance":actor.node.get_instance_id(),"path":ref}
    editor._finish_character_analysis(job,{"points":[.32,.30,.68,.30,.5,.55],"atlas":atlas_file})
    assert(not str(actor.get("asset","")).is_empty())
    assert(actor.has("photo_points"))
    var garment=actor.node.find_child("Top_shirt",true,false) as MeshInstance3D
    assert(garment!=null and garment.visible and garment.material_override is StandardMaterial3D)
    assert(garment.material_override.albedo_texture!=null)
    var saved: Dictionary=editor.snapshot()
    assert(editor.restore_snapshot(saved))
    var restored: Dictionary=editor._find(id)
    assert(restored.asset==actor.asset)
    assert(restored.node.find_child("Top_shirt",true,false).material_override.albedo_texture!=null)
    # Explicit shot wardrobe continues to take priority over the default.
    assert(editor._set_actor_wardrobe(id,{"top":"blue shirt"}))
    assert(restored.node.find_child("Top_shirt",true,false).material_override.albedo_texture==null)
    var m_path=ProjectSettings.globalize_path("user://analysis_test_mask.png")
    var d_path=ProjectSettings.globalize_path("user://analysis_test_depth.png")
    assert(mask.save_png(m_path)==OK and depth.save_png(d_path)==OK)
    var count: int=editor.items.size()
    # The original Gallery import action must request reconstruction
    # automatically, not create a flat photo prop or open another dialog.
    var import_buttons=0
    for button in editor.find_children("*","Button",true,false):
        if button.text=="Import Object":import_buttons+=1
        assert(button.text not in ["Photo to 3D object","Import flat photo"])
    assert(import_buttons==1)
    editor._choose_prop_from_toolbar()
    var menu=editor.get_node("AddScenePropPicker") as PopupMenu
    var import_entries=0
    for i in range(menu.item_count):
        if menu.get_item_text(i)=="Import Object":import_entries+=1
    assert(import_entries==1)
    menu.hide()
    var picker=PickerDouble.new()
    editor.wifi_direct=picker
    assert(editor._launch_native_pick("object_image","",editor.project_id,0))
    assert(picker.role=="object_image")
    editor._android_file_cancelled()
    editor._android_file_selected(ref)
    assert(editor.items.size()==count and picker.ticket.is_empty())
    assert(editor._launch_native_pick("object_image","","obsolete-project",0))
    editor._android_file_selected(ref)
    assert(editor.items.size()==count and picker.ticket.is_empty())
    assert(editor._launch_native_pick("object_image","",editor.project_id,0))
    editor._android_file_selected(ref)
    assert(not editor._native_picker_busy() and editor.items.size()==count)
    assert(picker.analysis_role=="object_3d" and not picker.ticket.is_empty())
    assert(FileAccess.file_exists(picker.analysis_path))
    editor._photo_analysis_complete(picker.ticket,JSON.stringify({"error":"No reliable depth"}))
    assert(editor.items.size()==count and editor.photo_analysis_job.is_empty())
    assert(editor._launch_native_pick("object_image","",editor.project_id,0))
    editor._android_file_selected(ref)
    assert(editor.items.size()==count)
    editor._photo_analysis_complete(picker.ticket,JSON.stringify({"mask":m_path,"depth":d_path}))
    assert(editor.photo_analysis_job.is_empty())
    editor._android_file_selected(ref)
    editor.wifi_direct=null
    assert(editor.items.size()==count+1)
    var obj: Dictionary=editor._find(editor.selected_id)
    assert(obj.preset=="Custom" and obj.asset.ends_with(".glb"))
    assert(not obj.reference.is_empty() and FileAccess.file_exists(obj.reference))
    assert(FileAccess.get_sha256(obj.reference)==FileAccess.get_sha256(picker.analysis_path))
    assert(is_equal_approx(obj.node.scale.x,.5))
    assert(absf((obj.node.global_transform*editor._mesh_bounds(obj.node)).position.y)<.001)
    var collider=obj.node.find_children("*","CollisionShape3D",true,false)[0] as CollisionShape3D
    assert(collider.shape is ConcavePolygonShape3D)
    var source_ref=obj.reference
    var object_id=obj.id
    assert(editor.restore_snapshot(editor.snapshot()))
    assert(editor._find(object_id).reference==source_ref)
    editor._select(object_id)
    editor.duplicate_selected()
    assert(editor._find(editor.selected_id).reference==source_ref)
    for temporary in [atlas_file,m_path,d_path]:DirAccess.remove_absolute(temporary)
    editor.queue_free()
    print("DIRECTOR_PHOTO_EDITOR_INTEGRATION_PASSED")
