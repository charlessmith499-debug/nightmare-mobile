extends RefCounted
## Deterministic, non-destructive planning for two-actor spin-out / return choreography.
## Produces editable timeline notes and root-motion targets; does not mutate scene data.
const MAX_ROTATIONS=8

static func plan_spin_pair(lead_id: String, follow_id: String, outbound: int, inbound: int, handhold: String="lead_left_follow_right") -> Dictionary:
    if lead_id.is_empty() or follow_id.is_empty() or lead_id==follow_id:
        return {"error":"Select two different actors."}
    if outbound<1 or inbound<1 or outbound>MAX_ROTATIONS or inbound>MAX_ROTATIONS:
        return {"error":"Rotation count must be between 1 and 8 in each direction."}
    if handhold not in ["lead_left_follow_right","lead_right_follow_left"]:
        return {"error":"Unsupported handhold."}
    var phases: Array[Dictionary]=[]
    var total=outbound+inbound
    for index in range(total):
        var outgoing=index<outbound
        var ordinal=index+1 if outgoing else index-outbound+1
        var direction=1 if outgoing else -1
        phases.append({
            "phase":"outbound" if outgoing else "return",
            "ordinal":ordinal,
            "lead_actor":lead_id,
            "follow_actor":follow_id,
            "handhold":handhold,
            "rotation_degrees":360*direction,
            "cumulative_rotation_degrees":360*(index+1) if outgoing else 360*(outbound-(index-outbound+1)),
            "contact_required":true,
            "weight_transfer_required":true,
            "note":"Outbound rotation %d/%d; maintain %s contact, balanced footwork and full-body framing." % [ordinal,outbound,handhold] if outgoing else "Return rotation %d/%d; maintain %s contact, reverse travel and full-body framing." % [ordinal,inbound,handhold]
        })
    return {"lead_actor":lead_id,"follow_actor":follow_id,"handhold":handhold,"phases":phases,"total_rotations":total}

static func assign_frames(plan: Dictionary, first_frame: int, last_frame: int) -> Dictionary:
    if plan.has("error"):return plan
    var phases: Array=plan.get("phases",[])
    if phases.is_empty() or first_frame<1 or last_frame>54 or last_frame<first_frame:
        return {"error":"Invalid keyframe range."}
    if last_frame-first_frame+1<phases.size():
        return {"error":"Not enough unique frames for all rotations; split into more shots."}
    var assigned=[]
    for i in range(phases.size()):
        var phase=phases[i].duplicate(true)
        phase["frame"]=first_frame+int(floor(float(i)*(last_frame-first_frame+1)/phases.size()))
        assigned.append(phase)
    return {"phases":assigned,"lead_actor":plan.lead_actor,"follow_actor":plan.follow_actor,"handhold":plan.handhold}

## Preview root trajectories in independent snapshot copies. Never changes bone poses,
## joint locks, actor identities, references, furniture or the input scene.
## A guide still needs manual review for hand contact and realistic weight transfer.
static func preview_root_keyframes(scene: Dictionary, assigned: Dictionary) -> Dictionary:
    if assigned.has("error"):return assigned
    if not scene.get("items") is Array or not assigned.get("phases") is Array:
        return {"error":"Missing scene items or choreography phases."}
    var lead_id=str(assigned.get("lead_actor",""))
    var follow_id=str(assigned.get("follow_actor",""))
    var lead={}
    var follow={}
    for item in scene.items:
        if not item is Dictionary:continue
        if str(item.get("id",""))==lead_id:lead=item
        if str(item.get("id",""))==follow_id:follow=item
    if lead.is_empty() or follow.is_empty() or lead.get("kind")!="actor" or follow.get("kind")!="actor":
        return {"error":"Both choreography participants must be actors in the scene."}
    if not lead.get("position") is Array or not follow.get("position") is Array or lead.position.size()!=3 or follow.position.size()!=3:
        return {"error":"Both actors need 3D root positions."}
    var lead_origin=Vector3(float(lead.position[0]),float(lead.position[1]),float(lead.position[2]))
    var follow_origin=Vector3(float(follow.position[0]),float(follow.position[1]),float(follow.position[2]))
    var separation=follow_origin-lead_origin
    if separation.length_squared()<0.01:
        return {"error":"Actors are too close together for a visible spin orbit. Separate them before previewing."}
    var phase_count=assigned.phases.size()
    if phase_count==0:return {"error":"No choreography phases."}
    var results=[]
    var previous_frame=0
    for i in range(phase_count):
        var phase=assigned.phases[i]
        if not phase is Dictionary or not phase.has("frame") or not phase.has("cumulative_rotation_degrees"):
            return {"error":"Invalid phase record."}
        var frame=int(phase.frame)
        if frame<1 or frame>54:return {"error":"Phase frame outside shot."}
        if frame<=previous_frame:return {"error":"Choreography frames must increase without duplicates."}
        previous_frame=frame
        var angle=deg_to_rad(float(phase.cumulative_rotation_degrees))
        # Outbound spins travel away from the lead; return spins draw back in.
        # Keep the starting separation at the final pose to preserve continuity.
        var travel=clampf(float(phase.get("travel_fraction",0.0)),0.0,1.0)
        var orbit=separation.rotated(Vector3.UP,angle)*(1.0+0.4*travel)
        var snapshot=scene.duplicate(true)
        for item in snapshot.items:
            if str(item.get("id",""))!=follow_id:continue
            var destination=lead_origin+orbit
            item["position"]=[destination.x,destination.y,destination.z]
            var rotations=item.get("rotation",[0.0,0.0,0.0])
            if rotations is Array and rotations.size()==3:
                item["rotation"]=[rotations[0],float(rotations[1])+float(phase.cumulative_rotation_degrees),rotations[2]]
        results.append({"frame":frame,"scene":snapshot,"note":str(phase.get("note","")),"guide":"","requires_contact_review":true})
    return {"keyframes":results,"warning":"Root-motion previews only. Verify hand contact, footwork and joint poses before export."}

## Four distinct root positions per revolution prevent a 360-degree alias:
## one snapshot per complete revolution would otherwise look motionless.
static func expand_rotation_samples(plan: Dictionary, first_frame: int=1, last_frame: int=54) -> Dictionary:
    if plan.has("error"):return plan
    var phases: Array=plan.get("phases",[])
    if phases.is_empty() or first_frame<1 or last_frame>54 or last_frame<first_frame:
        return {"error":"Invalid rotation sampling range."}
    var sample_count=phases.size()*4
    if last_frame-first_frame+1<sample_count:
        return {"error":"Insufficient frames for quarter-turn samples. Split the choreography across shots."}
    var expanded=[]
    var cumulative=0.0
    var outbound_count=0
    for phase in phases:
        if str(phase.get("phase",""))=="outbound":outbound_count+=1
    var return_count=phases.size()-outbound_count
    if outbound_count==0 or return_count==0:
        return {"error":"Both outbound and return phases are required."}
    var outward_progress=0
    var inward_progress=0
    for phase in phases:
        var step=float(phase.get("rotation_degrees",0))/4.0
        for quarter in range(4):
            cumulative+=step
            var fraction=0.0
            if str(phase.get("phase",""))=="outbound":
                outward_progress+=1
                fraction=float(outward_progress)/float(outbound_count*4)
            else:
                inward_progress+=1
                fraction=1.0-float(inward_progress)/float(return_count*4)
            expanded.append({
                "phase":phase.get("phase",""),
                "ordinal":phase.get("ordinal",0),
                "lead_actor":plan.lead_actor,
                "follow_actor":plan.follow_actor,
                "handhold":plan.handhold,
                "cumulative_rotation_degrees":cumulative,
                "travel_fraction":fraction,
                "contact_required":true,
                "weight_transfer_required":true,
                "note":str(phase.get("note",""))+" Quarter "+str(quarter+1)+"/4."
            })
    for i in range(expanded.size()):
        expanded[i]["frame"]=first_frame+int(floor(float(i)*(last_frame-first_frame+1)/expanded.size()))
    return {"phases":expanded,"lead_actor":plan.lead_actor,"follow_actor":plan.follow_actor,"handhold":plan.handhold}

## Split rotation phases into export-safe shot groups without discarding phases.
## Each group reserves start/end guides; continuous follow-on shots inherit
## their start guide, leaving up to three new guides (end plus intermediates).
## This is planning metadata only, not automatic H3 rendering.
static func partition_for_guide_budget(plan: Dictionary, max_guides: int=4, motion_context: bool=false) -> Dictionary:
    if plan.has("error"):return plan
    var phases: Array=plan.get("phases",[])
    if phases.is_empty() or max_guides<2:
        return {"error":"Invalid choreography or guide budget."}
    var groups=[]
    var cursor=0
    while cursor<phases.size():
        var continuation=not groups.is_empty()
        var history=2 if motion_context and continuation else 0
        var inherited_start=1 if continuation else 0
        var capacity=max_guides-history-2+inherited_start
        if capacity<1:
            return {"error":"Motion context leaves no room for intermediate choreography guides."}
        var count=min(capacity,phases.size()-cursor)
        var chunk=[]
        for i in range(cursor,cursor+count):
            chunk.append(phases[i].duplicate(true))
        var timed_guides=count+2-inherited_start
        groups.append({"phases":chunk,"continuous":continuation,"timed_guides":timed_guides,"motion_history":history,"total_guides":timed_guides+history,"start_phase_index":cursor,"end_phase_index":cursor+count-1})
        cursor+=count
    return {"groups":groups,"total_phases":phases.size(),"max_guides":max_guides,"motion_context":motion_context}
