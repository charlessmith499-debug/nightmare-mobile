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

static func project(root: Node3D,points: Array,photo: Texture2D) -> bool:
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
    var uv=PackedVector2Array()
    var mask=PackedColorArray()
    for vertex in vertices:
        var rel=vertex-center
        var x=rel.x/width
        var y=-rel.y/height
        uv.append(mid+(right-left)*x+(mouth-mid)*y)
        var fade=smoothstep(-0.7,-0.05,rel.z/width)*(1.0-smoothstep(0.9,1.3,absf(x)))
        fade*=smoothstep(-1.42,-0.9,y)*(1.0-smoothstep(1.3,1.72,y))
        mask.append(Color(fade,0,0))
    data[Mesh.ARRAY_TEX_UV]=uv
    data[Mesh.ARRAY_COLOR]=mask
    var registered=ArrayMesh.new()
    var shapes=original.surface_get_blend_shape_arrays(0)
    if shapes.size()!=original.get_blend_shape_count():return false
    for i in range(shapes.size()):registered.add_blend_shape(original.get_blend_shape_name(i))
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
    material.set_shader_parameter("slate",Color("#687D89"))
    _replace_mesh(head,registered)
    head.material_override=material
    head.material_overlay=null
    var hair=root.find_child("Hair",true,false) as MeshInstance3D
    if hair!=null:hair.visible=true
    return true

