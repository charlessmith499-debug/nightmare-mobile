extends RefCounted
## Non-destructive, bounded adjustments to the actor's existing skinned
## surfaces. No new skeleton, pose, joint position, identity or asset.
const Anatomy=preload("res://anatomy_display.gd")
const MODES=["photo","gray","rig"]
const DEFAULT={"width":1.0,"depth":1.0,"hair_length":1.0}
const RANGES={"width":[.85,1.15],"depth":[.85,1.15],"hair_length":[.65,1.35]}

static func valid(value: Variant) -> bool:
    if not value is Dictionary or value.size()>5:return false
    for key in value:
        if RANGES.has(key):
            var v=value[key]
            if not (v is float or v is int) or not is_finite(float(v)) or v<RANGES[key][0] or v>RANGES[key][1]:return false
        elif key in ["skin","hair"]:
            if not value[key] is String or value[key].length()!=7 or not value[key].begins_with("#") or not Color.html_is_valid(value[key]):return false
        else:return false
    return true

static func packed(value: Dictionary) -> Dictionary:
    var result={}
    for key in RANGES:
        # Canonical hundredths match the slider, JSON, and direct API.
        # Re-saving an unchanged fit must not recreate its fitted mesh.
        var v=float("%.2f" % float(value.get(key,1.0)))
        if not is_equal_approx(v,1.0):result[key]=v
    for key in ["skin","hair"]:
        if value.has(key):result[key]=value[key].to_lower()
    return result

# Display modes are presentation only. Restore the precise materials even
# for a scan with its own embedded texture, rather than rebuilding the rig.
static func clear_display(root: Node3D) -> void:
    for part in root.find_children("*","MeshInstance3D",true,false):
        if not part.has_meta("fit_display"):continue
        var saved: Array=part.get_meta("fit_display")
        part.material_override=saved[0]
        part.material_overlay=saved[1]
        part.remove_meta("fit_display")

static func display(root: Node3D,mode: String) -> void:
    clear_display(root)
    if mode=="photo":return
    var slate=Anatomy.body_material()
    var wire=Anatomy.head_wire()
    for part in root.find_children("*","MeshInstance3D",true,false):
        if not part.visible or part.skin==null or part.mesh==null:continue
        part.set_meta("fit_display",[part.material_override,part.material_overlay])
        if mode=="gray":
            part.material_override=slate
            part.material_overlay=null
        elif mode=="rig":part.material_overlay=wire

static func _mesh_replace(part: MeshInstance3D,mesh: Mesh) -> void:
    var morphs=[]
    for i in range(part.get_blend_shape_count()):morphs.append(part.get_blend_shape_value(i))
    part.mesh=mesh
    for i in range(mini(morphs.size(),part.get_blend_shape_count())):part.set_blend_shape_value(i,morphs[i])

static func clear_fit(root: Node3D) -> void:
    clear_display(root)
    for part in root.find_children("*","MeshInstance3D",true,false):
        if not part.has_meta("fit_base"):continue
        var saved: Array=part.get_meta("fit_base")
        if part.mesh!=saved[0]:_mesh_replace(part,saved[0])
        part.material_override=saved[1]
        part.material_overlay=saved[2]
        part.remove_meta("fit_base")

static func _rest(rig: Skeleton3D,suffix: String) -> Vector3:
    for i in range(rig.get_bone_count()):
        if rig.get_bone_name(i).ends_with(suffix):return rig.get_bone_global_rest(i).origin
    return Vector3.INF

static func _deform(part: MeshInstance3D,rig: Skeleton3D,fit: Dictionary) -> Mesh:
    var name=String(part.name)
    var hair=name=="Hair"
    var width=float(fit.get("width",1.0))
    var depth=float(fit.get("depth",1.0))
    var length=float(fit.get("hair_length",1.0))
    if hair and is_equal_approx(length,1.0):return null
    if not hair and (name=="Body" or name=="Shoes" or (is_equal_approx(width,1.0) and is_equal_approx(depth,1.0))):return null
    var hip=_rest(rig,"Hips")
    var neck=_rest(rig,"Neck")
    var head=_rest(rig,"Head")
    var left=_rest(rig,"LeftArm")
    var right=_rest(rig,"RightArm")
    if not hip.is_finite() or not neck.is_finite() or not head.is_finite() or not left.is_finite() or not right.is_finite() or neck.y-hip.y<.1:return null
    var shoulder=maxf(left.distance_to(right)*.5,.08)
    var to_rig=rig.global_transform.affine_inverse()*part.global_transform
    var from_rig=to_rig.basis.inverse()
    var source=part.mesh
    var result=ArrayMesh.new()
    for i in range(source.get_blend_shape_count()):result.add_blend_shape(source.get_blend_shape_name(i))
    if source is ArrayMesh:result.blend_shape_mode=source.blend_shape_mode
    for surface in range(source.get_surface_count()):
        var arrays=source.surface_get_arrays(surface)
        var verts: PackedVector3Array=arrays[Mesh.ARRAY_VERTEX]
        var offsets=PackedVector3Array()
        offsets.resize(verts.size())
        for i in range(verts.size()):
            var p: Vector3=to_rig*verts[i]
            if hair:
                # Only the descending hair, not the scalp or facial rig.
                var tail=maxf(head.y-p.y,0.0)
                offsets[i]=from_rig*Vector3(0,-tail*(length-1.0)*smoothstep(0.0,.12,tail),0)
            else:
                # Taper the torso adjustment to zero at hips, shoulders
                # and sleeves; joints and their bind transforms never move.
                var y=(p.y-hip.y)/(neck.y-hip.y)
                var weight=smoothstep(-.12,.28,y)*(1.0-smoothstep(.70,1.03,y))
                var center=hip.lerp(neck,clampf(y,0,1))
                weight*=1.0-smoothstep(shoulder*.85,shoulder*1.55,absf(p.x-center.x))
                offsets[i]=from_rig*Vector3((p.x-center.x)*(width-1)*weight,0,(p.z-center.z)*(depth-1)*weight)
        var fitted=verts.duplicate()
        for i in range(fitted.size()):fitted[i]+=offsets[i]
        arrays[Mesh.ARRAY_VERTEX]=fitted
        var shapes=source.surface_get_blend_shape_arrays(surface)
        if source is ArrayMesh and source.blend_shape_mode==Mesh.BLEND_SHAPE_MODE_NORMALIZED:
            for shape in shapes:
                var morph: PackedVector3Array=shape[Mesh.ARRAY_VERTEX]
                if morph.size()!=offsets.size():return null
                for i in range(morph.size()):morph[i]+=offsets[i]
                shape[Mesh.ARRAY_VERTEX]=morph
        var flags=source.surface_get_format(surface)&Mesh.ARRAY_FLAG_USE_8_BONE_WEIGHTS
        result.add_surface_from_arrays(source.surface_get_primitive_type(surface),arrays,shapes,{},flags)
        result.surface_set_material(surface,source.surface_get_material(surface))
    return result

static func apply(root: Node3D,fit: Dictionary) -> void:
    clear_fit(root)
    if fit.is_empty():return
    var rigs=root.find_children("*","Skeleton3D",true,false)
    if rigs.is_empty():return
    var rig=rigs[0] as Skeleton3D
    for part in root.find_children("*","MeshInstance3D",true,false):
        if not part.visible or part.skin==null or part.mesh==null:continue
        var changed_mesh=_deform(part,rig,fit)
        var name=String(part.name)
        var field="hair" if name=="Hair" else ("skin" if name=="Body" or name=="AnatomyBody" or name.begins_with("Skin_") else "")
        var tint=field!="" and fit.has(field)
        if changed_mesh==null and not tint:continue
        part.set_meta("fit_base",[part.mesh,part.material_override,part.material_overlay])
        if changed_mesh!=null:_mesh_replace(part,changed_mesh)
        if tint:
            var c=Color.html(fit[field])
            if name=="Body" and part.material_override is ShaderMaterial:
                # Retain registered photographic facial pixels; the tint
                # affects the estimated surrounding skin only.
                var material=part.material_override.duplicate() as ShaderMaterial
                material.set_shader_parameter("slate",c)
                part.material_override=material
            else:
                var material=Anatomy.body_material()
                material.albedo_color=c
                part.material_override=material
                part.material_overlay=null
