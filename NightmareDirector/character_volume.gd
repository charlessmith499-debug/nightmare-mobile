extends RefCounted
## Photo-derived neutral-pose volume, rigged to the editor's existing named
## skeleton. Neither the template's clothes nor its body surface is copied
## into the visible scan. Only bind-space skin weights/expression deltas are
## transferred. All capture data passed to the worker are private resources.
const Hull=preload("res://multiview_object.gd")
const Face=preload("res://facial_pose.gd")
const Registration=preload("res://face_registration.gd")
const MESH_NAME="PhotoVolume"
const CHANNELS=["smile","fear","anger","surprise","jawOpen"]
const CELL=.055
const MAX_VERTICES=150000
const MAX_FILE_BYTES=48*1024*1024
const JOINTS=["Head","LeftArm","RightArm","LeftForeArm","RightForeArm","LeftHand","RightHand","LeftUpLeg","RightUpLeg","LeftLeg","RightLeg","LeftFoot","RightFoot"]

static func _rig(root: Node3D) -> Skeleton3D:
    var rigs=root.find_children("*","Skeleton3D",true,false)
    return null if rigs.is_empty() else rigs[0]

static func _bind_bone(skin: Skin,index: int,rig: Skeleton3D) -> int:
    if index<0 or index>=skin.get_bind_count():return -1
    var name=skin.get_bind_name(index)
    return skin.get_bind_bone(index) if name==&"" else rig.find_bone(name)

static func _cell(p: Vector3) -> Vector3i:
    return Vector3i((p/CELL).floor())

static func capture(root: Node3D) -> Dictionary:
    var rig=_rig(root)
    if rig==null or rig.get_bone_count()<15:return {}
    var positions=PackedVector3Array()
    var skin_bones=PackedInt32Array()
    var skin_weights=PackedFloat32Array()
    var grid={}
    var face_positions=PackedVector3Array()
    var face_deltas=[]
    for channel in CHANNELS:face_deltas.append(PackedVector3Array())
    var minp=Vector3.INF
    var maxp=-Vector3.INF
    # AnatomyBody is the real neutral rig. Body contains the facial
    # deformation channels. Back/hair shape is supplied by the photos.
    for name in ["AnatomyBody","Body","Hair"]:
        var part=root.find_child(name,true,false) as MeshInstance3D
        if part==null or part.mesh==null or part.skin==null:continue
        var transform=rig.global_transform.affine_inverse()*part.global_transform
        var source: Mesh=part.get_meta("photo_original_mesh",part.mesh)
        if name=="Body" and part.has_meta("neutral_mesh"):source=part.get_meta("neutral_mesh")
        for surface in range(source.get_surface_count()):
            var data=source.surface_get_arrays(surface)
            var verts: PackedVector3Array=data[Mesh.ARRAY_VERTEX]
            var bones: PackedInt32Array=data[Mesh.ARRAY_BONES]
            var weights: PackedFloat32Array=data[Mesh.ARRAY_WEIGHTS]
            if verts.is_empty() or bones.size()!=weights.size() or bones.size()<verts.size()*4:continue
            var stride=bones.size()/verts.size()
            var selected_morphs=[]
            if name=="Body":
                var names=[]
                for i in range(source.get_blend_shape_count()):names.append(source.get_blend_shape_name(i))
                var shapes=source.surface_get_blend_shape_arrays(surface)
                for channel in CHANNELS:
                    var intent=Face.DEFAULT.duplicate()
                    if channel=="jawOpen":intent.jaw_open=1.0
                    else:intent.expression=channel;intent.strength=1.0
                    var deltas=PackedVector3Array();deltas.resize(verts.size())
                    var mapped=Face.weights(names,intent)
                    for index in mapped:
                        var strength: float=mapped[index]
                        if strength<=0 or index>=shapes.size():continue
                        var shape: PackedVector3Array=shapes[index][Mesh.ARRAY_VERTEX]
                        if shape.size()!=verts.size():continue
                        for j in range(verts.size()):
                            var delta=shape[j]-verts[j] if source is ArrayMesh and source.blend_shape_mode==Mesh.BLEND_SHAPE_MODE_NORMALIZED else shape[j]
                            deltas[j]+=transform.basis*delta*strength
                    selected_morphs.append(deltas)
            for i in range(verts.size()):
                var p: Vector3=transform*verts[i]
                if not p.is_finite():continue
                var influence={}
                for j in range(stride):
                    var b=_bind_bone(part.skin,bones[i*stride+j],rig)
                    var w=weights[i*stride+j]
                    if b>=0 and w>0:influence[b]=influence.get(b,0.0)+w
                if influence.is_empty():continue
                var packed=_pack_weights(influence)
                var id=positions.size()
                positions.append(p)
                skin_bones.append_array(packed.bones)
                skin_weights.append_array(packed.weights)
                var key=_cell(p)
                if not grid.has(key):grid[key]=[]
                grid[key].append(id)
                minp=minp.min(p);maxp=maxp.max(p)
                if name=="Body" and selected_morphs.size()==CHANNELS.size():
                    face_positions.append(p)
                    for j in range(CHANNELS.size()):
                        var deltas: PackedVector3Array=face_deltas[j]
                        deltas.append(selected_morphs[j][i])
                        face_deltas[j]=deltas
    if positions.size()<100 or not minp.is_finite() or not maxp.is_finite():return {}
    var joints={}
    var names: Array[String]=[]
    var rests: Array[Transform3D]=[]
    var parents: Array[int]=[]
    for i in range(rig.get_bone_count()):
        var name=rig.get_bone_name(i)
        names.append(name);rests.append(rig.get_bone_rest(i));parents.append(rig.get_bone_parent(i))
        for short in JOINTS:
            if name.ends_with("_"+short) or name.ends_with(":"+short):joints[short]=rig.get_bone_global_rest(i).origin
    if joints.size()!=JOINTS.size():return {}
    return {"positions":positions,"bones":skin_bones,"weights":skin_weights,"grid":grid,"bounds":AABB(minp,maxp-minp),
        "face_positions":face_positions,"face_deltas":face_deltas,"names":names,"rests":rests,"parents":parents,"joints":joints}

static func _pack_weights(influences: Dictionary) -> Dictionary:
    var ids=influences.keys()
    ids.sort_custom(func(a,b):return influences[a]>influences[b] if not is_equal_approx(influences[a],influences[b]) else int(a)<int(b))
    var bones=PackedInt32Array([0,0,0,0])
    var weights=PackedFloat32Array([0,0,0,0])
    var total=0.0
    for i in range(mini(4,ids.size())):
        bones[i]=ids[i];weights[i]=influences[ids[i]];total+=weights[i]
    if total<=.000001:weights[0]=1.0
    else:
        for i in range(4):weights[i]/=total
    return {"bones":bones,"weights":weights}

static func _closest(p: Vector3,bind: Dictionary) -> Dictionary:
    var nearest: Array[int]=[]
    var distances: Array[float]=[]
    var center=_cell(p)
    for radius in [1,2,3]:
        for z in range(-radius,radius+1):
            for y in range(-radius,radius+1):
                for x in range(-radius,radius+1):
                    if radius>1 and maxi(absi(x),maxi(absi(y),absi(z)))!=radius:continue
                    var key=center+Vector3i(x,y,z)
                    if not bind.grid.has(key):continue
                    for i in bind.grid[key]:
                        var d: float=p.distance_squared_to(bind.positions[i])
                        if distances.size()>=4 and d>=distances.back():continue
                        var at=0
                        while at<distances.size() and distances[at]<d:at+=1
                        distances.insert(at,d);nearest.insert(at,i)
                        if distances.size()>4:distances.pop_back();nearest.pop_back()
        if nearest.size()>=4 and distances.back()<pow(CELL*radius,2):break
    if nearest.is_empty():return {}
    var influences={}
    for i in range(nearest.size()):
        var factor=1.0/maxf(.000025,distances[i])
        for j in range(4):
            var b: int=bind.bones[nearest[i]*4+j]
            var w: float=bind.weights[nearest[i]*4+j]*factor
            if w>0:influences[b]=influences.get(b,0.0)+w
    var packed=_pack_weights(influences)
    packed.distance=sqrt(distances[0])
    return packed

# Reject non-A-pose photos before computing expensive geometry. Validate
# all major joints against the projected frontal silhouette with a modest
# tolerance for actual body proportions. This deliberately fails closed for
# arms-down, cropped, crossed or substantially different poses.
static func _joint_coverage(front: Dictionary,bind: Dictionary) -> bool:
    var bounds: AABB=bind.bounds
    var height=bounds.size.y
    var width=height*float(front.aspect)
    if width/height<.42 or width/height>1.05:return false
    var mask: Image=front.mask
    for name in JOINTS:
        var p: Vector3=bind.joints[name]
        var q=Vector2(p.x/width+.5,1.0-(p.y-bounds.position.y)/height)
        var found=false
        var tolerance=.045 if name.ends_with("Hand") else .07
        for y in range(-3,4):
            for x in range(-3,4):
                var offset=Vector2(x/3.0*height/width,y/3.0)*tolerance
                if offset.length()>tolerance*height/width*1.15:continue
                if Hull._sample(mask,q+offset)>.55:found=true
        if not found:return false
    return true

static func _face_uv(front_uv: Vector2,front_points: Array,face_points: Array) -> Vector2:
    var a=Vector2(front_points[0],front_points[1]);var b=Vector2(front_points[2],front_points[3])
    var middle=(a+b)*.5
    var down=Vector2(front_points[4],front_points[5])-middle
    var across=b-a
    var from=front_uv-middle
    var det=across.cross(down)
    if absf(det)<.000001:return Vector2(-1,-1)
    var x=from.cross(down)/det
    var y=across.cross(from)/det
    var fa=Vector2(face_points[0],face_points[1]);var fb=Vector2(face_points[2],face_points[3])
    var fm=(fa+fb)*.5
    return fm+(fb-fa)*x+(Vector2(face_points[4],face_points[5])-fm)*y

static func _sample_image(img: Image,uv: Vector2) -> Color:
    if img==null or not Rect2(0,0,1,1).has_point(uv):return Color.TRANSPARENT
    return img.get_pixelv(Vector2i(uv*Vector2(img.get_size())).clamp(Vector2i.ZERO,img.get_size()-Vector2i.ONE))

static func _valid_detail(detail: Dictionary) -> bool:
    var mask: Image=detail.get("mask")
    return Registration.valid(detail.get("front_points",[])) and Registration.valid(detail.get("points",[])) and mask!=null and not mask.is_empty()

# Affinely register the close-up using independent front/close-up landmarks.
# The original body photograph remains the H3 identity reference; only the
# actual face-skin region of the front texture receives close-up detail.
static func _front_texture(photo: Image,detail: Dictionary) -> Image:
    var closeup: Image=detail.get("photo")
    var mask: Image=detail.get("mask")
    if closeup==null or not _valid_detail(detail):return photo
    var result=photo.duplicate() as Image
    var points: Array=detail.front_points
    var a=Vector2(points[0],points[1]);var b=Vector2(points[2],points[3])
    var span=a.distance_to(b)
    var center=(a+b)*.5
    var ratio=float(photo.get_width())/photo.get_height()
    var rect=Rect2(center-Vector2(span*1.55,span*ratio*1.3),Vector2(span*3.1,span*ratio*3.1)).intersection(Rect2(0,0,1,1))
    var size=Vector2(result.get_size())
    var box=Rect2i(Vector2i(rect.position*size),Vector2i(rect.size*size))
    for y in range(box.position.y,box.end.y):
        for x in range(box.position.x,box.end.x):
            var uv=Vector2(x+.5,y+.5)/size
            var face_uv=_face_uv(uv,points,detail.points)
            var weight=smoothstep(.25,.85,_sample_image(mask,face_uv).r)
            if weight<=0:continue
            var color=_sample_image(closeup,face_uv)
            if color.a>.5:result.set_pixel(x,y,result.get_pixel(x,y).lerp(color,weight))
    return result

static func _depth_range(detail: Dictionary) -> Vector2:
    var values: Array[float]=[]
    var mask: Image=detail.mask
    var depth: Image=detail.depth
    for y in range(64):
        for x in range(64):
            var uv=Vector2(x+.5,y+.5)/64
            if _sample_image(mask,uv).r>.8:values.append(_sample_image(depth,uv).r)
    if values.size()<32:return Vector2.ZERO
    values.sort()
    return Vector2(values[roundi((values.size()-1)*.1)],values[roundi((values.size()-1)*.9)])

# Relative facial inverse-depth can refine the photographed head profile,
# but cannot provide absolute distance. Carve only frontal skin, with a
# small eye-span-dependent bound; identical world positions get identical
# displacement across the texture seams.
static func _refine_face(p: Vector3,bounds: AABB,front: Dictionary,detail: Dictionary,depth_range: Vector2,front_z: PackedFloat32Array) -> Vector3:
    if depth_range.y-depth_range.x<.035 or front_z.is_empty():return p
    var raw=Vector2((p.x-bounds.position.x)/bounds.size.x,1.0-(p.y-bounds.position.y)/bounds.size.y)
    var front_uv: Vector2=front.crop.position+raw*front.crop.size
    var uv=_face_uv(front_uv,detail.front_points,detail.points)
    var mask_weight=smoothstep(.4,.9,_sample_image(detail.mask,uv).r)
    if mask_weight<=0:return p
    var row=clampi(roundi(raw.y*(front_z.size()-1)),0,front_z.size()-1)
    var peak=front_z[row]
    if not is_finite(peak):return p
    var eyes=Vector2(detail.front_points[0],detail.front_points[1]).distance_to(Vector2(detail.front_points[2],detail.front_points[3]))
    var eye_width=eyes/front.crop.size.x*bounds.size.x
    var amount=clampf((depth_range.y-_sample_image(detail.depth,uv).r)/(depth_range.y-depth_range.x),0,1)
    var front_weight=smoothstep(peak-eye_width*.7,peak-eye_width*.18,p.z)
    return p-Vector3(0,0,amount*minf(eye_width*.38,.028)*mask_weight*front_weight)

static func _face_sample(p: Vector3,bind: Dictionary) -> int:
    if p.y<bind.joints.Head.y-.12 or p.z<bind.joints.Head.z+.04:return -1
    var best=-1
    var distance=.055*.055
    for i in range(bind.face_positions.size()):
        var d: float=p.distance_squared_to(bind.face_positions[i])
        if d<distance:best=i;distance=d
    return best

static func build(observations: Dictionary,detail: Dictionary,bind: Dictionary) -> Dictionary:
    if bind.is_empty() or observations.size()!=4:return {"error":"The actor has no compatible neutral-pose rig."}
    var front=Hull._prepare(observations.front.photo,observations.front.mask)
    if front.is_empty() or not _joint_coverage(front,bind):
        return {"error":"Full-body neutral A-pose views are required (arms diagonally out, legs slightly apart)."}
    var detail_ok=_valid_detail(detail)
    if detail_ok:observations.front.photo=_front_texture(observations.front.photo,detail)
    var face_depth: Image=detail.get("depth")
    detail_ok=detail_ok and face_depth!=null and not face_depth.is_empty()
    var volume=Hull.build(observations,112,1024)
    if volume==null:return {"error":"The four body silhouettes cannot be aligned into a reliable volume."}
    var arrays=volume.surface_get_arrays(0)
    var vertices: PackedVector3Array=arrays[Mesh.ARRAY_VERTEX]
    if vertices.size()<1000 or vertices.size()>MAX_VERTICES:return {"error":"Reconstructed surface exceeds the tablet's safe geometry budget."}
    var bounds=volume.get_aabb()
    if bounds.size.y<.1 or bounds.size.x<.1 or bounds.size.z<.025:return {"error":"The observed person has incomplete geometry."}
    var front_z=PackedFloat32Array()
    var depth_range=Vector2.ZERO
    if detail_ok:
        depth_range=_depth_range(detail)
        front_z.resize(128);front_z.fill(-INF)
        for v in vertices:
            var row=clampi(roundi((1.0-(v.y-bounds.position.y)/bounds.size.y)*127),0,127)
            front_z[row]=maxf(front_z[row],v.z)
        # Some lattice rows have no triangles. Interpolate nearby measured
        # head rows, avoiding discontinuities that would cause spikes.
        for i in range(128):
            if is_finite(front_z[i]):continue
            for d in range(1,5):
                var a=maxi(0,i-d);var b=mini(127,i+d)
                if is_finite(front_z[a]) and is_finite(front_z[b]):
                    front_z[i]=lerpf(front_z[a],front_z[b],float(i-a)/maxi(1,b-a));break
    var target: AABB=bind.bounds
    var scale=target.size.y/bounds.size.y
    var offset=Vector3(-bounds.get_center().x*scale,-bounds.position.y*scale+target.position.y,target.get_center().z-bounds.get_center().z*scale)
    var bones=PackedInt32Array();bones.resize(vertices.size()*4)
    var weights=PackedFloat32Array();weights.resize(vertices.size()*4)
    var morph_ids=PackedInt32Array();morph_ids.resize(vertices.size());morph_ids.fill(-1)
    var cache={}
    var far=0
    for i in range(vertices.size()):
        var p=vertices[i]
        if detail_ok:p=_refine_face(p,bounds,front,detail,depth_range,front_z)
        p=p*scale+offset
        vertices[i]=p
        if not cache.has(p):
            var transfer=_closest(p,bind)
            if transfer.is_empty():return {"error":"The silhouette contains geometry too far from a compatible skeletal pose."}
            if transfer.distance>.20:far+=1
            transfer.morph=_face_sample(p,bind)
            cache[p]=transfer
        var assigned: Dictionary=cache[p]
        for j in range(4):
            bones[i*4+j]=assigned.bones[j];weights[i*4+j]=assigned.weights[j]
        morph_ids[i]=assigned.morph
    if far>cache.size()*.025:return {"error":"The photographed limbs do not match a usable neutral A-pose."}
    arrays[Mesh.ARRAY_VERTEX]=vertices
    arrays[Mesh.ARRAY_BONES]=bones
    arrays[Mesh.ARRAY_WEIGHTS]=weights
    # Recompute shared normals after face relief (not shading the old
    # silhouette normals on displaced vertices). The same world point is
    # smoothed across its UV seams.
    var indices: PackedInt32Array=arrays[Mesh.ARRAY_INDEX]
    var normals=PackedVector3Array();normals.resize(vertices.size())
    var summed={}
    for i in range(0,indices.size(),3):
        var a=vertices[indices[i]];var b=vertices[indices[i+1]];var c=vertices[indices[i+2]]
        var n=(c-a).cross(b-a)
        for v in [a,b,c]:summed[v]=summed.get(v,Vector3.ZERO)+n
    for i in range(vertices.size()):
        var n: Vector3=summed.get(vertices[i],Vector3.UP)
        normals[i]=n.normalized() if n.length_squared()>1e-14 else Vector3.UP
    arrays[Mesh.ARRAY_NORMAL]=normals
    var result=ArrayMesh.new()
    result.blend_shape_mode=Mesh.BLEND_SHAPE_MODE_NORMALIZED
    var shapes=[]
    for j in range(CHANNELS.size()):
        var data=[];data.resize(Mesh.ARRAY_MAX)
        var pose=vertices.duplicate()
        var deltas: PackedVector3Array=bind.face_deltas[j]
        for i in range(pose.size()):
            if morph_ids[i]>=0 and morph_ids[i]<deltas.size():pose[i]+=deltas[morph_ids[i]]
        data[Mesh.ARRAY_VERTEX]=pose
        data[Mesh.ARRAY_NORMAL]=normals
        result.add_blend_shape(CHANNELS[j])
        shapes.append(data)
    result.add_surface_from_arrays(Mesh.PRIMITIVE_TRIANGLES,arrays,shapes)
    if result.get_surface_count()!=1:return {"error":"The reconstructed skin could not be bound."}
    result.surface_set_material(0,volume.surface_get_material(0))
    result.resource_name=MESH_NAME
    return {"mesh":result,"face_depth":detail_ok and depth_range.y-depth_range.x>=.035}

# Portable asset contains the actual skinned surface, texture, named
# skeleton, rest transforms and expression channels, not just references.
static func save_glb(mesh: ArrayMesh,bind: Dictionary,path: String) -> bool:
    if mesh==null or bind.is_empty():return false
    var root=Node3D.new();root.name="ReconstructedCharacter"
    var rig=Skeleton3D.new();rig.name="PhotoRig"
    root.add_child(rig);rig.owner=root
    for name in bind.names:rig.add_bone(name)
    for i in range(bind.names.size()):
        rig.set_bone_parent(i,bind.parents[i]);rig.set_bone_rest(i,bind.rests[i])
    rig.reset_bone_poses()
    var part=MeshInstance3D.new();part.name=MESH_NAME;part.mesh=mesh
    root.add_child(part);part.owner=root
    part.skin=rig.create_skin_from_rest_transforms()
    part.skeleton=part.get_path_to(rig)
    var document=GLTFDocument.new();var state=GLTFState.new()
    var ok=document.append_from_scene(root,state)==OK and document.write_to_filesystem(state,path)==OK
    root.free()
    return ok and FileAccess.file_exists(path)

# Load only the expected self-contained skinned surface. Bind to the
# target actor's existing named skeleton, so existing shot poses, locks
# and pins remain authoritative and no duplicate skeleton enters a scene.
static func read_glb(path: String,rig: Skeleton3D) -> Dictionary:
    if rig==null or not FileAccess.file_exists(path):return {}
    var f=FileAccess.open(path,FileAccess.READ)
    if f==null or f.get_length()<20 or f.get_length()>MAX_FILE_BYTES or f.get_32()!=0x46546c67:return {}
    f.close()
    var document=GLTFDocument.new();var state=GLTFState.new()
    if document.append_from_file(ProjectSettings.globalize_path(path),state)!=OK:return {}
    var root=document.generate_scene(state)
    if root==null:return {}
    var result={}
    var part=root.find_child(MESH_NAME,true,false) as MeshInstance3D
    var imported=_rig(root)
    if part!=null and part.mesh is ArrayMesh and part.skin!=null and imported!=null and imported.get_bone_count()==rig.get_bone_count() and part.mesh.get_surface_count()==1:
        var matches=true
        # GLTF importer may reorder joint indices. Resolve each imported
        # bind by name and verify its actual rest transform.
        var mapped=Skin.new()
        mapped.set_bind_count(part.skin.get_bind_count())
        for i in range(part.skin.get_bind_count()):
            var bone=_bind_bone(part.skin,i,imported)
            var target=-1 if bone<0 else rig.find_bone(imported.get_bone_name(bone))
            if target<0 or not imported.get_bone_global_rest(bone).is_equal_approx(rig.get_bone_global_rest(target)):
                matches=false;break
            mapped.set_bind_bone(i,target)
            mapped.set_bind_pose(i,part.skin.get_bind_pose(i))
        var data=part.mesh.surface_get_arrays(0)
        var verts: PackedVector3Array=data[Mesh.ARRAY_VERTEX]
        if verts.size()<1000 or verts.size()>MAX_VERTICES or data[Mesh.ARRAY_BONES]==null or data[Mesh.ARRAY_WEIGHTS]==null:matches=false
        elif matches:
            var joints: PackedInt32Array=data[Mesh.ARRAY_BONES]
            var weights: PackedFloat32Array=data[Mesh.ARRAY_WEIGHTS]
            if joints.size()!=verts.size()*4 or weights.size()!=joints.size():matches=false
            else:
                for i in range(verts.size()):
                    var weight=0.0
                    if not verts[i].is_finite():matches=false;break
                    for j in range(4):
                        var k=i*4+j
                        if joints[k]<0 or joints[k]>=mapped.get_bind_count() or not is_finite(weights[k]) or weights[k]<0:
                            matches=false;break
                        weight+=weights[k]
                    if absf(weight-1.0)>.005:matches=false
                    if not matches:break
        if matches and part.mesh.get_blend_shape_count()==CHANNELS.size() and part.mesh.surface_get_material(0) is StandardMaterial3D and part.mesh.surface_get_material(0).albedo_texture!=null:
            result={"mesh":part.mesh,"skin":mapped}
    root.free()
    return result

static func remove(root: Node3D) -> void:
    var part=root.find_child(MESH_NAME,true,false) as MeshInstance3D
    if part!=null:
        part.get_parent().remove_child(part)
        part.queue_free()
        for old in root.find_children("*","MeshInstance3D",true,false):
            if old.has_meta("photo_volume_previous_visible"):
                old.visible=old.get_meta("photo_volume_previous_visible")
                old.remove_meta("photo_volume_previous_visible")

static func install(root: Node3D,data: Dictionary) -> bool:
    var rig=_rig(root)
    if rig==null or data.is_empty():return false
    remove(root)
    # Attach in skeleton space; no template surface remains visible.
    var part=MeshInstance3D.new();part.name=MESH_NAME
    part.mesh=data.mesh;part.skin=data.skin
    rig.add_child(part);part.skeleton=part.get_path_to(rig)
    for old in root.find_children("*","MeshInstance3D",true,false):
        if old!=part and old.skin!=null:
            old.set_meta("photo_volume_previous_visible",old.visible)
            old.visible=false
    return true
