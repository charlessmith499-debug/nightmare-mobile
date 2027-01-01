extends SceneTree
const Multi=preload("res://multiview_object.gd")

class MaskPicker extends RefCounted:
    signal photo_analysis_complete(ticket: String,encoded: String)
    var ticket=""
    var requested: Array[String]=[]
    func analyse_director_photo(id: String,role: String,path: String):
        assert(role=="object_mask" and FileAccess.file_exists(path))
        requested.append(path)
        ticket=id

func _initialize():
    call_deferred("_run")

func _observation(role: String) -> Dictionary:
    var photo=Image.create_empty(96,96,false,Image.FORMAT_RGBA8)
    photo.fill({"front":Color.RED,"back":Color.BLUE,"left":Color.GREEN,"right":Color.YELLOW}[role])
    var mask=Image.create_empty(96,96,false,Image.FORMAT_RGBA8)
    mask.fill(Color.BLACK)
    for y in range(96):
        for x in range(96):
            if role in ["front","back"]:
                var r=Vector2(x-47.5,y-47.5).length()
                if r>=15 and r<=31:mask.set_pixel(x,y,Color.WHITE)
            elif x>=36 and x<60 and y>=17 and y<79:mask.set_pixel(x,y,Color.WHITE)
    return {"photo":photo,"mask":mask}

func _run():
    # Reject detached foreground noise without filling the central hole
    # of a ring-shaped front/back silhouette.
    var noisy=_observation("front")
    noisy.mask.set_pixel(2,2,Color.WHITE)
    var prepared=Multi._prepare(noisy.photo,noisy.mask)
    assert(not prepared.is_empty())
    assert(prepared.mask.get_pixel(0,0).r<.5)
    assert(prepared.mask.get_pixel(64,64).r<.5)
    assert(prepared.mask.get_pixel(64,20).r>.5)
    print("DIRECTOR_MULTIVIEW_SILHOUETTE_CLEANUP_PASSED")
    var views={}
    for role in Multi.ROLES:views[role]=_observation(role)
    var incomplete=views.duplicate()
    incomplete.erase("back")
    assert(Multi.build(incomplete)==null)
    # An isolated mask artifact must not stretch the reconstructed hull
    # or create a detached 3D fragment.
    var noisy_views=views.duplicate(true)
    var bad_mask: Image=noisy_views["front"]["mask"].duplicate()
    bad_mask.set_pixel(10,10,Color.WHITE)
    noisy_views["front"]["mask"]=bad_mask
    var clean_front=Multi._prepare(views["front"]["photo"],views["front"]["mask"])
    var noisy_front=Multi._prepare(noisy_views["front"]["photo"],bad_mask)
    assert(not clean_front.is_empty() and not noisy_front.is_empty())
    assert(is_equal_approx(clean_front.aspect,noisy_front.aspect))
    assert(clean_front.crop.is_equal_approx(noisy_front.crop))
    print("DIRECTOR_MULTIVIEW_NOISE_REJECTION_PASSED")
    var mesh=Multi.build(views)
    assert(mesh!=null)
    var bounds=mesh.get_aabb()
    assert(bounds.size.x>.7 and bounds.size.y>.7 and bounds.size.z>.25 and bounds.size.z<.5)
    var edges={}
    var faces=mesh.get_faces()
    var center=bounds.get_center()
    for i in range(0,faces.size(),3):
        assert(Geometry3D.ray_intersects_triangle(Vector3(center.x,center.y,bounds.end.z+1),Vector3.FORWARD,faces[i],faces[i+1],faces[i+2])==null)
        for j in range(3):
            var a=str(faces[i+j]);var b=str(faces[i+(j+1)%3])
            var key=a+"|"+b if a<b else b+"|"+a
            edges[key]=edges.get(key,0)+1
    for count in edges.values():assert(count==2)
    var arrays=mesh.surface_get_arrays(0)
    var atlas=mesh.surface_get_material(0).albedo_texture.get_image()
    # A reconstructed object must not acquire black seams where adjacent
    # view tiles meet; all four tile gutters repeat the real edge colors.
    for role in Multi.ROLES:
        var index=Multi.ROLES.find(role)
        var start=Vector2i(index%2,index/2)*(Multi.TILE+2*Multi.PAD)+Vector2i(Multi.PAD,Multi.PAD)
        var expected={"front":Color.RED,"back":Color.BLUE,"left":Color.GREEN,"right":Color.YELLOW}[role]
        assert(atlas.get_pixelv(start-Vector2i.ONE).is_equal_approx(expected))
        assert(atlas.get_pixelv(start+Vector2i(Multi.TILE,Multi.TILE)).is_equal_approx(expected))
        assert(atlas.get_pixelv(start+Vector2i(-1,int(Multi.TILE/2))).is_equal_approx(expected))
    print("DIRECTOR_MULTIVIEW_TEXTURE_SEAMS_PASSED")
    var colors={}
    for uv in arrays[Mesh.ARRAY_TEX_UV]:
        var px=Vector2i(uv*Vector2(atlas.get_size()))
        var color=atlas.get_pixelv(px)
        colors[color.to_html(false)]=true
    for color in [Color.RED,Color.BLUE,Color.GREEN,Color.YELLOW]:assert(colors.has(color.to_html(false)))
    print("DIRECTOR_FOUR_VIEW_CLOSED_VOLUME_AND_ALL_TEXTURES_PASSED")
    # Exercise the production asynchronous import ownership and native-mask
    # sequence. One photo still uses the existing depth path.
    var editor=load("res://main.tscn").instantiate()
    editor.skip_project_restore=true
    root.add_child(editor)
    await process_frame
    var picker=MaskPicker.new()
    editor.wifi_direct=picker
    var paths={}
    var mask_paths={}
    for role in Multi.ROLES:
        paths[role]=editor._store_asset(views[role].photo.save_png_to_buffer(),"png")
        mask_paths[role]=ProjectSettings.globalize_path("user://test_mask_"+role+".png")
        assert(views[role].mask.save_png(mask_paths[role])==OK)
    var previous_count: int=editor.items.size()
    assert(editor._start_multiview_object(paths))
    for role in Multi.ROLES:
        assert(editor.photo_analysis_job.role=="object_views")
        editor._photo_analysis_complete(picker.ticket,JSON.stringify({"mask":mask_paths[role]}))
        await process_frame
        await process_frame
    var deadline=Time.get_ticks_msec()+60000
    while not editor.photo_analysis_job.is_empty() and Time.get_ticks_msec()<deadline:
        await create_timer(.05).timeout
    assert(editor.photo_analysis_job.is_empty())
    assert(editor.items.size()==previous_count+1 and picker.requested.size()==4)
    var item=editor._find(editor.selected_id)
    assert(item.preset=="Custom" and item.asset.ends_with(".glb"))
    assert(item.reference==paths.front and item.photo_views==paths)
    assert(absf((item.node.global_transform*editor._mesh_bounds(item.node)).position.y)<.001)
    var id=item.id
    assert(editor.restore_snapshot(editor.snapshot()))
    assert(editor._find(id).photo_views==paths)
    editor._select(id)
    editor.duplicate_selected()
    assert(editor._find(editor.selected_id).photo_views==paths)
    # The saved object remains a full multi-view reference on the same
    # immutable media/scene-package path used by the real shot dispatch.
    var state=editor.snapshot()
    var authored={"start":state,"end":state,"keyframes":[]}
    var queued={"type":"SHOT_READY","project_id":"views_test","shot_id":"shot_0001","revision":1,
        "shot":authored,"references":{"characters":[]},"previous_ending_frames":[]}
    var Media=preload("res://director_media_transfer.gd")
    assert(Media.stage_package(queued,authored,[],editor.EXCHANGE_OUTGOING.path_join("media")))
    var sources=[]
    for asset in queued.media_manifest.assets:sources.append_array(asset.sources)
    for role in paths:assert(paths[role] in sources)
    assert(item.asset in sources)
    editor.wifi_direct=null
    for path in mask_paths.values():DirAccess.remove_absolute(path)
    print("DIRECTOR_FOUR_VIEW_IMPORT_ROUNDTRIP_PASSED")
    quit(0)
