extends RefCounted
## Orthographic visual-hull reconstruction from assigned photographs.
## This carves one shared volume using ALL observed silhouettes. Unlike
## the single-image relief path, front/back/side geometry and textures
## come from their own views. Shape hidden in every view remains inferred.
const ROLES=["front","left","right","back"]
const GRID=56
const TILE=512
const PAD=2
# Consistent six-tetra decomposition of a cube. Shared lattice edges
# use the same interpolation order, yielding a watertight isosurface.
const CORNERS=[Vector3i(0,0,0),Vector3i(1,0,0),Vector3i(1,1,0),Vector3i(0,1,0),Vector3i(0,0,1),Vector3i(1,0,1),Vector3i(1,1,1),Vector3i(0,1,1)]
const TETS=[[0,5,1,6],[0,1,2,6],[0,2,3,6],[0,3,7,6],[0,7,4,6],[0,4,5,6]]

# Suppress disconnected segmentation specks before visual-hull carving.
# Preserve legitimate disconnected components above the area threshold and
# all enclosed negative-space holes (e.g. the opening of a handle).
static func _clean_silhouette(matte: Image) -> void:
    var width=matte.get_width()
    var height=matte.get_height()
    var visited={}
    var threshold=maxi(6,int(width*height*.0008))
    var directions=[Vector2i.LEFT,Vector2i.RIGHT,Vector2i.UP,Vector2i.DOWN]
    for y in range(height):
        for x in range(width):
            var start=Vector2i(x,y)
            if visited.has(start) or matte.get_pixel(x,y).r<.5:continue
            var component=[start]
            visited[start]=true
            var cursor=0
            while cursor<component.size():
                var cell: Vector2i=component[cursor]
                cursor+=1
                for direction in directions:
                    var next: Vector2i=cell+direction
                    if next.x<0 or next.y<0 or next.x>=width or next.y>=height or visited.has(next):continue
                    if matte.get_pixel(next.x,next.y).r<.5:continue
                    visited[next]=true
                    component.append(next)
            if component.size()<threshold:
                for cell in component:matte.set_pixel(cell.x,cell.y,Color.BLACK)

static func _prepare(photo: Image,mask: Image,tile_size: int=TILE) -> Dictionary:
    if photo==null or mask==null or photo.is_empty() or mask.is_empty():return {}
    var matte=mask.duplicate() as Image
    matte.resize(192,192,Image.INTERPOLATE_BILINEAR)
    _clean_silhouette(matte)
    var lo=Vector2i(192,192);var hi=Vector2i.ZERO;var count=0
    for y in range(192):
        for x in range(192):
            if matte.get_pixel(x,y).r<.5:continue
            lo=lo.min(Vector2i(x,y));hi=hi.max(Vector2i(x+1,y+1));count+=1
    # Ignore isolated segmentation specks before carving the shared volume.
    # Keep every substantial disconnected component (e.g. separate prongs)
    # rather than assuming the object has only one connected silhouette.
    var visited={}
    var minimum=maxi(6,roundi(count*.001))
    for y in range(192):
        for x in range(192):
            var seed=Vector2i(x,y)
            if visited.has(seed) or matte.get_pixel(x,y).r<.5:continue
            var component: Array[Vector2i]=[seed]
            visited[seed]=true
            var cursor=0
            while cursor<component.size():
                var p=component[cursor]
                cursor+=1
                for delta in [Vector2i.LEFT,Vector2i.RIGHT,Vector2i.UP,Vector2i.DOWN]:
                    var neighbour=p+delta
                    if neighbour.x<0 or neighbour.y<0 or neighbour.x>=192 or neighbour.y>=192 or visited.has(neighbour):continue
                    if matte.get_pixelv(neighbour).r<.5:continue
                    visited[neighbour]=true
                    component.append(neighbour)
            if component.size()<minimum:
                for pixel in component:matte.set_pixelv(pixel,Color.BLACK)
    lo=Vector2i(192,192);hi=Vector2i.ZERO;count=0
    for y in range(192):
        for x in range(192):
            if matte.get_pixel(x,y).r<.5:continue
            lo=lo.min(Vector2i(x,y));hi=hi.max(Vector2i(x+1,y+1));count+=1
    var span=hi-lo
    # Cropped subjects or near-empty/full masks aren't a reliable hull.
    if count<100 or span.x<8 or span.y<8 or count>192*192*.96:return {}
    if lo.x==0 or lo.y==0 or hi.x==192 or hi.y==192:return {}
    var normalized=Rect2(Vector2(lo)/192.0,Vector2(span)/192.0)
    var crop=matte.get_region(Rect2i(lo,span))
    crop.resize(128,128,Image.INTERPOLATE_BILINEAR)
    # Retain the source photo's actual aspect when aligning by height.
    var aspect=normalized.size.x/normalized.size.y*float(photo.get_width())/photo.get_height()
    if aspect<.05 or aspect>20:return {}
    var image_rect=Rect2i(Vector2i(normalized.position*Vector2(photo.get_size())),Vector2i(normalized.size*Vector2(photo.get_size())).max(Vector2i.ONE))
    var tile=photo.get_region(image_rect.intersection(Rect2i(Vector2i.ZERO,photo.get_size())))
    tile.convert(Image.FORMAT_RGBA8)
    tile.resize(tile_size,tile_size,Image.INTERPOLATE_LANCZOS)
    return {"mask":crop,"aspect":aspect,"tile":tile,"crop":normalized}

static func _uv(point: Vector3,role: String,width: float,height: float,depth: float) -> Vector2:
    var x=point.x/width+.5
    var y=1.0-point.y/height
    var z=point.z/depth+.5
    match role:
        "front":return Vector2(x,y)
        "back":return Vector2(1.0-x,y)
        "left":return Vector2(z,y)
        "right":return Vector2(1.0-z,y)
    return Vector2.ZERO

static func _sample(mask: Image,uv: Vector2) -> float:
    if uv.x<0 or uv.y<0 or uv.x>1 or uv.y>1:return 0.0
    var pixel=uv*127.0
    var x=mini(126,int(pixel.x));var y=mini(126,int(pixel.y))
    var fx=pixel.x-x;var fy=pixel.y-y
    return lerpf(lerpf(mask.get_pixel(x,y).r,mask.get_pixel(x+1,y).r,fx),
        lerpf(mask.get_pixel(x,y+1).r,mask.get_pixel(x+1,y+1).r,fx),fy)

static func _field(point: Vector3,views: Dictionary,width: float,height: float,depth: float) -> float:
    var alpha=1.0
    for role in views:
        alpha=minf(alpha,_sample(views[role].mask,_uv(point,role,width,height,depth)))
    # A nonzero tie break is essential when a sample lands exactly at .5.
    return alpha-.500031

static func _crossing(a: int,b: int,positions: PackedVector3Array,values: PackedFloat32Array) -> Vector3:
    var first=mini(a,b);var second=maxi(a,b)
    var t=values[first]/(values[first]-values[second])
    return positions[first].lerp(positions[second],t)

static func _normal(point: Vector3,views: Dictionary,width: float,height: float,depth: float,eps: float,fallback: Vector3) -> Vector3:
    var gradient=Vector3(
        _field(point+Vector3.RIGHT*eps,views,width,height,depth)-_field(point-Vector3.RIGHT*eps,views,width,height,depth),
        _field(point+Vector3.UP*eps,views,width,height,depth)-_field(point-Vector3.UP*eps,views,width,height,depth),
        _field(point+Vector3.BACK*eps,views,width,height,depth)-_field(point-Vector3.BACK*eps,views,width,height,depth))
    return -gradient.normalized() if gradient.length_squared()>.000001 else fallback

static func _triangle(tool: SurfaceTool,a: Vector3,b: Vector3,c: Vector3,outside: Vector3,views: Dictionary,width: float,height: float,depth: float,eps: float,normal_cache: Dictionary,tile_size: int) -> void:
    var cross=(b-a).cross(c-a)
    if cross.length_squared()<1e-18:return
    # Godot uses clockwise front faces, so a geometric cross product
    # points inward. The independently computed outward normal shades
    # the shared surface continuously even at atlas UV seams.
    if cross.dot(outside)>0:
        var swap=b;b=c;c=swap;cross=-cross
    var normal=-cross.normalized()
    var center=(a+b+c)/3.0
    var best=""
    var score=-INF
    for role in views:
        var direction: Vector3={"front":Vector3.BACK,"back":Vector3.FORWARD,"left":Vector3.LEFT,"right":Vector3.RIGHT}[role]
        var value=normal.dot(direction)+.6*_sample(views[role].mask,_uv(center,role,width,height,depth))
        if value>score:best=role;score=value
    var index=ROLES.find(best)
    var tile_origin=Vector2(index%2,index/2)*(tile_size+2*PAD)
    var atlas_size=float(2*(tile_size+2*PAD))
    for vertex in [a,b,c]:
        var uv=_uv(vertex,best,width,height,depth).clamp(Vector2.ZERO,Vector2.ONE)
        tool.set_uv((tile_origin+Vector2(PAD+.5,PAD+.5)+uv*(tile_size-1))/atlas_size)
        if not normal_cache.has(vertex):normal_cache[vertex]=_normal(vertex,views,width,height,depth,eps,normal)
        tool.set_normal(normal_cache[vertex])
        tool.add_vertex(vertex)

static func build(observations: Dictionary,grid: int=GRID,tile_size: int=TILE) -> ArrayMesh:
    grid=clampi(grid,GRID,120)
    tile_size=clampi(tile_size,TILE,1024)
    if not observations.has("front") or not observations.has("back") or not observations.has("left") or not observations.has("right"):return null
    var views={}
    for role in ROLES:
        var observation=observations[role]
        var view=_prepare(observation.get("photo"),observation.get("mask"),tile_size)
        if view.is_empty():return null
        views[role]=view
    # Orthogonal views of the same upright object, with the same framing
    # convention. Excess disagreement indicates a different object,
    # camera tilt or incorrect role assignment; do not invent geometry.
    if maxf(views.front.aspect,views.back.aspect)/minf(views.front.aspect,views.back.aspect)>1.35:return null
    if maxf(views.left.aspect,views.right.aspect)/minf(views.left.aspect,views.right.aspect)>1.35:return null
    var height=.9/maxf(1.0,maxf((views.front.aspect+views.back.aspect)*.5,(views.left.aspect+views.right.aspect)*.5))
    var width=height*(views.front.aspect+views.back.aspect)*.5
    var depth=height*(views.left.aspect+views.right.aspect)*.5
    var step=.9/grid
    var nx=maxi(4,ceili(width/step))+2
    var ny=maxi(4,ceili(height/step))+2
    var nz=maxi(4,ceili(depth/step))+2
    var size=(nx+1)*(ny+1)*(nz+1)
    var positions=PackedVector3Array();positions.resize(size)
    var values=PackedFloat32Array();values.resize(size)
    var stride=nx+1;var layer=stride*(ny+1)
    var inside_count=0
    for z in range(nz+1):
        for y in range(ny+1):
            for x in range(nx+1):
                var i=x+y*stride+z*layer
                var point=Vector3((float(x)/nx-.5)*(width+2*step),float(y)/ny*(height+2*step)-step,(float(z)/nz-.5)*(depth+2*step))
                positions[i]=point
                values[i]=_field(point,views,width,height,depth)
                if values[i]>0:inside_count+=1
    if inside_count<16:return null
    var tool=SurfaceTool.new()
    tool.begin(Mesh.PRIMITIVE_TRIANGLES)
    var normal_cache={}
    for z in range(nz):
        for y in range(ny):
            for x in range(nx):
                var ids: Array[int]=[]
                var positive=0
                for corner in CORNERS:
                    var index=x+corner.x+(y+corner.y)*stride+(z+corner.z)*layer
                    ids.append(index)
                    if values[index]>0:positive+=1
                if positive==0 or positive==8:continue
                for tet in TETS:
                    var ins: Array[int]=[];var outs: Array[int]=[]
                    var inner=Vector3.ZERO;var outer=Vector3.ZERO
                    for local in tet:
                        var id=ids[local]
                        if values[id]>0:
                            ins.append(id);inner+=positions[id]
                        else:
                            outs.append(id);outer+=positions[id]
                    if ins.is_empty() or outs.is_empty():continue
                    var outside=outer/outs.size()-inner/ins.size()
                    if ins.size()==1 or outs.size()==1:
                        var single=ins[0] if ins.size()==1 else outs[0]
                        var other=outs if ins.size()==1 else ins
                        _triangle(tool,_crossing(single,other[0],positions,values),_crossing(single,other[1],positions,values),_crossing(single,other[2],positions,values),outside,views,width,height,depth,step*.45,normal_cache,tile_size)
                    else:
                        var a=_crossing(ins[0],outs[0],positions,values)
                        var b=_crossing(ins[0],outs[1],positions,values)
                        var c=_crossing(ins[1],outs[1],positions,values)
                        var d=_crossing(ins[1],outs[0],positions,values)
                        _triangle(tool,a,b,c,outside,views,width,height,depth,step*.45,normal_cache,tile_size)
                        _triangle(tool,a,c,d,outside,views,width,height,depth,step*.45,normal_cache,tile_size)
    tool.index()
    var mesh=tool.commit()
    if mesh==null or mesh.get_surface_count()==0:return null
    var atlas=Image.create_empty(2*(tile_size+2*PAD),2*(tile_size+2*PAD),false,Image.FORMAT_RGBA8)
    atlas.fill(Color(0,0,0,1))
    for role in ROLES:
        var i=ROLES.find(role)
        var origin=Vector2i(i%2,i/2)*(tile_size+2*PAD)+Vector2i(PAD,PAD)
        atlas.blit_rect(views[role].tile,Rect2i(0,0,tile_size,tile_size),origin)
    # Replicate each source tile's edge texels into its padding. Without
    # this, bilinear filtering and mipmaps blend black atlas gaps onto
    # the reconstructed object's seams when it rotates.
    for role in ROLES:
        var index=ROLES.find(role)
        var start=Vector2i(index%2,index/2)*(tile_size+2*PAD)+Vector2i(PAD,PAD)
        for edge in range(tile_size):
            for pad in range(1,PAD+1):
                atlas.set_pixel(start.x-pad,start.y+edge,atlas.get_pixel(start.x,start.y+edge))
                atlas.set_pixel(start.x+tile_size-1+pad,start.y+edge,atlas.get_pixel(start.x+tile_size-1,start.y+edge))
                atlas.set_pixel(start.x+edge,start.y-pad,atlas.get_pixel(start.x+edge,start.y))
                atlas.set_pixel(start.x+edge,start.y+tile_size-1+pad,atlas.get_pixel(start.x+edge,start.y+tile_size-1))
        for dy in range(1,PAD+1):
            for dx in range(1,PAD+1):
                for sx in [-1,1]:
                    for sy in [-1,1]:
                        var edge_x=start.x if sx<0 else start.x+tile_size-1
                        var edge_y=start.y if sy<0 else start.y+tile_size-1
                        atlas.set_pixel(edge_x+sx*dx,edge_y+sy*dy,atlas.get_pixel(edge_x,edge_y))
    var mat=StandardMaterial3D.new()
    mat.albedo_texture=ImageTexture.create_from_image(atlas)
    mat.roughness=.86
    mesh.surface_set_material(0,mat)
    mesh.resource_name="Four-view reconstructed volume"
    return mesh

static func save_glb(observations: Dictionary,destination: String) -> bool:
    return save_mesh_glb(build(observations),destination)

static func save_mesh_glb(mesh: ArrayMesh,destination: String) -> bool:
    if mesh==null:return false
    var root=Node3D.new();root.name="ReconstructedObject"
    var surface=MeshInstance3D.new();surface.name="ReconstructedSurface";surface.mesh=mesh
    root.add_child(surface);surface.owner=root
    var document=GLTFDocument.new();var state=GLTFState.new()
    var ok=document.append_from_scene(root,state)==OK and document.write_to_filesystem(state,destination)==OK
    root.free()
    return ok and FileAccess.file_exists(destination)
