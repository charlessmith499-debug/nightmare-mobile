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
