extends RefCounted
## The native human parser supplies a 384x128 atlas (upper garment,
## lower garment, footwear). Transparent tiles mean not visible in the photo.
const TILE=128
const WIDTH=TILE*3
const NAMES={"Top_shirt":0,"Top_tee":0,"Trousers":1,"Shoes":2}

static func valid_atlas(image: Image) -> bool:
    return image!=null and not image.is_empty() and image.get_size()==Vector2i(WIDTH,TILE)

static func has_tile(image: Image,slot: int) -> bool:
    return valid_atlas(image) and image.get_pixel(slot*TILE+TILE/2,TILE/2).a>.5

static func _copy_projected(original: Mesh) -> ArrayMesh:
    var result=ArrayMesh.new()
    for i in range(original.get_blend_shape_count()):result.add_blend_shape(original.get_blend_shape_name(i))
    if original is ArrayMesh:result.blend_shape_mode=original.blend_shape_mode
    var bounds=original.get_aabb()
    var sx=maxf(bounds.size.x,.001);var sy=maxf(bounds.size.y,.001)
    for s in range(original.get_surface_count()):
        if original.surface_get_primitive_type(s)!=Mesh.PRIMITIVE_TRIANGLES:return null
        var data=original.surface_get_arrays(s)
        var vertices: PackedVector3Array=data[Mesh.ARRAY_VERTEX]
        var uv=PackedVector2Array()
        for v in vertices:
            uv.append(Vector2((v.x-bounds.position.x)/sx,1.0-(v.y-bounds.position.y)/sy))
        data[Mesh.ARRAY_TEX_UV]=uv
        var shapes=original.surface_get_blend_shape_arrays(s)
        var flags=original.surface_get_format(s)&Mesh.ARRAY_FLAG_USE_8_BONE_WEIGHTS
        result.add_surface_from_arrays(Mesh.PRIMITIVE_TRIANGLES,data,shapes,{},flags)
    return result

static func reset(root: Node3D) -> void:
    for part in root.find_children("*","MeshInstance3D",true,false):
        if part.has_meta("photo_original_mesh"):
            part.mesh=part.get_meta("photo_original_mesh")
            part.remove_meta("photo_original_mesh")
            part.material_override=part.get_meta("photo_original_material",null)
            part.material_overlay=part.get_meta("photo_original_overlay",null)
            part.remove_meta("photo_original_material");part.remove_meta("photo_original_overlay")

static func apply(root: Node3D,image: Image,wardrobe: Dictionary) -> bool:
    reset(root)
    if not valid_atlas(image):return false
    var changed=false
    for part in root.find_children("*","MeshInstance3D",true,false):
        var name=String(part.name)
        if not NAMES.has(name) or not part.visible or part.skin==null or part.mesh==null:continue
        var slot: int=NAMES[name]
        var field=["top","bottom","footwear"][slot]
        # An explicit per-shot wardrobe instruction takes priority over the
        # photo's default appearance for that slot.
        if not String(wardrobe.get(field,"")).strip_edges().is_empty() or not has_tile(image,slot):continue
        var projected=_copy_projected(part.mesh)
        if projected==null:continue
        var patch=image.get_region(Rect2i(slot*TILE,0,TILE,TILE))
        var mat=StandardMaterial3D.new()
        mat.albedo_texture=ImageTexture.create_from_image(patch)
        mat.roughness=.86
        part.set_meta("photo_original_mesh",part.mesh)
        part.set_meta("photo_original_material",part.material_override)
        part.set_meta("photo_original_overlay",part.material_overlay)
        part.mesh=projected
        part.material_override=mat
        part.material_overlay=null
        changed=true
    return changed
