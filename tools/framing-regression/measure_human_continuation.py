#!/usr/bin/env python3
"""CPU experiment only. Diagnostic measurements, not a release gate."""
import argparse
import json
from pathlib import Path
import cv2
import mediapipe as mp
import numpy as np
from human_motion_metrics import (camera_transform_metrics, joint_angle_changes,
                                  expanded_camera_diagnostic)

# MediaPipe pose indices; head proxy, shoulders, elbows, wrists, hips, knees, ankles, heels, feet.
BODY = [0,11,12,13,14,15,16,23,24,25,26,27,28,29,30,31,32]
TORSO = [11,12,23,24]
LIMBS = [13,14,15,16,25,26,27,28]

def pose_frame(pose, frame):
    result = pose.process(cv2.cvtColor(frame, cv2.COLOR_BGR2RGB))
    if not result.pose_landmarks:
        return None
    a = np.array([[p.x,p.y,p.visibility] for p in result.pose_landmarks.landmark])
    return a

def geometry(a):
    if a is None or not np.isfinite(a).all():
        return {"detected":False,"full_body":False,"edge":None,"missing_landmarks":BODY.copy()}
    good = a[BODY,2] >= .5
    pts = a[BODY,:2][good]
    torso_ok = bool(np.all(a[TORSO,2] >= .5))
    if not torso_ok or len(pts) < 4:
        return {"detected":False,"full_body":False,"edge":None,"missing_landmarks":[i for i in BODY if a[i,2] < .5]}
    lo,hi = pts.min(axis=0),pts.max(axis=0)
    center = a[TORSO,:2].mean(axis=0)
    scale = float(np.linalg.norm(a[[11,12],:2].mean(axis=0)-a[[23,24],:2].mean(axis=0)))
    full = bool(good.all())
    edge = bool(np.any(lo < .03) or np.any(hi > .97))
    return {"detected":True,"full_body":full,"edge":edge,"center":center.tolist(),
            "bbox":[*lo.tolist(),*hi.tolist()],"torso_scale":scale,
            "visible_landmarks":int(good.sum()),
            "missing_landmarks":[i for i,ok in zip(BODY,good) if not ok]}

def articulation(a,b):
    if a is None or b is None:
        return None
    ga,gb=geometry(a),geometry(b)
    if not ga["detected"] or not gb["detected"] or min(ga["torso_scale"],gb["torso_scale"]) < .03:
        return None
    good=(a[LIMBS,2]>=.5)&(b[LIMBS,2]>=.5)
    if good.sum()<4:
        return None
    pa=(a[LIMBS,:2]-ga["center"])/ga["torso_scale"]
    pb=(b[LIMBS,:2]-gb["center"])/gb["torso_scale"]
    return float(np.linalg.norm(pa[good]-pb[good],axis=1).mean())

def mask_background(gray,g):
    if not g.get("full_body") or g.get("edge"):
        return None
    h,w=gray.shape
    x0,y0,x1,y1=g["bbox"]
    mask=np.full((h,w),255,np.uint8)
    cv2.rectangle(mask,(max(0,int((x0-.08)*w)),max(0,int((y0-.08)*h))),
                  (min(w-1,int((x1+.08)*w)),min(h-1,int((y1+.08)*h))),0,-1)
    return mask

def camera(a,b,ga,gb):
    a=cv2.cvtColor(a,cv2.COLOR_BGR2GRAY)
    b=cv2.cvtColor(b,cv2.COLOR_BGR2GRAY)
    ma,mb=mask_background(a,ga),mask_background(b,gb)
    if ma is None or mb is None:
        return None
    orb=cv2.ORB_create(nfeatures=1000,edgeThreshold=12,fastThreshold=8)
    ka,da=orb.detectAndCompute(a,ma)
    kb,db=orb.detectAndCompute(b,mb)
    if da is None or db is None:
        return None
    pairs=cv2.BFMatcher(cv2.NORM_HAMMING).knnMatch(da,db,k=2)
    good=[p[0] for p in pairs if len(p)==2 and p[0].distance < .75*p[1].distance]
    if len(good)<12:
        return None
    x=np.float32([ka[m.queryIdx].pt for m in good])
    y=np.float32([kb[m.trainIdx].pt for m in good])
    mat,inliers=cv2.estimateAffinePartial2D(x,y,method=cv2.RANSAC,ransacReprojThreshold=2.5)
    if mat is None or inliers is None or inliers.sum()<10 or inliers.mean()<.5:
        return None
    h,w=a.shape
    support=x[inliers.ravel().astype(bool)]
    if np.ptp(support[:,0])<.25*w or np.ptp(support[:,1])<.15*h:
        return None
    return {**camera_transform_metrics(mat,w,h),
            "inliers":int(inliers.sum()),"match_count":len(good)}

def read_video(path):
    cap=cv2.VideoCapture(str(path))
    frames=[]
    while True:
        ok,f=cap.read()
        if not ok: break
        frames.append(f)
    cap.release()
    if not frames: raise ValueError(f"No frames: {path}")
    return frames

def evaluate(pose,prior,frames,expected):
    p0=pose_frame(pose,prior)
    g0=geometry(p0)
    rows=[]
    h,w=prior.shape[:2]
    prev=prior
    for i,f in enumerate(frames):
        a=pose_frame(pose,f)
        g=geometry(a)
        angle_changes=joint_angle_changes(p0,a,w,h)
        rows.append({"frame":i,**g,"camera":camera(prior,f,g0,g),
                     "articulation_vs_prior":articulation(p0,a),
                     "joint_angle_changes_degrees":angle_changes,
                     "pixel_mae_vs_prior":float(np.abs(f.astype(float)-prior).mean()),
                     "pixel_mae_vs_previous":float(np.abs(f.astype(float)-prev).mean())})
        prev=f
    cam=[r["camera"] for r in rows if r["camera"] is not None]
    motions=[r["articulation_vs_prior"] for r in rows if r["articulation_vs_prior"] is not None]
    centers=[np.linalg.norm(np.array(r["center"])-g0["center"]) for r in rows
             if r["detected"] and g0["detected"]]
    return {"expected_frames":expected,"decoded_frames":len(frames),
            "prior_geometry":g0,"full_body_fraction":sum(r["full_body"] for r in rows)/len(rows),
            "detected_fraction":sum(r["detected"] for r in rows)/len(rows),
            "edge_fraction":sum(r["edge"] is True for r in rows)/len(rows),
            "camera_coverage":len(cam)/len(rows),
            "peak_camera_shift":max((c["shift_magnitude"] for c in cam),default=None),
            "peak_frame_displacement":max((c["max_frame_displacement"] for c in cam),default=None),
            "peak_abs_camera_roll_degrees":max((abs(c["roll_degrees"]) for c in cam),default=None),
            "camera_scale_min":min((c["scale"] for c in cam),default=None),
            "camera_scale_max":max((c["scale"] for c in cam),default=None),
            "endpoint_camera":rows[-1]["camera"],
            "peak_subject_displacement":float(max(centers)) if centers else None,
            "articulation_coverage":len(motions)/len(rows),
            "peak_articulation":max(motions,default=None),
            "joint_angle_coverage":sum(len(r["joint_angle_changes_degrees"])>=2 for r in rows)/len(rows),
            "peak_joint_angle_change_degrees":max((v for r in rows for v in r["joint_angle_changes_degrees"].values()),default=None),
            "opening_mae":rows[0]["pixel_mae_vs_prior"],
            "endpoint_mae":rows[-1]["pixel_mae_vs_prior"],
            "frames":rows}

def verdict(b,c,scenario):
    # Conservative provisional thresholds. No classification of missing evidence as success.
    if any(x["decoded_frames"]!=x["expected_frames"] or not x["prior_geometry"]["full_body"]
           or x["prior_geometry"]["edge"] or min(x["camera_coverage"],x["articulation_coverage"])<.7
           or x["endpoint_camera"] is None for x in (b,c)):
        return "INCONCLUSIVE: insufficient frames, reliable pose or background features"
    if min(b["peak_articulation"],c["peak_articulation"])<.08:
        return "INCONCLUSIVE: intended body motion not demonstrated"
    if c["full_body_fraction"]<.9 or c["edge_fraction"]>0:
        return "FAIL: corrected clip loses full-body framing"
    if c["peak_articulation"] < .75*b["peak_articulation"]:
        return "FAIL: correction suppresses body articulation"
    if scenario=="zoom":
        if b["endpoint_camera"]["scale"]<1.05:
            return "INCONCLUSIVE: baseline did not demonstrate requested zoom"
        if c["endpoint_camera"]["scale"]<1.05 or c["endpoint_camera"]["scale"]-1<.75*(b["endpoint_camera"]["scale"]-1):
            return "FAIL: corrected clip suppresses requested zoom"
        return "CANDIDATE: intended zoom retained; manual action review required"
    if b["peak_camera_shift"]<.04:
        return "INCONCLUSIVE: baseline did not demonstrate camera drift"
    if c["peak_camera_shift"]>.8*b["peak_camera_shift"]:
        return "FAIL: no meaningful background-drift reduction"
    return "CANDIDATE: reduced background drift; manual action review required"

def main():
    p=argparse.ArgumentParser()
    p.add_argument("--prior",required=True)
    p.add_argument("--baseline")
    p.add_argument("--corrected")
    p.add_argument("--scenario",choices=["fixed","zoom"],default="fixed")
    p.add_argument("--frames",type=int,default=17)
    p.add_argument("--report",required=True)
    p.add_argument("--preflight",action="store_true")
    a=p.parse_args()
    prior=cv2.imread(a.prior)
    if prior is None: raise ValueError("Unreadable prior")
    with mp.solutions.pose.Pose(static_image_mode=True,model_complexity=1,min_detection_confidence=.5) as pose:
        if a.preflight:
            g=geometry(pose_frame(pose,prior))
            g["background_self_match"] = camera(prior,prior,g,g)
            Path(a.report).write_text(json.dumps(g,indent=2,allow_nan=False))
            if not g["full_body"] or g["edge"]:
                raise SystemExit("Fixture does not have reliable full-body pose")
            if g["background_self_match"] is None:
                raise SystemExit("Fixture has insufficient independent background features")
            return
        b=evaluate(pose,prior,read_video(a.baseline),a.frames)
        c=evaluate(pose,prior,read_video(a.corrected),a.frames)
    report={"scenario":a.scenario,"baseline":b,"corrected":c,
            "diagnostic_verdict":verdict(b,c,a.scenario),
            "expanded_camera_diagnostic":expanded_camera_diagnostic(b,c,a.scenario),
            "release_approved":False,
            "limitations":"Single-subject pose proxy, projected joint angles, and background affine estimate; not identity, action, or Android validation. Both diagnostic verdicts and manual review must be considered together."}
    Path(a.report).write_text(json.dumps(report,indent=2,allow_nan=False))
    print(report["diagnostic_verdict"])

if __name__=="__main__":
    main()
