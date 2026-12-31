extends SceneTree
const Volume=preload("res://character_volume.gd")
const Hull=preload("res://multiview_object.gd")
const Face=preload("res://facial_pose.gd")

func _initialize():call_deferred("_run")

# Deterministic calibrated photo-like orthographic fixture measured from
# the real production rig, with a deliberately different photographed
# body/garment/hair envelope. No built-in rig surface is reused as output.
func _segment_distance(p: Vector3,a: Vector3,b: Vector3) -> float:
    var d=b-a
    var t=clampf((p-a).dot(d)/maxf(.0001,d.length_squared()),0,1)
    return p.distance_to(a+t*d)

func _fixture(bind: Dictionary) -> Dictionary:
    var j: Dictionary=bind.joints
    var h: float=bind.bounds.size.y
    var y0: float=bind.bounds.position.y
    var segments=[]
    for side in ["Left","Right"]:
        segments.append([j[side+"Arm"],j[side+"ForeArm"],.072])
        segments.append([j[side+"ForeArm"],j[side+"Hand"],.052])
        segments.append([j[side+"Hand"],j[side+"Hand"]+Vector3(.04 if side=="Left" else -.04,-.075,.02),.049])
        segments.append([j[side+"UpLeg"],j[side+"Leg"],.092])
        segments.append([j[side+"Leg"],j[side+"Foot"],.057])
        segments.append([j[side+"Foot"],j[side+"Foot"]+Vector3(0,-.05,.095),.06])
    # The head and a rounded asymmetrical hair volume deliberately don't
    # share the template vertex positions. A broad top and flared hem
    # demonstrate that visible clothing is volumetric.
    var ellipsoids=[[Vector3(0,h*.69+y0,0),Vector3(.225,.30,.15)],
        [Vector3(0,h*.55+y0,0),Vector3(.235,.13,.18)],
        [Vector3(0,h*.92+y0,.035),Vector3(.105,.125,.11)],
        [Vector3(.035,h*.88+y0,-.087),Vector3(.125,.16,.095)]]
    var projected={}
    for role in Hull.ROLES:
        var image=Image.create_empty(256,320,false,Image.FORMAT_RGBA8)
        var matte=Image.create_empty(256,320,false,Image.FORMAT_RGBA8)
        image.fill(Color("#272b31"));matte.fill(Color.BLACK)
        projected[role]={"photo":image,"mask":matte}
    var factor=2.0/320.0
    # Rasterization via a bounded 3D sample grid; same physical coordinates
    # are projected in all four directions, just as level camera views.
    for y in range(6,314,2):
        var py=(320-y)*factor-.10
        for x in range(-70,71):
            for z in range(-23,24):
                var p=Vector3(x*.011,py,z*.011)
                var occupied=false
                for s in segments:
                    if _segment_distance(p,s[0],s[1])<s[2]:occupied=true;break
                if not occupied:
                    for shape in ellipsoids:
                        if ((p-shape[0])/shape[1]).length_squared()<1:occupied=true;break
                if not occupied:continue
                for role in Hull.ROLES:
                    var u=p.x if role=="front" else (-p.x if role=="back" else (p.z if role=="left" else -p.z))
                    var px=roundi(128+u/factor)
                    if px<2 or px>=254:continue
                    var color=Color("#a86845") if py>h*.84 else (Color("#1b5fac") if py>h*.50 else Color("#482c68"))
                    if role=="back":color=color.darkened(.17)
                    if role=="left":color=color.lightened(.13)
                    if role=="right":color=color.darkened(.09)
                    projected[role].mask.fill_rect(Rect2i(px-1,y-1,3,3),Color.WHITE)
                    projected[role].photo.fill_rect(Rect2i(px-1,y-1,3,3),color)
    return projected

func _run():
    var editor=load("res://main.tscn").instantiate()
    editor.skip_project_restore=true
    root.add_child(editor)
    await process_frame
    var actor: Dictionary=editor.items[1]
    var bind=Volume.capture(actor.node)
    assert(not bind.is_empty())
    var observations=_fixture(bind)
    var actor_id: String=actor.id
    var views={}
    var masks={}
    for role in Hull.ROLES:
        var photo="user://test_scan_"+role+".png"
        var mask="user://director-test-scan-mask-"+role+".png"
        assert(observations[role].photo.save_png(photo)==OK)
        assert(observations[role].mask.save_png(mask)==OK)
        views[role]=photo
        masks[role]=ProjectSettings.globalize_path(mask)
    assert(editor.timeline.append_shot(editor.snapshot())==0)
    assert(editor.timeline.set_boundary(0,"end",editor.snapshot(),"old-guide.png"))
    assert(editor.timeline.set_keyframe(0,20,editor.snapshot(),"old-guide.png"))
    assert(editor.timeline.append_shot(editor.snapshot())==1)
    assert(editor._apply_character_views(actor_id,views,editor.project_id,actor.node.get_instance_id()))
    # Drive the same native-result callback used on Android. Fixture masks
    # are observations of known geometry, not an injected mesh.
    var ticket="fixture-"+str(Time.get_ticks_usec())
    editor.photo_analysis_job={"id":ticket,"role":"character","project":editor.project_id,
        "actor":actor_id,"instance":actor.node.get_instance_id(),"path":views.front,"views":views.duplicate(true)}
    # Independent front/close-up points, skin matte and relative facial depth.
    # Deliberately use a nonuniform depth signal and verify relief executes.
    var front=observations.front.photo
    var face_mask=Image.create_empty(256,320,false,Image.FORMAT_RGB8)
    var face_depth=Image.create_empty(256,320,false,Image.FORMAT_RGB8)
    for y in range(320):
        for x in range(256):
            if Vector2((x-128)/13.0,(y-35)/18.0).length_squared()<1:
                face_mask.set_pixel(x,y,Color.WHITE)
                var value=clampf(1.0-absf(x-128)/14.0,0,1)
                face_depth.set_pixel(x,y,Color(value,value,value))
    var face_mask_path=ProjectSettings.globalize_path("user://director-test-face-mask.png")
    var face_depth_path=ProjectSettings.globalize_path("user://director-test-face-depth.png")
    assert(face_mask.save_png(face_mask_path)==OK and face_depth.save_png(face_depth_path)==OK)
    var points=[.47,.107,.53,.107,.50,.14]
    editor._photo_analysis_complete(ticket,JSON.stringify({"body_masks":masks,"points":points,"front_points":points,"face_mask":face_mask_path,"face_depth":face_depth_path}))
    assert(editor.character_volume_thread!=null)
    while editor.character_volume_thread!=null:await process_frame
    assert(actor.has("scan_asset") and FileAccess.file_exists(actor.scan_asset))
    var path: String=actor.scan_asset
    var part=actor.node.find_child(Volume.MESH_NAME,true,false) as MeshInstance3D
    assert(part!=null and part.visible and part.skin!=null)
    var mesh: ArrayMesh=part.mesh
    var arrays=mesh.surface_get_arrays(0)
    assert(arrays[Mesh.ARRAY_VERTEX].size()>1000 and arrays[Mesh.ARRAY_BONES].size()==arrays[Mesh.ARRAY_VERTEX].size()*4)
    assert(mesh.get_blend_shape_count()==5)
    var weight=arrays[Mesh.ARRAY_WEIGHTS]
    for i in range(0,weight.size(),4):assert(absf(weight[i]+weight[i+1]+weight[i+2]+weight[i+3]-1.0)<.005)
    var rig=editor._rig(actor)
    var i=rig.find_bone("mixamorig_LeftForeArm")
    assert(i>=0)
    # Exercise actual skinned vertex positions using the installed skin's
    # bind transforms and posed skeleton. At least one weighted forearm
    # vertex must move, rather than only changing a hidden mannequin bone.
    var before=rig.get_bone_global_pose(i)
    var first_guide: Image
    if DisplayServer.get_name()!="headless":
        var center: Vector3=actor.node.global_position+Vector3(0,.90,0)
        editor.render_camera.global_position=center+Vector3(0,.05,3.4)
        editor.render_camera.look_at(center)
        editor.render_camera.fov=40
        var guide_path=await editor._capture_guide()
        assert(not guide_path.is_empty())
        first_guide=Image.load_from_file(guide_path)
        assert(first_guide!=null and not first_guide.is_empty())
        var blue=0
        for y in range(0,first_guide.get_height(),2):
            for x in range(0,first_guide.get_width(),2):
                var c=first_guide.get_pixel(x,y)
                if c.b>c.r*1.45 and c.b>c.g*1.18 and c.b>.15:blue+=1
        assert(blue>40)
    var changed=0
    rig.set_bone_pose_rotation(i,Quaternion(Vector3.FORWARD,.65)*rig.get_bone_pose_rotation(i))
    rig.force_update_all_bone_transforms()
    for v in range(arrays[Mesh.ARRAY_VERTEX].size()):
        for j in range(4):
            var k=v*4+j
            var b: int=arrays[Mesh.ARRAY_BONES][k]
            if part.skin.get_bind_bone(b)==i and weight[k]>.6:
                var local: Vector3=part.skin.get_bind_pose(b)*arrays[Mesh.ARRAY_VERTEX][v]
                if (before*local).distance_to(rig.get_bone_global_pose(i)*local)>.01:changed+=1
                break
    assert(changed>20)
    if first_guide!=null:
        var posed=Image.load_from_file(await editor._capture_guide())
        assert(posed!=null and posed.get_size()==first_guide.get_size())
        var pixels=0
        for y in range(0,posed.get_height(),2):
            for x in range(0,posed.get_width(),2):
                var a=first_guide.get_pixel(x,y)
                var b=posed.get_pixel(x,y)
                if absf(a.r-b.r)+absf(a.g-b.g)+absf(a.b-b.b)>.20:pixels+=1
        assert(pixels>40)
        print("DIRECTOR_PHOTO_VOLUME_GUIDE_PIXELS_PASSED")
    assert(Face.apply(actor.node,{"expression":"smile","strength":1.0,"jaw_open":.3,"tongue_out":0.0})>0)
    assert(part.get_blend_shape_value(0)>.9)
    for old in actor.node.find_children("*","MeshInstance3D",true,false):
        if old!=part and old.skin!=null:assert(not old.visible)
    assert("tongue" not in Face.capabilities(actor.node))
    var shot=editor.timeline.shots[0]
    assert(shot.start_guide=="" and shot.end_guide=="" and shot.keyframes[0].guide=="")
    assert(editor.timeline.shots[1].start_guide=="")
    for state in [shot.start,shot.end,shot.keyframes[0].scene,editor.timeline.shots[1].start]:
        var found=false
        for entry in state.items:
            if entry.id==actor_id:
                assert(entry.scan_asset==path)
                found=true
        assert(found)
    assert(not editor.timeline.wire_dict().shots[0].start.items[1].has("scan_asset"))
    print("DIRECTOR_PHOTO_VOLUME_SKIN_AND_GLB_PASSED")
    # Changing/reopening/duplicating scenes must restore the real mesh;
    # wardrobe override can be removed to recover the scan.
    var current=editor.snapshot()
    editor.scan_cache.clear()
    assert(editor.restore_snapshot(current))
    actor=editor._find(actor_id)
    assert(actor.node.find_child(Volume.MESH_NAME,true,false)!=null)
    assert(editor._set_actor_wardrobe(actor_id,{"top":"shirt"}))
    assert(actor.node.find_child(Volume.MESH_NAME,true,false)==null)
    assert(actor.node.find_child("Body",true,false).visible)
    assert(editor._set_actor_wardrobe(actor_id,{}))
    assert(actor.node.find_child(Volume.MESH_NAME,true,false)!=null)
    editor._select(actor_id)
    editor.duplicate_selected()
    assert(editor._find(editor.selected_id).scan_asset==path)
    var portable="user://character_volume_test.zip"
    var saved={"schema":3,"project_id":editor.project_id,"scene":editor.snapshot(),"timeline":editor.timeline.to_dict(),"soundtrack":""}
    var bundle=preload("res://project_bundle.gd")
    assert(bundle.write_backup(portable,saved)=="Editable backup saved.")
    var recovered=bundle.read_backup(portable,"user://character_volume_test_assets")
    assert(not recovered.is_empty())
    editor.scan_cache.clear()
    assert(editor.restore_snapshot(recovered.scene))
    assert(editor._find(actor_id).node.find_child(Volume.MESH_NAME,true,false)!=null)
    assert(editor.timeline.from_dict(recovered.timeline))
    assert(editor._assign_actor_reference(actor_id,""))
    assert(not editor._find(actor_id).has("scan_asset"))
    assert(editor._find(actor_id).node.find_child(Volume.MESH_NAME,true,false)==null)
    assert(not editor.timeline.shots[0].start.items[1].has("scan_asset"))
    print("DIRECTOR_PHOTO_VOLUME_EDITOR_BACKUP_TIMELINE_PASSED")
    DirAccess.remove_absolute(ProjectSettings.globalize_path(portable))
    quit(0)
