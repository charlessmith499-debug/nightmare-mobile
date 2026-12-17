#!/usr/bin/env python3
"""Trace untouched original camera functions to expose rejection stages.
Requires the original archived MediaPipe/OpenCV environment. Never overrides
the original gate, never counts pose loss as safe framing.
"""
import argparse
from collections import Counter
import json
from pathlib import Path
import sys
import linecache
import cv2
import mediapipe as mp
import numpy as np
from review_h3_background import detect
from h3_background_measurement import estimate_background
from measure_human_continuation import camera,geometry
from review_archived_camera import EXPECTED,PRIOR_SHA,digest

def trace_call(fn,*args):
    result={}
    old=sys.gettrace()
    def trace(frame,event,arg):
        if frame.f_code!=fn.__code__: return None
        if event=="return":
            vs=frame.f_locals
            result.update(
                accepted=arg is not None,
                return_line=frame.f_lineno,
                source=linecache.getline(frame.f_code.co_filename,frame.f_lineno).strip(),
                preceding_source=[linecache.getline(frame.f_code.co_filename,n).strip()
                                  for n in range(max(1,frame.f_lineno-4),frame.f_lineno) ],
            )
            for name in ("ka","kb","keep","good"):
                if name in vs: result[name+"_count"]=len(vs[name])
            for name in ("mask0","mask1","ma","mb"):
                if vs.get(name) is not None:
                    mask=vs[name]>0; h,w=mask.shape
                    result[name+"_coverage"]=float(mask.mean())
                    result[name+"_left_coverage"]=float(mask[:,:int(.4*w)].mean())
                    result[name+"_right_coverage"]=float(mask[:,int(.6*w):].mean())
            ins=vs.get("inliers")
            if ins is not None:
                result["inlier_count"]=int(ins.sum())
                result["inlier_fraction"]=float(ins.mean())
            for name in ("sx","sy","support"):
                if name in vs and len(vs[name]):
                    x=vs[name]
                    h,w=vs["a"].shape
                    result[name+"_span_pixels"]=np.ptp(x,axis=0).tolist()
                    result[name+"_left"]=int((x[:,0]<.4*w).sum())
                    result[name+"_right"]=int((x[:,0]>.6*w).sum())
        return trace
    try:
        sys.settrace(trace)
        val=fn(*args)
    finally:
        sys.settrace(old)
    return val,result

def main():
    p=argparse.ArgumentParser()
    p.add_argument("scenario",choices=["fixed","zoom"])
    p.add_argument("folder",type=Path)
    p.add_argument("output",type=Path)
    a=p.parse_args(); s=a.scenario; d=a.folder
    prior=d/"human-prior.png"; vid=d/f"{s}-challenge-baseline.avi"
    old=d/f"{s}-challenge-baseline-background.json"
    if digest(prior)!=PRIOR_SHA or (digest(vid),digest(old))!=EXPECTED[s]:
        raise ValueError("archive hash mismatch")
    seq=sorted((d/f"{s}-challenge-baseline-visual"/"baseline").glob("*.png"))
    if [f.name for f in seq]!=[f"{i:04}.png" for i in range(1,40)]:
        raise ValueError("archive frame mismatch")
    rows=[]; historical=json.loads(old.read_text())["frame_diagnostics"]
    im=cv2.imread(str(prior))
    with mp.solutions.pose.Pose(static_image_mode=True,model_complexity=1,
            min_detection_confidence=.5,enable_segmentation=True) as pose:
        rp,rm=detect(pose,im)
        for i,path in enumerate(seq):
            f=cv2.imread(str(path))
            if f is None or f.shape!=im.shape: raise ValueError("invalid frame")
            cp,cm=detect(pose,f)
            _,strict=trace_call(camera,im,f,geometry(rp),geometry(cp))
            _,supp=trace_call(estimate_background,im,f,rm,cm)
            hist=historical[i]
            rows.append({"frame":i+1,"strict":strict,"supplemental":supp,
                  "archived_acceptance_reproduced":strict["accepted"]==(hist["strict_background"] is not None)
                      and supp["accepted"]==(hist["supplemental_background"] is not None)})
    counts={key:dict(Counter(str(r[key]["return_line"])+": "+r[key]["source"] for r in rows))
            for key in ("strict","supplemental")}
    result={"scenario":s,"frames":len(rows),"reproduced_frames":sum(r["archived_acceptance_reproduced"] for r in rows),
            "return_stage_counts":counts,"release_approved":False,"frames_detail":rows}
    a.output.write_text(json.dumps(result,indent=2,allow_nan=False)+"\n")
    print(json.dumps({k:v for k,v in result.items() if k!="frames_detail"},indent=2))
    if result["reproduced_frames"]!=39:
        raise RuntimeError("archived acceptance did not fully reproduce; reasons are diagnostic only")

if __name__=="__main__": main()
