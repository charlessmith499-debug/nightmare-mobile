extends RefCounted
## V1: 384x128 garment atlas. V2: measured directional observations
## (front, actor-left, actor-right, back), 384px tiles for garments and
## measured skin/hair swatches, plus garment-cut metadata.
const TILE=128
const WIDTH=TILE*3
const DETAIL=384
const COLUMNS=6
const ROWS=4
const NAMES={"Top_shirt":0,"Top_tee":0,"Trousers":1,"Shoes":2}

static func detailed(image: Image) -> bool:
    return image!=null and not image.is_empty() and image.get_size()==Vector2i(COLUMNS*DETAIL,ROWS*DETAIL)

static func valid_atlas(image: Image) -> bool:
    return detailed(image) or (image!=null and not image.is_empty() and image.get_size()==Vector2i(WIDTH,TILE))

static func has_tile(image: Image,slot: int,row: int=0) -> bool:
    if not valid_atlas(image):return false
    if detailed(image):
        if row<0 or row>=ROWS or slot<0 or slot>=5:return false
        if slot==4 and hair_masked(image,row):return true
        return image.get_pixel(slot*DETAIL+DETAIL/2,row*DETAIL+DETAIL/2).a>.5
    return row==0 and slot>=0 and slot<3 and image.get_pixel(slot*TILE+TILE/2,TILE/2).a>.5

static func hair_masked(image: Image,row: int) -> bool:
    return detailed(image) and row>=0 and row<ROWS and image.get_pixel(5*DETAIL+8,row*DETAIL).a>.5

static func has_slot(image: Image,slot: int) -> bool:
    for row in range(ROWS):
        if has_tile(image,slot,row):return true
    return false

static func has_body_skin(image: Image) -> bool:
    if not detailed(image):return false
    # V2 atlases written before the observation flag retain their existing
    # behaviour; a face-only swatch must not tint unseen body regions.
    for row in range(ROWS):
        if has_tile(image,3,row) and image.get_pixel(5*DETAIL+5,row*DETAIL).a>.5:return true
    return false

static func garment_cut(image: Image) -> String:
    if not detailed(image):return "shirt" if has_slot(image,0) else ""
    if not has_slot(image,0):return ""
    return "tee" if image.get_pixel(5*DETAIL,0).r>.8 else "shirt"

static func face_fit(image: Image) -> Dictionary:
    if not detailed(image):return {}
    var fit={}
    var front=image.get_pixel(5*DETAIL+1,0)
    if front.a>.5 and front.r*3.0>=1.35 and front.r*3.0<=2.7:
        fit.cheek=front.r*3.0
        fit.jaw=front.g*1.5
    var side=image.get_pixel(5*DETAIL+2,0)
    if side.a>.5 and side.r>=.28 and side.r<=.95:fit.profile=side.r
    return fit

static func measured_color(image: Image,slot: int,fallback: Color) -> Color:
    if not detailed(image):return fallback
    # Prefer the front observation, particularly the face close-up swatch.
    for row in range(ROWS):
        if has_tile(image,slot,row):
            var patch=image.get_region(Rect2i(slot*DETAIL,row*DETAIL,DETAIL,DETAIL))
            if slot==4 and hair_masked(image,row):
                var sum=Vector3.ZERO
                var count=0
                for y in range(0,DETAIL,8):
                    for x in range(0,DETAIL,8):
                        var pixel=patch.get_pixel(x,y)
                        if pixel.a>.5:
                            sum+=Vector3(pixel.r,pixel.g,pixel.b)
                            count+=1
                if count>0:
                    sum/=count
                    return Color(sum.x,sum.y,sum.z)
            patch.resize(1,1,Image.INTERPOLATE_LANCZOS)
            var c=patch.get_pixel(0,0)
            return Color(c.r,c.g,c.b)
    return fallback

static func _torso_fit(image: Image) -> Dictionary:
    if not detailed(image):return {}
    var fit={}
    var front=image.get_pixel(5*DETAIL+3,0)
    if front.a>.5 and front.r*1.5>=.25:fit.width=front.r*1.5
    var side=[]
    for row in [1,2]:
        var sample=image.get_pixel(5*DETAIL+3,row*DETAIL)
        if sample.a>.5 and sample.r*1.5>=.25:side.append(sample.r*1.5)
    if not side.is_empty():
        var total=0.0
        for value in side:total+=value
        fit.depth=total/side.size()
    return fit

static func _hair_fit(image: Image,part: MeshInstance3D) -> Dictionary:
    if not detailed(image):return {}
    # New atlases provide measured hair bounds and a real hair mask.
    # Scale the hair surface relative to the existing registered face.
    # Front sets width/height, supplied side profiles set depth.
    var head=part.get_parent().find_child("Body",true,false) as MeshInstance3D
    var front=image.get_pixel(5*DETAIL+6,0)
    if head!=null and front.a>.5 and hair_masked(image,0):
        var head_bounds: AABB=head.get_meta("neutral_mesh",head.mesh).get_aabb()
        var bounds=part.mesh.get_aabb()
        var face_height=clampf(head_bounds.size.y*.66,.13,.25)
        var chin=head_bounds.position.y+head_bounds.size.y*.16
        var target_width=clampf(front.r*3*face_height,.055,.70)
        var target_height=clampf(front.g*4*face_height,.045,.90)
        var bottom=chin-(front.b*4-1)*face_height
        var center_x=head_bounds.get_center().x+(image.get_pixel(5*DETAIL+7,0).r*4-2)*face_height
        var profiles=[]
        for row in [1,2]:
            var side=image.get_pixel(5*DETAIL+6,row*DETAIL)
            if side.a>.5 and hair_masked(image,row):profiles.append(side.r*3*face_height)
        var depth=bounds.size.z
        if not profiles.is_empty():
            depth=0.0
            for value in profiles:depth+=value
            depth=clampf(depth/profiles.size(),.055,.65)
        var center_z=bounds.get_center().z
        return {"hair_bounds":AABB(Vector3(center_x-target_width*.5,bottom,center_z-depth*.5),Vector3(target_width,target_height,depth))}
    var lengths=[]
    # Prefer supplied profiles: a front photo alone can conceal a ponytail.
    for row in [1,2,0]:
        var observation=image.get_pixel(5*DETAIL+4,row*DETAIL)
        if observation.a>.5:lengths.append(observation.r*2.0)
    if lengths.is_empty():return {}
    var observed: float=lengths.max()
    if observed>.20:return {}
    var rig=part.get_node_or_null(part.skeleton) as Skeleton3D
    if rig==null:return {}
    for i in range(rig.get_bone_count()):
        if rig.get_bone_name(i).ends_with("MBottomLip"):
            var lip=rig.get_bone_global_rest(i).origin
            return {"hair_chin":lip.y-.04}
    return {}

static func _shell_offsets(vertices: PackedVector3Array,bounds: AABB,fit: Dictionary) -> PackedVector3Array:
    var offsets=PackedVector3Array()
    offsets.resize(vertices.size())
    if fit.is_empty() or bounds.size.y<=.001:return offsets
    if fit.has("hair_bounds"):
        var target: AABB=fit.hair_bounds
        var safe=bounds.size.max(Vector3(.001,.001,.001))
        for i in range(vertices.size()):
            offsets[i]=target.position+(vertices[i]-bounds.position)/safe*target.size-vertices[i]
        return offsets
    if fit.has("hair_chin"):
        # Compress only hanging strands when measured photographs show
        # short hair. This keeps the original scalp and hair skinning.
        var chin: float=fit.hair_chin
        for i in range(vertices.size()):
            var below=maxf(chin-vertices[i].y,0.0)
            offsets[i]=Vector3(0,below*.82,0)
        return offsets
    var center=bounds.get_center()
    var chest_x=0.0
    var chest_z=0.0
    for v in vertices:
        var y=(v.y-bounds.position.y)/bounds.size.y
        if y<.25 or y>.60 or absf(v.x-center.x)>bounds.size.x*.30:continue
        chest_x=maxf(chest_x,absf(v.x-center.x))
        chest_z=maxf(chest_z,absf(v.z-center.z))
    var width_scale=clampf(float(fit.width)*bounds.size.y/(2.0*chest_x),.90,1.10) if fit.has("width") and chest_x>.03 else 1.0
    var depth_scale=clampf(float(fit.depth)*bounds.size.y/(2.0*chest_z),.90,1.10) if fit.has("depth") and chest_z>.03 else 1.0
    for i in range(vertices.size()):
        var v=vertices[i]
        var y=(v.y-bounds.position.y)/bounds.size.y
        # Leave the shoulder and hem seams intact, and never move sleeve
        # joints. Only the torso shell follows reliable width/depth ratios.
        var weight=smoothstep(.10,.30,y)*(1.0-smoothstep(.60,.85,y))
        weight*=1.0-smoothstep(chest_x*.98,maxf(chest_x*1.4,.04),absf(v.x-center.x))
        offsets[i]=Vector3((v.x-center.x)*(width_scale-1.0)*weight,0,(v.z-center.z)*(depth_scale-1.0)*weight)
    return offsets

static func _copy_projected(original: Mesh,multi: bool=false,fit: Dictionary={}) -> ArrayMesh:
    var result=ArrayMesh.new()
    for i in range(original.get_blend_shape_count()):result.add_blend_shape(original.get_blend_shape_name(i))
    if original is ArrayMesh:result.blend_shape_mode=original.blend_shape_mode
    var bounds=original.get_aabb()
    var projection: AABB=fit.get("hair_bounds",bounds)
    var sx=maxf(projection.size.x,.001);var sy=maxf(projection.size.y,.001);var sz=maxf(projection.size.z,.001)
    for s in range(original.get_surface_count()):
        if original.surface_get_primitive_type(s)!=Mesh.PRIMITIVE_TRIANGLES:return null
        var data=original.surface_get_arrays(s)
        var vertices: PackedVector3Array=data[Mesh.ARRAY_VERTEX]
        var normals: PackedVector3Array=data[Mesh.ARRAY_NORMAL] if data[Mesh.ARRAY_NORMAL]!=null else PackedVector3Array()
        var offsets=_shell_offsets(vertices,bounds,fit)
        var fitted=vertices.duplicate()
        var uv=PackedVector2Array()
        var side=PackedVector2Array()
        var directions=PackedColorArray()
        for i in range(vertices.size()):
            fitted[i]+=offsets[i]
            var v=fitted[i]
            var y=1.0-(v.y-projection.position.y)/sy
            uv.append(Vector2((v.x-projection.position.x)/sx,y))
            if multi:
                # Bind-space weights and coordinates remain attached to the
                # garment under movement, rather than changing with camera.
                side.append(Vector2((v.z-projection.position.z)/sz,y))
                var n: Vector3=normals[i] if normals.size()==vertices.size() else (v-bounds.get_center()).normalized()
                var d=Vector4(maxf(n.z,0),maxf(n.x,0),maxf(-n.x,0),maxf(-n.z,0))
                var total=d.x+d.y+d.z+d.w
                if total<.001:d=Vector4(.25,.25,.25,.25)
                else:d/=total
                directions.append(Color(d.x,d.y,d.z,d.w))
        if fit.has("hair_bounds") and normals.size()==vertices.size():
            var ratio=projection.size/bounds.size.max(Vector3(.001,.001,.001))
            var fitted_normals=normals.duplicate()
            for i in range(normals.size()):fitted_normals[i]=(normals[i]/ratio).normalized()
            data[Mesh.ARRAY_NORMAL]=fitted_normals
        data[Mesh.ARRAY_VERTEX]=fitted
        data[Mesh.ARRAY_TEX_UV]=uv
        if multi:
            data[Mesh.ARRAY_TEX_UV2]=side
            data[Mesh.ARRAY_COLOR]=directions
        var shapes=original.surface_get_blend_shape_arrays(s)
        if not fit.is_empty() and original is ArrayMesh and original.blend_shape_mode==Mesh.BLEND_SHAPE_MODE_NORMALIZED:
            for shape in shapes:
                var morph: PackedVector3Array=shape[Mesh.ARRAY_VERTEX]
                if morph.size()!=offsets.size():return null
                for j in range(morph.size()):morph[j]+=offsets[j]
                shape[Mesh.ARRAY_VERTEX]=morph
        var flags=original.surface_get_format(s)&Mesh.ARRAY_FLAG_USE_8_BONE_WEIGHTS
        result.add_surface_from_arrays(Mesh.PRIMITIVE_TRIANGLES,data,shapes,{},flags)
    return result

static func _remember(part: MeshInstance3D) -> void:
    if part.has_meta("photo_original_mesh"):return
    part.set_meta("photo_original_mesh",part.mesh)
    part.set_meta("photo_original_material",part.material_override)
    part.set_meta("photo_original_overlay",part.material_overlay)

static func reset(root: Node3D) -> void:
    for part in root.find_children("*","MeshInstance3D",true,false):
        if part.has_meta("photo_original_mesh"):
            if part.mesh!=part.get_meta("photo_original_mesh"):part.mesh=part.get_meta("photo_original_mesh")
            part.remove_meta("photo_original_mesh")
            part.material_override=part.get_meta("photo_original_material",null)
            part.material_overlay=part.get_meta("photo_original_overlay",null)
            part.remove_meta("photo_original_material");part.remove_meta("photo_original_overlay")

static func _matte(color: Color) -> StandardMaterial3D:
    var mat=StandardMaterial3D.new()
    mat.albedo_color=color
    mat.roughness=.82
    return mat

static func _directional(image: Image,texture: Texture2D,slot: int) -> ShaderMaterial:
    var shader=Shader.new()
    shader.code="""shader_type spatial;
uniform sampler2D atlas : source_color, repeat_disable, filter_linear_mipmap;
uniform vec4 observed;
uniform vec4 masked;
uniform vec3 unknown_color : source_color;
uniform float column;
varying vec4 weights;
varying vec2 planar_front;
varying vec2 planar_side;
vec4 sample_view(vec2 uv, float row) {
    // Half-texel inset prevents sampling a neighbouring garment tile.
    vec2 q=clamp(uv,vec2(0.0014),vec2(0.9986));
    return texture(atlas,(vec2(column,row)+q)/vec2(6.0,4.0));
}
void vertex() {
    weights=COLOR;
    planar_front=UV;
    planar_side=UV2;
}
void fragment() {
    vec4 w=weights/max(dot(weights,vec4(1.0)),0.001);
    vec4 sf=sample_view(planar_front,0.0);
    vec4 sl=sample_view(vec2(1.0-planar_side.x,planar_side.y),1.0);
    vec4 sr=sample_view(planar_side,2.0);
    vec4 sb=sample_view(vec2(1.0-planar_front.x,planar_front.y),3.0);
    // Observed gaps in hair must not be filled with the default hairstyle.
    // Never carve an unobserved direction from a different camera.
    vec4 opacity=vec4(sf.a,sl.a,sr.a,sb.a);
    if(dot(w,masked*(vec4(1.0)-opacity))>0.52) discard;
    vec3 front=mix(unknown_color,sf.rgb,observed.x*mix(1.0,sf.a,masked.x));
    vec3 left=mix(unknown_color,sl.rgb,observed.y*mix(1.0,sl.a,masked.y));
    vec3 right=mix(unknown_color,sr.rgb,observed.z*mix(1.0,sr.a,masked.z));
    vec3 back=mix(unknown_color,sb.rgb,observed.w*mix(1.0,sb.a,masked.w));
    ALBEDO=w.x*front+w.y*left+w.z*right+w.w*back;
    ROUGHNESS=0.82;
}"""
    var mat=ShaderMaterial.new()
    mat.shader=shader
    mat.set_shader_parameter("atlas",texture)
    mat.set_shader_parameter("column",float(slot))
    mat.set_shader_parameter("observed",Vector4(float(has_tile(image,slot,0)),float(has_tile(image,slot,1)),float(has_tile(image,slot,2)),float(has_tile(image,slot,3))))
    mat.set_shader_parameter("masked",Vector4(float(slot==4 and hair_masked(image,0)),float(slot==4 and hair_masked(image,1)),float(slot==4 and hair_masked(image,2)),float(slot==4 and hair_masked(image,3))))
    mat.set_shader_parameter("unknown_color",measured_color(image,slot,Color("#687078")))
    return mat

static func apply(root: Node3D,image: Image,wardrobe: Dictionary) -> bool:
    reset(root)
    if not valid_atlas(image):return false
    var multi=detailed(image)
    var changed=false
    var texture: Texture2D
    if multi:
        var atlas=image.duplicate() as Image
        atlas.generate_mipmaps()
        texture=ImageTexture.create_from_image(atlas)
    for part in root.find_children("*","MeshInstance3D",true,false):
        var name=String(part.name)
        if not part.visible or part.skin==null or part.mesh==null:continue
        if multi:
            # Real measured skin/hair replace the slate tint. Do not tint
            # unobserved body regions merely because a close-up exists.
            if name=="Body" and has_slot(image,3):
                if part.material_override is ShaderMaterial and part.has_meta("neutral_mesh") and part.mesh!=part.get_meta("neutral_mesh"):
                    part.material_override.set_shader_parameter("slate",measured_color(image,3,Color("#687D89")))
                else:
                    _remember(part)
                    part.material_override=_matte(measured_color(image,3,Color("#687D89")))
                    part.material_overlay=null
                changed=true
                continue
            if name=="Hair" and has_slot(image,4):
                _remember(part)
                var hair_mesh=_copy_projected(part.mesh,true,_hair_fit(image,part))
                if hair_mesh!=null:
                    part.mesh=hair_mesh
                    part.material_override=_directional(image,texture,4)
                else:part.material_override=_matte(measured_color(image,4,Color("#687D89")))
                part.material_overlay=null
                changed=true
                continue
            if (name.begins_with("Skin_") or name=="AnatomyBody") and has_slot(image,3) and (has_body_skin(image) or has_slot(image,0) or has_slot(image,1) or has_slot(image,2)):
                _remember(part)
                part.material_override=_matte(measured_color(image,3,Color("#687D89")))
                part.material_overlay=null
                changed=true
                continue
        if not NAMES.has(name):continue
        var slot: int=NAMES[name]
        var field=["top","bottom","footwear"][slot]
        if not String(wardrobe.get(field,"")).strip_edges().is_empty():continue
        if not has_slot(image,slot):
            # No photograph of this garment: display neutral geometry, not
            # a guessed blue pair of trousers or random footwear.
            if multi:
                _remember(part)
                part.material_override=_matte(Color("#66686c"))
                part.material_overlay=null
            continue
        var fit=_torso_fit(image) if multi and slot==0 else {}
        var projected=_copy_projected(part.mesh,multi,fit)
        if projected==null:continue
        _remember(part)
        part.mesh=projected
        if multi:part.material_override=_directional(image,texture,slot)
        else:
            var patch=image.get_region(Rect2i(slot*TILE,0,TILE,TILE))
            var mat=StandardMaterial3D.new()
            mat.albedo_texture=ImageTexture.create_from_image(patch)
            mat.roughness=.86
            part.material_override=mat
        part.material_overlay=null
        changed=true
    return changed
