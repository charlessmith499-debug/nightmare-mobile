extends RefCounted
## A real independently skinned anatomical body and selected original quad
## edge loops. Garment meshes and the existing facial rig remain available.
const SLATE=Color("#687D89")
const WIRE=Color("#99AFBB")
const SOURCES={
    "slim_man":preload("res://assets/anatomy/slim_man.gd"),
    "slim_woman":preload("res://assets/anatomy/slim_woman.gd"),
    "muscular_man":preload("res://assets/anatomy/muscular_man.gd"),
}
static var cached: Dictionary={}

static func body_material() -> StandardMaterial3D:
    var mat=StandardMaterial3D.new()
    mat.albedo_color=SLATE
    mat.roughness=.74
    mat.metallic=0.0
    mat.metallic_specular=.24
    return mat

static func head_wire() -> ShaderMaterial:
    # The face keeps the production facial deformers and import topology.
    # A low-opacity overlay avoids obscuring facial contours at normal zoom.
    var shader=Shader.new()
    shader.code="shader_type spatial; render_mode wireframe, unshaded, cull_back, depth_draw_never; void fragment() { ALBEDO=vec3(0.749, 0.843, 0.898); ALPHA=0.15; }"
    var mat=ShaderMaterial.new()
    mat.shader=shader
    return mat

static func _line_material() -> StandardMaterial3D:
    var mat=StandardMaterial3D.new()
    mat.albedo_color=WIRE
    mat.roughness=.9
    mat.shading_mode=BaseMaterial3D.SHADING_MODE_UNSHADED
    return mat

static func _decode(preset: String,rig: Skeleton3D) -> ArrayMesh:
    if not SOURCES.has(preset):return null
    var src=SOURCES[preset]
    var bindmap=PackedInt32Array()
    var sig=preset
    for suffix in src.BONES:
        var index=rig.find_bone("mixamorig_"+suffix)
        if index<0:return null
        bindmap.append(index)
        sig+=":"+str(index)
    if cached.has(sig):return cached[sig]
    var bytes=Marshalls.base64_to_raw(src.DATA).decompress(src.SIZE,FileAccess.COMPRESSION_DEFLATE)
    if bytes.size()!=src.SIZE or bytes.size()<12:return null
    var nv=bytes.decode_u32(0)
    var nt=bytes.decode_u32(4)
    var ne=bytes.decode_u32(8)
    if nv<1000 or nv>65535 or nt%3!=0 or ne%2!=0 or 12+nv*17+(nt+ne)*2!=bytes.size():return null
    var positions=PackedVector3Array()
    var normals=PackedVector3Array()
    var bones=PackedInt32Array()
    var weights=PackedFloat32Array()
    var off=12
    for i in range(nv):
        positions.append(Vector3(bytes.decode_s16(off),bytes.decode_s16(off+2),bytes.decode_s16(off+4))*.0001)
        var normal=Vector3(bytes.decode_s8(off+6),bytes.decode_s8(off+7),bytes.decode_s8(off+8)).normalized()
        normals.append(normal)
        var total=0
        for j in range(4):
            var slot=bytes[off+9+j]
            var strength=bytes[off+13+j]
            if slot>=bindmap.size():return null
            bones.append(bindmap[slot])
            weights.append(float(strength)/255.0)
            total+=strength
        if total!=255:return null
        off+=17
    var tris=PackedInt32Array()
    var lines=PackedInt32Array()
    for i in range(nt+ne):
        var index=bytes.decode_u16(off)
        off+=2
        if index>=nv:return null
        if i<nt:tris.append(index)
        else:lines.append(index)
    var arrays=[]
    arrays.resize(Mesh.ARRAY_MAX)
    arrays[Mesh.ARRAY_VERTEX]=positions
    arrays[Mesh.ARRAY_NORMAL]=normals
    arrays[Mesh.ARRAY_BONES]=bones
    arrays[Mesh.ARRAY_WEIGHTS]=weights
    arrays[Mesh.ARRAY_INDEX]=tris
    var mesh=ArrayMesh.new()
    mesh.add_surface_from_arrays(Mesh.PRIMITIVE_TRIANGLES,arrays)
    mesh.surface_set_material(0,body_material())
    # These are genuine selected edges from the source quad surface, not
    # the triangulation. The slight normal offset prevents coplanar flicker.
    var wire_positions=positions.duplicate()
    for i in range(nv):wire_positions[i]+=normals[i]*.00065
    arrays[Mesh.ARRAY_VERTEX]=wire_positions
    arrays[Mesh.ARRAY_INDEX]=lines
    mesh.add_surface_from_arrays(Mesh.PRIMITIVE_LINES,arrays)
    mesh.surface_set_material(1,_line_material())
    mesh.resource_name="Director anatomy • "+preset
    cached[sig]=mesh
    return mesh

static func install(actor: Node3D,preset: String) -> bool:
    var rigs=actor.find_children("*","Skeleton3D",true,false)
    var head=actor.find_child("Body",true,false) as MeshInstance3D
    if rigs.is_empty() or head==null or head.skin==null:return false
    var rig=rigs[0] as Skeleton3D
    var mesh=_decode(preset,rig)
    if mesh==null:return false
    var surface=MeshInstance3D.new()
    surface.name="AnatomyBody"
    surface.mesh=mesh
    # Mesh coordinates are in the exact existing skeleton's rest space.
    # Godot's generated inverse rest binds preserve all existing joint names,
    # animations, pose locks, facial controls and saved bone transforms.
    rig.add_child(surface)
    surface.skeleton=surface.get_path_to(rig)
    surface.skin=rig.create_skin_from_rest_transforms()
    surface.cast_shadow=GeometryInstance3D.SHADOW_CASTING_SETTING_ON
    surface.custom_aabb=AABB(Vector3(-1.45,-.75,-1.45),Vector3(2.9,3.3,2.9))
    surface.set_meta("anatomy_preset",preset)
    return true
