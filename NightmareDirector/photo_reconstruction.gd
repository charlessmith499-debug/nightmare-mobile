extends RefCounted
## Single-view, local reconstruction. The foreground is a depth surface;
## the unobserved back is an estimated closed volume, never a flat photo quad.
## Scale is provisional; a single image contains no absolute distance.
const MAX_GRID=96
const MIN_CELLS=12
const NEIGHBOURS=[Vector2i(0,-1),Vector2i(1,0),Vector2i(0,1),Vector2i(-1,0)]
const CORNERS=[Vector2i.ZERO,Vector2i(1,0),Vector2i(1,1),Vector2i(0,1)]

# Silhouette noise must not become separate floating GLB fragments. Keep
# genuine disconnected parts (e.g. two handles) and interior holes.
static func _clean_mask(selected: Dictionary,w: int,h: int,mask: Image) -> Dictionary:
    var remaining=selected.duplicate()
    var clean={}
    var minimum=maxi(4,roundi(selected.size()*.001))
    while not remaining.is_empty():
        var seed: Vector2i=remaining.keys()[0]
        var queue: Array[Vector2i]=[seed]
        remaining.erase(seed)
        var next=0
        while next<queue.size():
            var cell=queue[next]
            next+=1
            for delta in NEIGHBOURS:
                var neighbour: Vector2i=cell+delta
                if remaining.has(neighbour):
                    remaining.erase(neighbour)
                    queue.append(neighbour)
        if queue.size()>=minimum:
            for cell in queue:clean[cell]=true
    # A diagonally touching pair of pixels would create a bow-tie vertex
    # where two solids meet at one point. Bridge the higher-confidence
    # adjacent cell, rather than generating that non-manifold corner.
    for y in range(h-1):
        for x in range(w-1):
            var a=Vector2i(x,y);var b=a+Vector2i.RIGHT
            var c=a+Vector2i.DOWN;var d=c+Vector2i.RIGHT
            var gap: Array[Vector2i]=[]
            if clean.has(a) and clean.has(d) and not clean.has(b) and not clean.has(c):gap=[b,c]
            elif clean.has(b) and clean.has(c) and not clean.has(a) and not clean.has(d):gap=[a,d]
            if not gap.is_empty():
                var first=mask.get_pixel(gap[0].x,gap[0].y).r
                var second=mask.get_pixel(gap[1].x,gap[1].y).r
                clean[gap[0] if first>=second else gap[1]]=true
    return clean

static func _boundary_positions(selected: Dictionary) -> Dictionary:
    var boundary={}
    for cell in selected:
        for i in range(4):
            if selected.has(cell+NEIGHBOURS[i]):continue
            var a: Vector2i=cell+CORNERS[i]
            var b: Vector2i=cell+CORNERS[(i+1)%4]
            if not boundary.has(a):boundary[a]=[]
            if not boundary.has(b):boundary[b]=[]
            boundary[a].append(b);boundary[b].append(a)
    var positions={}
    for v in boundary:positions[v]=Vector2(v)
    # Relax contour vertices, but never by half a cell: preservation of
    # narrow handles and ring holes is more important than rounding away
    # their exact silhouette. Both shell sides share the SAME vertices.
    for iteration in range(2):
        var next=positions.duplicate()
        for v in boundary:
            var adjacent: Array=boundary[v]
            if adjacent.size()!=2:continue
            var target: Vector2=(positions[adjacent[0]]+positions[adjacent[1]])*.5
            next[v]=Vector2(v)+(positions[v].lerp(target,.42)-Vector2(v)).limit_length(.38)
        positions=next
    return positions


static func _triangle(tool: SurfaceTool,a: Vector3,b: Vector3,c: Vector3,ua: Vector2,ub: Vector2,uc: Vector2) -> void:
    tool.set_uv(ua);tool.add_vertex(a)
    tool.set_uv(ub);tool.add_vertex(b)
    tool.set_uv(uc);tool.add_vertex(c)

static func build(photo: Image,mask: Image,depth: Image) -> ArrayMesh:
    if photo==null or mask==null or depth==null or photo.is_empty() or mask.is_empty() or depth.is_empty():return null
    var aspect=float(photo.get_width())/photo.get_height()
    var w=MAX_GRID if aspect>=1.0 else maxi(16,roundi(MAX_GRID*aspect))
    var h=MAX_GRID if aspect<=1.0 else maxi(16,roundi(MAX_GRID/aspect))
    mask=mask.duplicate();depth=depth.duplicate()
    mask.resize(w,h,Image.INTERPOLATE_BILINEAR)
    depth.resize(w,h,Image.INTERPOLATE_BILINEAR)
    var selected={}
    var xmin=w;var xmax=0;var ymin=h;var ymax=0
    for y in range(h):
        for x in range(w):
            if mask.get_pixel(x,y).r<.5:continue
            selected[Vector2i(x,y)]=true
    selected=_clean_mask(selected,w,h,mask)
    for cell in selected:
        xmin=mini(xmin,cell.x);xmax=maxi(xmax,cell.x+1);ymin=mini(ymin,cell.y);ymax=maxi(ymax,cell.y+1)
    if selected.size()<MIN_CELLS or selected.size()>=w*h*.98:return null
    # Preserve silhouette holes and separated visible components.
    var width=float(xmax-xmin)/w*aspect
    var height=float(ymax-ymin)/h
    var unit=.9/maxf(width,height)
    # A single bad depth pixel or noisy depth posterization must not
    # become a long spike. Median filtering only uses foreground cells,
    # retaining the silhouette instead of blurring background into it.
    var smooth_depth={}
    var distribution: Array[float]=[]
    for cell in selected:
        var samples: Array[float]=[]
        for dy in range(-1,2):
            for dx in range(-1,2):
                var near: Vector2i=cell+Vector2i(dx,dy)
                if selected.has(near):samples.append(depth.get_pixel(near.x,near.y).r)
        samples.sort()
        var value: float=samples[samples.size()/2]
        smooth_depth[cell]=value
        distribution.append(value)
    distribution.sort()
    var lo=distribution[int((distribution.size()-1)*.05)]
    var hi=distribution[int((distribution.size()-1)*.95)]
    var span=hi-lo
    if span<.015:return null # flat/invalid depth must not masquerade as reconstruction
    var extent=maxf(width,height)*unit
    var short_extent=minf(width,height)*unit
    # Single-view depth is relative, not metric. In particular, a narrow
    # spoon should not be extruded by half of its LENGTH. Constrain the
    # inferred depth and back thickness using the transverse silhouette.
    var relief=minf(extent*.30,short_extent*.7)
    var thickness=maxf(.008,minf(extent*.28,short_extent*.32))
    var front={};var rear={};var uv={}
    var corners=CORNERS
    var neighbours=NEIGHBOURS
    var boundary=_boundary_positions(selected)
    for cell in selected:
        for delta in corners:
            var v: Vector2i=cell+delta
            if front.has(v):continue
            var total=0.0;var n=0
            var inside=Vector2.ZERO
            for offset in [Vector2i(-1,-1),Vector2i(0,-1),Vector2i(-1,0),Vector2i.ZERO]:
                var p: Vector2i=v+offset
                if selected.has(p):
                    total+=float(smooth_depth[p]);n+=1
                    inside+=Vector2(p)+Vector2(.5,.5)
            var normalized=clampf((total/maxi(n,1)-lo)/span,0,1)
            var rounded: Vector2=boundary.get(v,Vector2(v))
            var px=(rounded.x-(xmin+xmax)*.5)/w*aspect*unit
            var py=(ymax-rounded.y)/h*unit
            var z=(normalized-.5)*relief
            # Front geometry is constrained by predicted inverse-depth.
            # Rear geometry is an inferred, shallower continuation of it.
            var local_thickness=thickness*(.35+.65*normalized)
            if boundary.has(v):local_thickness*=.75
            front[v]=Vector3(px,py,z+local_thickness*.5)
            rear[v]=Vector3(px,py,z-local_thickness*.5)
            # Bias edge texels inward so filtered photo background is not
            # projected on the narrow walls of the reconstructed object.
            var texel=rounded.lerp(inside/maxi(1,n),.65) if boundary.has(v) else rounded
            uv[v]=Vector2(texel.x/w,texel.y/h)
    var bottom=INF
    for v in front:bottom=minf(bottom,front[v].y)
    for v in front:
        front[v]-=Vector3(0,bottom,0)
        rear[v]-=Vector3(0,bottom,0)
    var tool=SurfaceTool.new()
    tool.begin(Mesh.PRIMITIVE_TRIANGLES)
    tool.set_smooth_group(0)
    for cell in selected:
        var a: Vector2i=cell;var b=a+corners[1];var c=a+corners[2];var d=a+corners[3]
        _triangle(tool,front[a],front[b],front[c],uv[a],uv[b],uv[c])
        _triangle(tool,front[a],front[c],front[d],uv[a],uv[c],uv[d])
        _triangle(tool,rear[c],rear[b],rear[a],uv[c],uv[b],uv[a])
        _triangle(tool,rear[d],rear[c],rear[a],uv[d],uv[c],uv[a])
        for i in range(4):
            if selected.has(cell+neighbours[i]):continue
            var p: Vector2i=cell+corners[i];var q: Vector2i=cell+corners[(i+1)%4]
            _triangle(tool,front[q],front[p],rear[p],uv[q],uv[p],uv[p])
            _triangle(tool,front[q],rear[p],rear[q],uv[q],uv[p],uv[q])
    tool.index();tool.generate_normals()
    var mesh=tool.commit()
    if mesh==null:return null
    var mat=StandardMaterial3D.new()
    mat.albedo_texture=ImageTexture.create_from_image(photo)
    mat.roughness=.86
    mesh.surface_set_material(0,mat)
    mesh.resource_name="Depth reconstructed object"
    return mesh

static func save_glb(photo: Image,mask: Image,depth: Image,destination: String) -> bool:
    var mesh=build(photo,mask,depth)
    if mesh==null:return false
    var root=Node3D.new()
    root.name="ReconstructedObject"
    var instance=MeshInstance3D.new()
    instance.name="ReconstructedSurface"
    instance.mesh=mesh
    root.add_child(instance);instance.owner=root
    var document=GLTFDocument.new()
    var state=GLTFState.new()
    var ok=document.append_from_scene(root,state)==OK and document.write_to_filesystem(state,destination)==OK
    root.free()
    return ok and FileAccess.file_exists(destination)
