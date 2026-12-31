extends RefCounted
## Direct manipulation of the existing anatomical skeleton. All coordinates
## are derived from actual skinned rig landmarks; no substitute mannequin.
const Contact=preload("res://contact_pose.gd")
const MAJOR=["Hips","Spine","Spine1","Spine2","Neck","Head","LeftArm","LeftForeArm","LeftHand","RightArm","RightForeArm","RightHand","LeftUpLeg","LeftLeg","LeftFoot","RightUpLeg","RightLeg","RightFoot"]
const TITLES={"Hips":"Pelvis","Spine":"Lower spine","Spine1":"Spine","Spine2":"Upper spine","Neck":"Neck","Head":"Head","LeftArm":"Left shoulder","RightArm":"Right shoulder","LeftForeArm":"Left elbow","RightForeArm":"Right elbow","LeftHand":"Left wrist","RightHand":"Right wrist","LeftUpLeg":"Left hip","RightUpLeg":"Right hip","LeftLeg":"Left knee","RightLeg":"Right knee","LeftFoot":"Left ankle","RightFoot":"Right ankle"}
const PIN_TOLERANCE=.012

# Local anatomical limits: bend and side-flex independently from axial twist.
# The Skeleton3D pose rotation is relative to the bone rest orientation.
# Lower lumbar joints have less axial twist than the upper thoracic joint.
static func constrained_spine(name: String,desired: Quaternion) -> Quaternion:
    var key=name.to_lower()
    if key not in ["spine","spine1","spine2"]:return desired.normalized()
    var e=desired.normalized().get_euler()
    var flex=deg_to_rad(38.0 if key=="spine" else 32.0 if key=="spine1" else 28.0)
    var side=deg_to_rad(24.0 if key=="spine" else 27.0)
    var twist=deg_to_rad(12.0 if key=="spine" else 20.0 if key=="spine1" else 27.0)
    return Quaternion.from_euler(Vector3(clampf(e.x,-flex,flex),clampf(e.y,-twist,twist),clampf(e.z,-side,side))).normalized()

static func major(rig: Skeleton3D) -> Array:
    var out=[]
    for label in MAJOR:
        var i=Contact.bone(rig,label)
        if i>=0:out.append({"index":i,"label":TITLES[label]})
    return out

static func position(rig: Skeleton3D,index: int) -> Vector3:
    return rig.get_bone_global_pose(index).origin

static func world(rig: Skeleton3D,index: int) -> Vector3:
    return rig.to_global(position(rig,index))

static func chain(rig: Skeleton3D,index: int) -> Dictionary:
    for side in ["Left","Right"]:
        for leg in [true,false]:
            var labels=["UpLeg","Leg","Foot"] if leg else ["Arm","ForeArm","Hand"]
            var ids=[]
            for label in labels:ids.append(Contact.bone(rig,side+label))
            if index in ids and -1 not in ids:
                return {"upper":ids[0],"lower":ids[1],"tip":ids[2],"side":side,"leg":leg}
    return {}

static func locked(rig: Skeleton3D,index: int,locks: Dictionary) -> bool:
    return locks.has(rig.get_bone_name(index))

static func pin(rig: Skeleton3D,index: int) -> Dictionary:
    rig.force_update_all_bone_transforms()
    var transform=rig.global_transform*rig.get_bone_global_pose(index)
    var q=transform.basis.orthonormalized().get_rotation_quaternion().normalized()
    return {"position":Contact.point_array(transform.origin),"rotation":[q.x,q.y,q.z,q.w]}

static func pin_matches(rig: Skeleton3D,index: int,p: Dictionary) -> bool:
    var actual=rig.global_transform*rig.get_bone_global_pose(index)
    return actual.origin.distance_to(Contact.point(p.position))<=PIN_TOLERANCE and absf(actual.basis.orthonormalized().get_rotation_quaternion().dot(Contact.rotation(p.rotation)))>.998

static func pins_match(rig: Skeleton3D,pins: Dictionary) -> bool:
    rig.force_update_all_bone_transforms()
    for name in pins:
        var i=rig.find_bone(name)
        if i<0 or not pin_matches(rig,i,pins[name]):return false
    return true

static func _aim(rig: Skeleton3D,index: int,child: int,direction: Vector3) -> bool:
    var old=rig.get_bone_global_pose(index)
    var d=position(rig,child)-old.origin
    if d.length()<.0001 or direction.length()<.0001:return false
    var want=Basis(Quaternion(d.normalized(),direction.normalized()))*old.basis
    var parent=rig.get_bone_parent(index)
    var parent_basis=rig.get_bone_global_pose(parent).basis if parent>=0 else Basis.IDENTITY
    rig.set_bone_pose_rotation(index,(parent_basis.inverse()*want).orthonormalized().get_rotation_quaternion())
    rig.force_update_all_bone_transforms()
    return true

static func _body_basis(rig: Skeleton3D) -> Basis:
    var i=Contact.pelvis(rig)
    if i<0:return Basis.IDENTITY
    return (rig.get_bone_global_pose(i).basis*rig.get_bone_global_rest(i).basis.inverse()).orthonormalized()

static func _project_plane(preferred: Vector3,axis: Vector3,fallback: Vector3) -> Vector3:
    var v=preferred-axis*preferred.dot(axis)
    if v.length()<.001:v=fallback-axis*fallback.dot(axis)
    if v.length()<.001:v=axis.cross(Vector3.RIGHT)
    return v.normalized()

# Signed flexion/extension and abduction/adduction are evaluated in the
# body's current frame, not arbitrary local GLB Euler axes.
static func _hip_direction(rig: Skeleton3D,incoming: Vector3) -> Vector3:
    var body=_body_basis(rig)
    var d=body.inverse()*incoming.normalized()
    var flex=clampf(atan2(d.z,-d.y),deg_to_rad(-35),deg_to_rad(125))
    var lateral=clampf(asin(clampf(d.x,-1,1)),deg_to_rad(-60),deg_to_rad(60))
    return body*Vector3(sin(lateral),-cos(lateral)*cos(flex),cos(lateral)*sin(flex))

static func aim_upper(rig: Skeleton3D,c: Dictionary,goal: Vector3,locks: Dictionary) -> bool:
    if locked(rig,c.upper,locks):return false
    var d=goal-position(rig,c.upper)
    if d.length()<.001:return false
    if c.leg:d=_hip_direction(rig,d)
    return _aim(rig,c.upper,c.lower,d)

static func aim_lower(rig: Skeleton3D,c: Dictionary,goal: Vector3,locks: Dictionary) -> bool:
    if locked(rig,c.lower,locks):return false
    var axis=(position(rig,c.lower)-position(rig,c.upper)).normalized()
    var want=(goal-position(rig,c.lower)).normalized()
    if want.length()<.001:return false
    var body=_body_basis(rig)
    # Knees flex backward relative to the thigh; elbows flex forward.
    # At an already bent limb preserve its bend plane, avoiding flips.
    var preferred=body*Vector3(0,0,-1 if c.leg else 1)
    var fallback=body*Vector3(0,1 if c.leg else -1,0)
    var flex_dir=_project_plane(preferred,axis,fallback)
    var current=(position(rig,c.tip)-position(rig,c.lower)).normalized()
    var current_plane=current-axis*current.dot(axis)
    if current_plane.length()>.15 and current_plane.normalized().dot(flex_dir)>.15:flex_dir=current_plane.normalized()
    var bend=clampf(atan2(want.dot(flex_dir),want.dot(axis)),0.0,deg_to_rad(145 if c.leg else 150))
    return _aim(rig,c.lower,c.tip,axis*cos(bend)+flex_dir*sin(bend))

# Two-bone natural limb coordination. Clamp target distance for hinge
# flexion and use the anatomical pole; never stretch the skinned rig.
static func solve_tip(rig: Skeleton3D,c: Dictionary,goal: Vector3,locks: Dictionary,pole_goal: Variant=null) -> bool:
    var a=position(rig,c.upper)
    var b=position(rig,c.lower)
    var t=position(rig,c.tip)
    var first=a.distance_to(b)
    var second=b.distance_to(t)
    if minf(first,second)<.005:return false
    if locked(rig,c.upper,locks):
        return aim_lower(rig,c,goal,locks)
    if locked(rig,c.lower,locks):
        # A locked hinge retains its present flexion, treating both
        # segments as one rigid shape around the upper joint.
        var d=goal-a
        if d.length()<.001:return false
        var old=rig.get_bone_global_pose(c.upper)
        var want=Basis(Quaternion((t-a).normalized(),d.normalized()))*old.basis
        var parent=rig.get_bone_parent(c.upper)
        var base=rig.get_bone_global_pose(parent).basis if parent>=0 else Basis.IDENTITY
        rig.set_bone_pose_rotation(c.upper,(base.inverse()*want).orthonormalized().get_rotation_quaternion())
        rig.force_update_all_bone_transforms()
        return true
    var delta=goal-a
    if delta.length()<.001:return false
    var axis=delta.normalized()
    var minimum=sqrt(maxf(.00001,first*first+second*second+2*first*second*cos(deg_to_rad(145 if c.leg else 150))))
    var distance=clampf(delta.length(),minimum,first+second-.0001)
    var along=(distance*distance+first*first-second*second)/(2*distance)
    var body=_body_basis(rig)
    var pole=body*Vector3(0,0,1) if c.leg else body*Vector3(.35 if c.side=="Left" else -.35,-1,-.45)
    var direction=_project_plane(pole,axis,body*Vector3.RIGHT)
    if pole_goal is Vector3:
        var requested=_project_plane(pole_goal-a,axis,direction)
        if requested.dot(direction)>=-.05:direction=requested
    else:
        var previous=b-a-axis*(b-a).dot(axis)
        if previous.length()>.02 and previous.normalized().dot(direction)>.25:direction=previous.normalized()
    var elbow=axis*along+direction*sqrt(maxf(0.0,first*first-along*along))
    if not aim_upper(rig,c,a+elbow,locks):return false
    # Upper limits may constrain the target. Aim the hinge within its
    # anatomical plane toward the closest reachable goal.
    if c.leg and (position(rig,c.lower)-(a+elbow)).length()>.015:
        return aim_lower(rig,c,goal,locks)
    return _aim(rig,c.lower,c.tip,a+axis*distance-position(rig,c.lower))

static func set_world_rotation(rig: Skeleton3D,index: int,q: Quaternion) -> void:
    var parent=rig.get_bone_parent(index)
    var parent_basis=rig.global_basis.orthonormalized()
    if parent>=0:parent_basis=(parent_basis*rig.get_bone_global_pose(parent).basis).orthonormalized()
    rig.set_bone_pose_rotation(index,(parent_basis.inverse()*Basis(q)).orthonormalized().get_rotation_quaternion())
    rig.force_update_all_bone_transforms()

# Reconcile explicit world-space pins after a proposed drag. Pins can
# require changing the unlocked upstream limb angles, never their anchor.
static func reconcile(rig: Skeleton3D,locks: Dictionary,pins: Dictionary) -> bool:
    for iteration in range(3):
        for name in pins:
            var i=rig.find_bone(name)
            if i<0:return false
            var p=pins[name]
            var c=chain(rig,i)
            var goal=rig.to_local(Contact.point(p.position))
            if position(rig,i).distance_to(goal)>.001 and not c.is_empty():
                if i==c.tip:solve_tip(rig,c,goal,locks)
                elif i==c.lower:aim_upper(rig,c,goal,locks)
            if world(rig,i).distance_to(Contact.point(p.position))<=PIN_TOLERANCE:
                set_world_rotation(rig,i,Contact.rotation(p.rotation))
        if pins_match(rig,pins):return true
    return pins_match(rig,pins)

static func nearest_point_on_segment(p: Vector2,a: Vector2,b: Vector2) -> Vector2:
    var d=b-a
    if d.length_squared()<.001:return a
    return a+d*clampf((p-a).dot(d)/d.length_squared(),0,1)
