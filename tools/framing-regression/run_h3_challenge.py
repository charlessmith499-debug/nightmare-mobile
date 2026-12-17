#!/usr/bin/env python3
"""Two preregistered human CPU challenge scenarios; experimental native anchor unchanged."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import sys

from render_h3_human_case import plan_case,verify_render
from audit_h3_paired_evidence import audit_pair,command_fingerprint,reference_fingerprints
from h3_challenge_policy import baseline_gate,zoom_pair_result
from compare_h3_background_evidence import compare

ROOT=Path(__file__).resolve().parent
REQUESTED=39
TIMEOUT=9000
ACTION=("The same woman in <Picture 1> continues from the supplied starting frame. "
        "She takes one decisive step toward screen-left across the pink exercise mat, "
        "lowers the large exercise ball from overhead toward her chest while turning her torso slightly, "
        "then plants both feet. Preserve the woman, outfit, ball, and outdoor setting. ")
CAMERA={
    "fixed":"Stationary tripod camera, no pan, tilt, roll, tracking or zoom. Keep her whole body and both feet inside the frame; the background stays fixed.",
    "zoom":"A smooth optical zoom in by approximately ten percent throughout the shot, centered on the frame. No pan, tilt, roll or tracking; retain her whole body and both feet in view.",
}


def plan_challenge(scenario,mode,cli,width=256,height=384):
    if scenario not in CAMERA or mode not in ("baseline","corrected"):
        raise ValueError("invalid challenge scenario/mode")
    _,_,argv=plan_case(scenario+"-"+mode,cli,width,height)
    name=scenario+"-challenge-"+mode
    argv[argv.index("--video-frames")+1]=str(REQUESTED)
    argv[argv.index("-p")+1]=ACTION+CAMERA[scenario]+" <lora:fusion:1>"
    argv[argv.index("-o")+1]=f"cpu-evidence/{name}.avi"
    return name,argv


def run(cmd,**kwargs):
    return subprocess.run(cmd,check=True,**kwargs)


def read(path):
    return json.loads(path.read_text())


def write(path,data):
    path.write_text(json.dumps(data,indent=2,allow_nan=False)+"\n")


def strict_measure(prior,frames_dir,expected):
    import cv2
    import mediapipe as mp
    from measure_human_continuation import evaluate
    im=cv2.imread(str(prior))
    frames=[cv2.imread(str(p)) for p in sorted(frames_dir.glob("*.png"))]
    if im is None or len(frames)!=expected or any(f is None or f.shape!=im.shape for f in frames):
        raise ValueError("invalid challenge input or decoded frames")
    with mp.solutions.pose.Pose(static_image_mode=True,model_complexity=1,min_detection_confidence=.5) as pose:
        return evaluate(pose,im,frames,expected)


def main():
    p=argparse.ArgumentParser()
    p.add_argument("--scenario",required=True,choices=tuple(CAMERA))
    p.add_argument("--mode",required=True,choices=("baseline","corrected"))
    p.add_argument("--cli",required=True,type=Path)
    a=p.parse_args()
    from review_h3_pair_visual import exact_archived_inputs
    out=Path("cpu-evidence")
    prior=out/"human-prior.png"
    ref=out/"human-reference.png"
    name,argv=plan_challenge(a.scenario,a.mode,a.cli)
    baseline=a.scenario+"-challenge-baseline"
    corrected=a.scenario+"-challenge-corrected"
    gatefile=out/(a.scenario+"-challenge-gate.json")
    if a.mode=="corrected":
        g=read(gatefile)
        if g["run_corrected"] is not True or g["scenario"]!=a.scenario:
            raise ValueError("baseline did not establish an informative camera challenge")
        base=verify_render(out,baseline,256,384,REQUESTED)
        if base["actual_frames"]!=g["actual_frames"]:
            raise ValueError("baseline gate does not match verified decoded length")
    os.environ["NM_H3_CLIPPROJ"]=str(Path("weights/clipproj.safetensors").resolve())
    run([sys.executable,str(ROOT/"measure_cpu_inference.py"),"--report",str(out/(name+".json")),
         "--timeout",str(TIMEOUT),"--heartbeat-seconds","60","--"]+argv)
    native=verify_render(out,name,256,384,REQUESTED,a.mode=="corrected")
    write(out/(name+"-decoded.json"),native)
    frames=native["actual_frames"]
    timing=read(out/(name+".json"))
    expected=command_fingerprint(argv)
    expected["input_images"]=reference_fingerprints(argv)
    if expected!=timing["command_fingerprint"] or any(not r["sha256"] for r in expected["input_images"]):
        raise ValueError("rendered command/input fingerprints do not match preregistered plan")
    visual=out/(name+"-visual")
    if a.mode=="baseline":
        run([sys.executable,str(ROOT/"review_h3_pair_visual.py"),"--directory",str(out),
             "--output",str(visual),"--prior",str(prior),"--reference",str(ref),"--baseline",baseline,
             "--width","256","--height","384","--requested",str(REQUESTED),"--baseline-only"])
        decoded=visual/"baseline"
        strict=strict_measure(prior,decoded,frames)
        write(out/(name+"-strict-metrics.json"),strict)
        supplemental=out/(name+"-background.json")
        run([sys.executable,str(ROOT/"review_h3_background.py"),"--reference",str(prior),
             "--frames-dir",str(decoded),"--frames",str(frames),"--report",str(supplemental)])
        gate=baseline_gate(a.scenario,strict,read(supplemental),frames)
        write(gatefile,gate)
        print(json.dumps(gate,indent=2))
    else:
        if frames!=base["actual_frames"]:
            raise ValueError("paired clips have different actual frame counts")
        audit=audit_pair(out,baseline,corrected,(256,384,frames),24)
        if not audit["paired_comparison_admissible"] or not exact_archived_inputs(audit,prior,ref):
            raise ValueError("pair native execution or input parity failed")
        write(out/(a.scenario+"-challenge-native-audit.json"),audit)
        run([sys.executable,str(ROOT/"review_h3_pair_visual.py"),"--directory",str(out),
             "--output",str(visual),"--prior",str(prior),"--reference",str(ref),
             "--baseline",baseline,"--corrected",corrected,"--width","256","--height","384","--requested",str(REQUESTED)])
        run([sys.executable,str(ROOT/"measure_human_continuation.py"),"--prior",str(prior),
             "--baseline",str(out/(baseline+".avi")),"--corrected",str(out/(corrected+".avi")),
             "--scenario",a.scenario,"--frames",str(frames),"--report",str(out/(a.scenario+"-challenge-strict-comparison.json"))])
        supplemental=out/(name+"-background.json")
        run([sys.executable,str(ROOT/"review_h3_background.py"),"--reference",str(prior),
             "--frames-dir",str(visual/"corrected"),"--frames",str(frames),"--report",str(supplemental)])
        b,c=read(out/(baseline+"-background.json")),read(supplemental)
        matched=compare(b,c,frames)
        if a.scenario=="zoom":
            result=zoom_pair_result(b,c,matched,frames)
            result["matched_frame_indices"]=matched["matched_frame_indices"]
        else:
            result=matched
        write(out/(a.scenario+"-challenge-paired-background.json"),result)
        print(json.dumps(result,indent=2))
    print("CPU diagnostic checkpoint complete. Package release approval remains false.")


if __name__=="__main__":
    main()
