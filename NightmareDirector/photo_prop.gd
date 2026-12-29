extends RefCounted
## A photo is a textured, dimensioned proxy, not inferred hidden 3D geometry.
const PRESET="Photo prop"
const MIN_DIM=.02
const MAX_DIM=8.0

static func valid_spec(spec: Variant) -> bool:
    if not spec is Dictionary or spec.get("face") not in ["front","top"]:return false
    var dims=spec.get("dimensions")
    if not dims is Array or dims.size()!=3:return false
    for n in dims:
        if not (n is int or n is float) or not is_finite(float(n)) or float(n)<MIN_DIM or float(n)>MAX_DIM:return false
    return true

static func valid_row(row: Dictionary) -> bool:
    if row.get("preset")!=PRESET:return not row.has("photo_prop")
    var asset=row.get("asset")
    return row.get("kind")=="prop" and asset is String and asset.get_extension().to_lower()=="png" and valid_spec(row.get("photo_prop"))

static func load_image(path: String) -> Image:
    if path.get_extension().to_lower()!="png":return null
    var file=FileAccess.open(path,FileAccess.READ)
    if file==null or file.get_length()<24 or file.get_length()>33554432:return null
    if file.get_buffer(8)!=PackedByteArray([137,80,78,71,13,10,26,10]):return null
    # Check IHDR dimensions before decoding a restored asset.
    file.big_endian=true
    if file.get_32()!=13 or file.get_buffer(4)!=PackedByteArray([73,72,68,82]):return null
    var w=file.get_32()
    var h=file.get_32()
    file.close()
    if w<1 or h<1 or w>2048 or h>2048:return null
    var img=Image.load_from_file(path)
    if img==null or img.is_empty() or img.get_size()!=Vector2i(w,h):return null
    return img

static func default_spec(image: Image) -> Dictionary:
    var factor=.8/float(maxi(image.get_width(),image.get_height()))
    return {"face":"front","dimensions":[maxf(.03,image.get_width()*factor),maxf(.03,image.get_height()*factor),.035]}

static func dimensions(spec: Dictionary) -> Vector3:
    var d=spec.dimensions
    return Vector3(d[0],d[1],d[2])

static func geometry(image: Image,spec: Dictionary) -> Node3D:
    if image==null or image.is_empty() or not valid_spec(spec):return null
    var size=dimensions(spec)
    var root=Node3D.new()
    root.name="PhotoGeometry"
    var photo=StandardMaterial3D.new()
    photo.albedo_texture=ImageTexture.create_from_image(image)
    photo.shading_mode=BaseMaterial3D.SHADING_MODE_UNSHADED
    photo.transparency=BaseMaterial3D.TRANSPARENCY_ALPHA_SCISSOR
    photo.alpha_scissor_threshold=.1
    var side=StandardMaterial3D.new()
    side.albedo_color=Color("#687d89")
    var front=spec.face=="front"
    _face(root,"PhotoFront",Vector2(size.x,size.y),Vector3(0,size.y/2,size.z/2),Vector3.ZERO,photo if front else side)
    _face(root,"PhotoBack",Vector2(size.x,size.y),Vector3(0,size.y/2,-size.z/2),Vector3(0,PI,0),photo if front else side)
    _face(root,"RightSide",Vector2(size.z,size.y),Vector3(size.x/2,size.y/2,0),Vector3(0,PI/2,0),side)
    _face(root,"LeftSide",Vector2(size.z,size.y),Vector3(-size.x/2,size.y/2,0),Vector3(0,-PI/2,0),side)
    _face(root,"PhotoTop",Vector2(size.x,size.z),Vector3(0,size.y,0),Vector3(-PI/2,0,0),side if front else photo)
    _face(root,"Bottom",Vector2(size.x,size.z),Vector3.ZERO,Vector3(PI/2,0,0),side)
    return root

static func _face(root: Node3D,label: String,size: Vector2,pos: Vector3,angles: Vector3,mat: Material) -> void:
    var mesh=QuadMesh.new()
    mesh.size=size
    var instance=MeshInstance3D.new()
    instance.name=label
    instance.mesh=mesh
    instance.material_override=mat
    instance.position=pos
    instance.rotation=angles
    root.add_child(instance)
