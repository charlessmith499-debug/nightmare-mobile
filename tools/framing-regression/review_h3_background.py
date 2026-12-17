#!/usr/bin/env python3
"""Offline supplementary measurement of archived frames. No model or APK builds."""
import argparse
import json
from pathlib import Path
import cv2
import mediapipe as mp
import numpy as np
from h3_background_measurement import background_mask, estimate_background, agreement
from measure_human_continuation import camera, geometry


def detect(pose, frame):
    r = pose.process(cv2.cvtColor(frame, cv2.COLOR_BGR2RGB))
    coords = None if not r.pose_landmarks else np.array(
        [[p.x,p.y,p.visibility] for p in r.pose_landmarks.landmark])
    return coords, background_mask(coords,r.segmentation_mask,frame.shape[:2])


def main():
    p=argparse.ArgumentParser()
    p.add_argument("--reference",type=Path,required=True)
    p.add_argument("--frames-dir",type=Path,required=True)
    p.add_argument("--frames",type=int,required=True)
    p.add_argument("--report",type=Path,required=True)
    a=p.parse_args()
    ref=cv2.imread(str(a.reference))
    paths=sorted(a.frames_dir.glob("*.png"))
    frames=[cv2.imread(str(f)) for f in paths]
    if ref is None or len(frames)!=a.frames or any(f is None or f.shape!=ref.shape for f in frames):
        raise ValueError("archive dimensions or frame count mismatch")
    rows=[]
    with mp.solutions.pose.Pose(static_image_mode=True,model_complexity=1,
            min_detection_confidence=.5,enable_segmentation=True) as pose:
        ref_pose,ref_mask=detect(pose,ref)
        rg=geometry(ref_pose)
        for i,f in enumerate(frames):
            landmarks,mask=detect(pose,f)
            g=geometry(landmarks)
            strict=camera(ref,f,rg,g)
            alternative=estimate_background(ref,f,ref_mask,mask)
            rows.append({"frame":i+1,"full_body_gate":g["full_body"],
                         "missing_landmarks":g["missing_landmarks"],"edge":g["edge"],
                         "eligible_background_fraction":float((mask>0).mean()) if mask is not None else None,
                         "strict_background":strict,"supplemental_background":alternative,
                         "transform_agreement":agreement(strict,alternative)})
    both=[r["transform_agreement"] for r in rows if r["transform_agreement"] is not None]
    usable=[r for r in rows if r["supplemental_background"] is not None]
    report={
        "frames":len(rows),"strict_camera_frames":sum(r["strict_background"] is not None for r in rows),
        "supplemental_camera_frames":len(usable),
        "supplemental_only_frames":sum(r["strict_background"] is None for r in usable),
        "overlapping_frames":len(both),"agreement_frames":sum(both),
        "supplemental_peak_frame_displacement":max((r["supplemental_background"]["max_frame_displacement"] for r in usable),default=None),
        "supplemental_endpoint":rows[-1]["supplemental_background"],
        "human_anchor_activation_verified":False,
        "release_approved":False,
        "limitations":"Single-subject supplementary diagnostics only; camera estimates can be unavailable or contaminated by undetected foreground. Does not override body visibility or paired experiment gates.",
        "frame_diagnostics":rows}
    a.report.parent.mkdir(parents=True,exist_ok=True)
    a.report.write_text(json.dumps(report,indent=2,allow_nan=False)+"\n")
    print(json.dumps({k:v for k,v in report.items() if k!="frame_diagnostics"},indent=2))


if __name__=="__main__":
    main()
