extends RefCounted

# Three normalized photo points: screen-left eye, screen-right eye, mouth.
# The corresponding rest-space basis comes from each model's own facial rig.
static func valid(points: Variant) -> bool:
    if not points is Array or points.size()!=6:return false
    for n in points:
        if not (n is int or n is float) or not is_finite(float(n)) or n<0 or n>1:return false
    var across=Vector2(points[2]-points[0],points[3]-points[1])
    var down=Vector2(points[4]-points[0],points[5]-points[1])
    return across.x>=0.025 and across.cross(down)>0.0006 and down.y>0

static func _anchor(rig: Skeleton3D,suffix: String) -> Vector3:
    for i in range(rig.get_bone_count()):
        if rig.get_bone_name(i).ends_with(suffix):return rig.get_bone_global_rest(i).origin
    return Vector3.INF

static func _replace_mesh(head: MeshInstance3D, target: Mesh) -> void:
    var values=[]
    for i in range(head.get_blend_shape_count()):values.append(head.get_blend_shape_value(i))
    head.mesh=target
    for i in range(values.size()):head.set_blend_shape_value(i,values[i])

# Sample small cheek patches within the registered facial triangle. The
# unobserved face and neck blend into measured photographic skin rather
# than the original slate mannequin. A parsed skin swatch can refine it.
static func cheek_color(photo: Texture2D,points: Array) -> Color:
    if photo==null or not valid(points):return Color("#687D89")
    var image=photo.get_image()
    if image==null or image.is_empty():return Color("#687D89")
    var a=Vector2(points[0],points[1])
    var b=Vector2(points[2],points[3])
    var mouth=Vector2(points[4],points[5])
    var axis=b-a
    var down=mouth-(a+b)*.5
    var sum=Vector3.ZERO
    var n=0
    for side in [-1.0,1.0]:
        var center=(a+b)*.5+axis*side*.38+down*.53
        for j in range(-2,3):
            for i in range(-2,3):
                var p=center+axis*float(i)*.018+down*float(j)*.018
                if not Rect2(0,0,1,1).has_point(p):continue
                var c=image.get_pixel(clampi(int(p.x*image.get_width()),0,image.get_width()-1),clampi(int(p.y*image.get_height()),0,image.get_height()-1))
                if c.a<.5:continue
                sum+=Vector3(c.r,c.g,c.b);n+=1
    if n==0:return Color("#687D89")
    sum/=float(n)
    return Color(sum.x,sum.y,sum.z)

static func _band_width(vertices: PackedVector3Array,center: Vector3,width: float,height: float,band: float) -> float:
    var left=INF
    var right=-INF
    for vertex in vertices:
        var rel=vertex-center
        if absf(-rel.y/height-band)>.24 or rel.z/width<-.40 or absf(rel.x/width)>1.8:continue
        left=minf(left,rel.x)
        right=maxf(right,rel.x)
    return (right-left)/width if right>left else 0.0

# Bounded contour fit: displace the outer cheek/jaw vertices from measured
# proportions, preserve the eye/mouth anchors and all bone weights. A side
# measurement adjusts facial depth modestly. This is rig adaptation, not
# calibrated multi-view scanning or an invented back-of-head reconstruction.
static func _contour_offsets(vertices: PackedVector3Array,center: Vector3,width: float,height: float,fit: Dictionary) -> PackedVector3Array:
    var offsets=PackedVector3Array()
    offsets.resize(vertices.size())
    if fit.is_empty():return offsets
    var cheek=_band_width(vertices,center,width,height,.45)
    var jaw=_band_width(vertices,center,width,height,1.12)
    var cheek_scale=1.0
    var jaw_scale=1.0
    var depth_scale=1.0
    if cheek>1.0 and jaw>.6 and fit.has("cheek") and fit.has("jaw"):
        cheek_scale=clampf(float(fit.cheek)/cheek,.88,1.12)
        jaw_scale=clampf(float(fit.cheek)*float(fit.jaw)/jaw,.88,1.12)
    if fit.has("profile"):depth_scale=clampf(float(fit.profile)/.60,.92,1.08)
    for i in range(vertices.size()):
        var rel=vertices[i]-center
        var x=rel.x/width
        var y=-rel.y/height
        var z=rel.z/width
        var boundary=smoothstep(.52,.94,absf(x))
        var face_region=smoothstep(-.35,.1,y)*(1.0-smoothstep(1.38,1.8,y))*smoothstep(-.52,-.14,z)
        var scale=lerpf(cheek_scale,jaw_scale,smoothstep(.60,1.16,y))
        # Low deformation near articulated eyes, lips and neck. Only the
        # outer face is adjusted; hidden skull, mouth and rig are retained.
        offsets[i]=Vector3(rel.x*(scale-1.0)*boundary*face_region,0.0,maxf(rel.z,0.0)*(depth_scale-1.0)*face_region*boundary)
    return offsets

static func project(root: Node3D,points: Array,photo: Texture2D,fit: Dictionary={}) -> bool:
    var head=root.find_child("Body",true,false) as MeshInstance3D
    if head==null or head.skin==null:return false
    if points.is_empty():
        if head.has_meta("neutral_mesh"):
            _replace_mesh(head,head.get_meta("neutral_mesh"))
            head.material_override=head.get_meta("neutral_material")
            head.material_overlay=head.get_meta("neutral_wire")
        var anatomy=root.find_child("AnatomyBody",true,false) as MeshInstance3D
        var hair=root.find_child("Hair",true,false) as MeshInstance3D
        if hair!=null:hair.visible=anatomy==null or not anatomy.visible
        return true
    if photo==null or not valid(points):return false
    var rig=head.get_node_or_null(head.skeleton) as Skeleton3D
    if rig==null:return false
    var a=_anchor(rig,"RightEye")
    var b=_anchor(rig,"LeftEye")
    var c=(_anchor(rig,"MUpperLip")+_anchor(rig,"MBottomLip"))*0.5
    if not a.is_finite() or not b.is_finite() or not c.is_finite():return false
    var center=(a+b)*0.5
    var width=b.x-a.x
    var height=center.y-c.y
    if width<=0 or height<=0:return false
    var left=Vector2(points[0],points[1])
    var right=Vector2(points[2],points[3])
    var mouth=Vector2(points[4],points[5])
    var mid=(left+right)*0.5
    if not head.has_meta("neutral_mesh"):
        head.set_meta("neutral_mesh",head.mesh)
        head.set_meta("neutral_material",head.material_override)
        head.set_meta("neutral_wire",head.material_overlay)
    var original: Mesh=head.get_meta("neutral_mesh")
    if original.get_surface_count()!=1:return false
    # Preserve the imported skin indices, weights and triangles. Bake UVs in
    # bind space so jaw, expression and head movement deform the photo with it.
    var data=original.surface_get_arrays(0)
    var vertices: PackedVector3Array=data[Mesh.ARRAY_VERTEX]
    var offsets=_contour_offsets(vertices,center,width,height,fit)
    var fitted=vertices.duplicate()
    var uv=PackedVector2Array()
    var mask=PackedColorArray()
    for i in range(vertices.size()):
        fitted[i]+=offsets[i]
        var rel=fitted[i]-center
        var x=rel.x/width
        var y=-rel.y/height
        uv.append(mid+(right-left)*x+(mouth-mid)*y)
        var fade=smoothstep(-0.7,-0.05,rel.z/width)*(1.0-smoothstep(0.9,1.3,absf(x)))
        fade*=smoothstep(-1.42,-0.9,y)*(1.0-smoothstep(1.3,1.72,y))
        mask.append(Color(fade,0,0))
    data[Mesh.ARRAY_VERTEX]=fitted
    data[Mesh.ARRAY_TEX_UV]=uv
    data[Mesh.ARRAY_COLOR]=mask
    var registered=ArrayMesh.new()
    var shapes=original.surface_get_blend_shape_arrays(0)
    if shapes.size()!=original.get_blend_shape_count():return false
    for i in range(shapes.size()):
        registered.add_blend_shape(original.get_blend_shape_name(i))
        # Imported normalized blend shapes store absolute vertex positions.
        # Move their bases with the fitted contour so expressions keep their
        # original deltas. Relative morph deltas require no translation.
        if original.blend_shape_mode==Mesh.BLEND_SHAPE_MODE_NORMALIZED and not fit.is_empty():
            var morph: PackedVector3Array=shapes[i][Mesh.ARRAY_VERTEX]
            if morph.size()!=offsets.size():return false
            for j in range(morph.size()):morph[j]+=offsets[j]
            shapes[i][Mesh.ARRAY_VERTEX]=morph
    registered.blend_shape_mode=original.blend_shape_mode
    var flags=original.surface_get_format(0) & Mesh.ARRAY_FLAG_USE_8_BONE_WEIGHTS
    registered.add_surface_from_arrays(Mesh.PRIMITIVE_TRIANGLES,data,shapes,{},flags)
    if registered.get_surface_count()!=1:return false
    var shader=Shader.new()
    shader.code="""shader_type spatial;
uniform sampler2D portrait : source_color, repeat_disable;
uniform vec3 slate : source_color;
void fragment() {
    vec2 edge=min(UV, vec2(1.0)-UV);
    float weight=COLOR.r*smoothstep(0.0, 0.025, min(edge.x,edge.y));
    ALBEDO=mix(slate,texture(portrait,UV).rgb,weight);
    ROUGHNESS=0.82;
}"""
    var material=ShaderMaterial.new()
    material.shader=shader
    material.set_shader_parameter("portrait",photo)
    material.set_shader_parameter("slate",cheek_color(photo,points))
    _replace_mesh(head,registered)
    head.material_override=material
    head.material_overlay=null
    var hair=root.find_child("Hair",true,false) as MeshInstance3D
    if hair!=null:hair.visible=true
    return true

