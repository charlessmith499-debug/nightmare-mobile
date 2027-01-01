extends RefCounted
# Kinematic contact locks. These are explicit editor markers, not a physics
# or collision solver; real rig landmarks define the attachment.
const HANDS=["left","right"]
const PhotoProp=preload("res://photo_prop.gd")
const CUSTOM_SUPPORTS=["Custom",PhotoProp.PRESET]
const HANDHELD=["Ball","Baseball bat","Spatula","Candle","Cap","Necklace","Cup","Phone","Custom",PhotoProp.PRESET]
const REGIONS=["head","neck","chest","waist","back","left wrist","right wrist","left ankle","right ankle"]
const OBJECT_FIELDS=["interaction","wearable","drawer","drawer_binding","prop_style"]
const SUPPORTS=["Chair","Bed","Couch","Table","Box","Park bench"]

static func _number(v: Variant,limit: float) -> bool:
    return (v is int or v is float) and is_finite(float(v)) and absf(float(v))<=limit

static func valid_point(v: Variant) -> bool:
    if not v is Array or v.size()!=3:return false
    for x in v:
        if not _number(x,100.0):return false
    return true

static func valid_rotation(v: Variant) -> bool:
    if not v is Array or v.size()!=4:return false
    for x in v:
        if not _number(x,1.001):return false
    return absf(Quaternion(v[0],v[1],v[2],v[3]).length_squared()-1.0)<0.001

static func point(v: Array) -> Vector3:
    return Vector3(v[0],v[1],v[2])

static func point_array(v: Vector3) -> Array:
    return [v.x,v.y,v.z]

static func rotation(v: Array) -> Quaternion:
    return Quaternion(v[0],v[1],v[2],v[3]).normalized()

static func relative_rotation(parent: Basis,child: Basis) -> Array:
    var q=(parent.orthonormalized().inverse()*child.orthonormalized()).get_rotation_quaternion().normalized()
    return [q.x,q.y,q.z,q.w]

# An authored surface frame in imported prop-local coordinates. +Y is
# the surface normal, +Z the seated forward direction (lying follows it).
# Clearance is the distance from the surface to the actor's pelvis.
static func valid_support_marker(v: Variant) -> bool:
    if not v is Dictionary:return false
    return v.get("mode") in ["seated","lying"] and valid_point(v.get("surface")) and valid_rotation(v.get("rotation")) and _number(v.get("clearance"),2.0) and float(v.clearance)>=0.0 and valid_point(point_array(marker_anchor(v)))

static func marker_anchor(marker: Dictionary) -> Vector3:
    return point(marker.surface)+Basis(rotation(marker.rotation))*Vector3(0,float(marker.clearance),0)

static func support_mode(prop: Dictionary) -> String:
    if prop.get("kind")!="prop" or bound(prop) or not prop.get("prop_style",{}).get("visible",true):return ""
    if prop.get("preset") in CUSTOM_SUPPORTS:
        var marker=prop.get("support_marker")
        return marker.mode if valid_support_marker(marker) else ""
    if prop.get("preset") in SUPPORTS:return "lying" if prop.preset=="Bed" else "seated"
    return ""

# Built-in furniture uses the actual seat/mattress height. Imported
# geometry retains its authored support frame and clearance.
static func support_surface(prop: Dictionary) -> Dictionary:
    var mode=support_mode(prop)
    if mode.is_empty():return {}
    if prop.preset in CUSTOM_SUPPORTS:return prop.support_marker.duplicate(true)
    var heights={"Chair":.505,"Bed":.54,"Couch":.48,"Table":.795,"Box":.42,"Park bench":.5025}
    return {"mode":mode,"surface":[0,heights[prop.preset],.12 if mode=="lying" else -.07],"rotation":[0,0,0,1],"clearance":.10}

static func valid_pins(v: Variant) -> bool:
    if not v is Dictionary or v.size()>160:return false
    for name in v:
        var p=v[name]
        if not name is String or name.is_empty() or not p is Dictionary or not valid_point(p.get("position")) or not valid_rotation(p.get("rotation")):return false
    return true

static func locked_support(v: Variant) -> bool:
    return v is Dictionary and v.get("locked") is bool and v.locked

static func bound(prop: Dictionary) -> bool:
    return prop.has("grip") or prop.has("wearable") or prop.has("drawer_binding")

static func valid_interaction(v: Variant) -> bool:
    return v is Dictionary and valid_region(v.get("region"),true) and valid_point(v.get("anchor")) and valid_rotation(v.get("rotation")) and (not v.has("second_anchor") or valid_point(v.second_anchor)) and (not v.has("fit_offset") or valid_point(v.fit_offset)) and (not v.has("hand_anchor") or valid_point(v.hand_anchor)) and (not v.has("hand_rotation") or valid_rotation(v.hand_rotation))

static func valid_style(v: Variant) -> bool:
    return v is Dictionary and v.get("visible") is bool and v.get("color") is String and Color.html_is_valid(v.color) and _number(v.get("roughness"),1.0) and float(v.roughness)>=0

static func hand_used(g: Dictionary,actor_id: String,side: String) -> bool:
    return g.get("actor_id")==actor_id and (g.get("hand")==side or g.get("secondary",{}).get("hand")==side)

# Keep the legacy anatomical shortcuts; joint references are actor-rig
# names, canonicalized across GLTF import/sanitization (not numeric indices).
static func valid_region(value: Variant,allow_hand: bool=false) -> bool:
    if not value is String:return false
    if value in REGIONS or (allow_hand and value=="hand"):return true
    if not value.begins_with("joint:") or value.length()>166:return false
    var name=value.trim_prefix("joint:")
    return not name.is_empty() and name==_canonical(name) and not name.contains(":") and not name.contains("\n") and not name.contains("\r")

static func joint_region(name: String) -> String:
    return "joint:"+_canonical(name)

static func joint_regions(rig: Skeleton3D) -> Array[String]:
    var result: Array[String]=[]
    if rig==null:return result
    for i in range(rig.get_bone_count()):
        var region=joint_region(rig.get_bone_name(i))
        if valid_region(region) and bone(rig,region.trim_prefix("joint:"))==i and region not in result:result.append(region)
    return result

static func region_label(region: String) -> String:
    if not region.begins_with("joint:"):return region
    var name=region.trim_prefix("joint:")
    for side in ["left","right"]:
        for finger in ["thumb","index","middle","ring","pinky"]:
            for segment in range(1,4):
                if name==side+"hand"+finger+str(segment):
                    return side+" "+finger+" finger, "+["base","middle","tip"][segment-1]+" joint"
        var parts={"shoulder":"shoulder","arm":"upper arm","forearm":"elbow","hand":"wrist","upleg":"hip","leg":"knee","foot":"ankle","toebase":"toe"}
        for part in parts:
            if name==side+part:return side+" "+parts[part]
    return {"hips":"pelvis","spine":"lower spine","spine1":"middle spine","spine2":"upper spine","neck":"neck","head":"head"}.get(name,name)

static func _row_has_joint(actor: Dictionary,region: String) -> bool:
    if not region.begins_with("joint:"):return true
    var bones=actor.get("bones",{})
    if not bones is Dictionary:return false
    var count=0
    for name in bones:
        if name is String and joint_region(name)==region:count+=1
    return count==1

static func body_marker(rig: Skeleton3D,region: String) -> Dictionary:
    if rig==null or not valid_region(region):return {}
    var names={"head":"Head","neck":"Neck","chest":"Spine2","waist":"Hips","back":"Spine2","left wrist":"LeftHand","right wrist":"RightHand","left ankle":"LeftFoot","right ankle":"RightFoot"}
    var i=bone(rig,region.trim_prefix("joint:") if region.begins_with("joint:") else names[region])
    if i<0:return {}
    rig.force_update_all_bone_transforms()
    var t=rig.global_transform*rig.get_bone_global_pose(i)
    return {"transform":Transform3D(t.basis.orthonormalized(),t.origin),"bone":rig.get_bone_name(i)}

static func offset_frame(frame: Transform3D,offset: Array) -> Transform3D:
    return Transform3D(frame.basis,frame*point(offset))

static func valid_scene(scene: Variant) -> bool:
    if not scene is Dictionary or not scene.get("items") is Array:return false
    var rows={}
    for item in scene.items:
        if not item is Dictionary or not PhotoProp.valid_row(item):return false
        if item.get("id") is String:rows[item.id]=item
        if item.has("joint_pins"):
            if item.get("kind")!="actor" or not valid_pins(item.joint_pins):return false
            var locks=item.get("locked_joints",{})
            if not locks is Dictionary:return false
            for name in item.joint_pins:
                if not locks.has(name):return false
        if item.has("support_marker"):
            if item.get("kind")!="prop" or item.get("preset") not in CUSTOM_SUPPORTS or not valid_support_marker(item.support_marker):return false
        var support=item.get("support",{})
        if not support is Dictionary:return false
        if support.has("locked") and not support.locked is bool:return false
        if locked_support(support):
            if item.get("kind")!="actor" or not support.get("id") is String or support.get("mode") not in ["lying","seated"] or not valid_point(support.get("anchor")) or not valid_rotation(support.get("rotation")):return false
        for field in OBJECT_FIELDS:
            if item.has(field) and item.get("kind")!="prop":return false
        if item.has("interaction") and not valid_interaction(item.interaction):return false
        if item.has("prop_style") and not valid_style(item.prop_style):return false
        if item.has("drawer"):
            var d=item.drawer
            if item.get("preset")!="Nightstand" or not d is Dictionary or not _number(d.get("opening"),1.0) or float(d.opening)<0:return false
        if int(item.has("grip"))+int(item.has("wearable"))+int(item.has("drawer_binding"))>1:return false
        if item.has("wearable"):
            if item.get("preset") not in HANDHELD:return false
            var w=item.wearable
            if not w is Dictionary or not w.get("actor_id") is String or not valid_region(w.get("region")) or not valid_point(w.get("anchor")) or not valid_point(w.get("offset")) or not valid_rotation(w.get("rotation")):return false
            if w.has("scale_ratio") and (not _number(w.scale_ratio,1000.0) or float(w.scale_ratio)<=0):return false
        if item.has("drawer_binding"):
            if item.get("preset") not in HANDHELD:return false
            var b=item.drawer_binding
            if not b is Dictionary or not b.get("parent_id") is String or not valid_point(b.get("position")) or not valid_rotation(b.get("rotation")) or not _number(b.get("scale"),100.0) or float(b.scale)<=0:return false
        if item.has("grip"):
            var g=item.grip
            if item.get("kind")!="prop" or item.get("preset") not in HANDHELD or not g is Dictionary or not g.get("actor_id") is String or g.get("hand") not in HANDS or not valid_point(g.get("anchor")) or not valid_rotation(g.get("rotation")):return false
            if g.has("secondary"):
                var h=g.secondary
                if not h is Dictionary or h.get("hand") not in HANDS or h.hand==g.hand or not valid_point(h.get("anchor")):return false
    var hands={}
    for item in scene.items:
        if item.has("wearable"):
            var owner=rows.get(item.wearable.actor_id,{})
            if owner.get("kind")!="actor" or not _row_has_joint(owner,item.wearable.region):return false
        if item.has("drawer_binding"):
            var parent=rows.get(item.drawer_binding.parent_id,{})
            if parent.get("preset")!="Nightstand" or parent.get("id")==item.get("id") or bound(parent):return false
        if item.has("grip"):
            var g=item.grip
            if rows.get(g.actor_id,{}).get("kind")!="actor":return false
            var key=g.actor_id+"|"+g.hand
            if hands.has(key):return false
            hands[key]=true
            if g.has("secondary"):
                key=g.actor_id+"|"+g.secondary.hand
                if hands.has(key):return false
                hands[key]=true
        var support=item.get("support",{})
        if locked_support(support):
            var prop=rows.get(support.id,{})
            if support.mode!=support_mode(prop):return false
            if prop.preset in CUSTOM_SUPPORTS or support.has("surface_offset"):
                var marker=support_surface(prop)
                var offset=support.get("surface_offset",[0,0,0])
                if marker.is_empty() or not valid_point(offset):return false
                var delta=point(offset)
                if absf(delta.dot(Basis(rotation(marker.rotation)).y))>.001:return false
                if point(support.anchor).distance_to(marker_anchor(marker)+delta)>.001:return false
    return true

# GLTF/Godot may sanitize Mixamo's colon into an underscore or remove it.
# Prefer exact names, then one unambiguous normalized match.
static func _canonical(name: String) -> String:
    var n=name.to_lower().replace(":","").replace("_","").replace("-","").replace(".","").replace(" ","")
    return n.trim_prefix("mixamorig")

static func bone(rig: Skeleton3D,name: String) -> int:
    if rig==null:return -1
    var exact=rig.find_bone(name)
    if exact>=0:return exact
    var key=_canonical(name)
    var match_index=-1
    for i in range(rig.get_bone_count()):
        if _canonical(rig.get_bone_name(i))==key:
            if match_index>=0:return -1
            match_index=i
    return match_index

static func pelvis(rig: Skeleton3D) -> int:
    for name in ["mixamorig:Hips","pelvis","root"]:
        var i=bone(rig,name)
        if i>=0:return i
    for i in range(rig.get_bone_count()):
        if rig.get_bone_parent(i)<0:return i
    return -1

static func hand_marker(rig: Skeleton3D,side: String) -> Dictionary:
    if side not in HANDS or rig==null:return {}
    var cap=side.capitalize()
    var index=bone(rig,cap+"Hand")
    if index<0:index=bone(rig,"hand_l" if side=="left" else "hand_r")
    if index<0:return {}
    rig.force_update_all_bone_transforms()
    var hand=rig.global_transform*rig.get_bone_global_pose(index)
    var center=Vector3.ZERO
    var count=0
    for finger in ["Index","Middle","Ring","Pinky"]:
        var i=bone(rig,cap+"Hand"+finger+"1")
        if i>=0:
            center+=rig.to_global(rig.get_bone_global_pose(i).origin)
            count+=1
    var origin=hand.origin if count==0 else hand.origin.lerp(center/float(count),0.55)
    return {"transform":Transform3D(hand.basis.orthonormalized(),origin),"palm":count>0,"bone":rig.get_bone_name(index)}

# Curl available finger chains toward the held object. This is an authored
# grip pose, not a collision solver; missing finger bones remain untouched.
# Return the original local rotations for lossless release.
static func close_fingers(rig: Skeleton3D,side: String,angle: float=.65,locked: Dictionary={}) -> Dictionary:
    var saved={}
    if rig==null or side not in HANDS:return saved
    var prefix=side.capitalize()+"Hand"
    for finger in ["Thumb","Index","Middle","Ring","Pinky"]:
        for segment in range(1,4):
            var index=bone(rig,prefix+finger+str(segment))
            if index<0 or locked.has(rig.get_bone_name(index)):continue
            var original=rig.get_bone_pose_rotation(index)
            saved[rig.get_bone_name(index)]=[original.x,original.y,original.z,original.w]
            var amount=angle*(.65 if finger=="Thumb" else 1.0)*(1.0 if segment==1 else .75)
            rig.set_bone_pose_rotation(index,(original*Quaternion(Vector3.RIGHT,amount)).normalized())
    rig.force_update_all_bone_transforms()
    return saved

static func restore_fingers(rig: Skeleton3D,saved: Dictionary) -> void:
    if rig==null:return
    for name in saved:
        var index=bone(rig,str(name))
        if index>=0 and valid_rotation(saved[name]):
            rig.set_bone_pose_rotation(index,rotation(saved[name]))
    rig.force_update_all_bone_transforms()

static func finger_pose(rig: Skeleton3D,saved: Dictionary) -> Dictionary:
    var result={}
    if rig==null:return result
    for name in saved:
        var index=bone(rig,str(name))
        if index<0:continue
        var q=rig.get_bone_pose_rotation(index)
        result[name]=[q.x,q.y,q.z,q.w]
    return result

static func release_fingers(rig: Skeleton3D,grip: Dictionary,locked: Dictionary={}) -> void:
    var saved=grip.get("finger_rest",{})
    if not saved is Dictionary or rig==null:return
    var automatic=grip.get("finger_pose",{})
    for name in saved:
        if locked.has(name):continue
        var index=bone(rig,str(name))
        if index<0 or not valid_rotation(saved[name]):continue
        if automatic.has(name):
            if not valid_rotation(automatic[name]) or not rig.get_bone_pose_rotation(index).is_equal_approx(rotation(automatic[name])):continue
        rig.set_bone_pose_rotation(index,rotation(saved[name]))
    rig.force_update_all_bone_transforms()

static func anchored(marker: Transform3D,offset: Array,anchor: Array,size: float) -> Transform3D:
    var basis=(marker.basis.orthonormalized()*Basis(rotation(offset))).scaled(Vector3.ONE*size)
    return Transform3D(basis,marker.origin-basis*point(anchor))

static func default_grip(preset: String,bounds: AABB) -> Vector3:
    match preset:
        "Ball":return Vector3(0,.15,0)
        "Baseball bat","Spatula":return Vector3(0,.10,0)
        "Candle":return Vector3(0,.075,0)
        _:return bounds.get_center()
