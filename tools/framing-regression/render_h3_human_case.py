#!/usr/bin/env python3
"""One public-fixture CPU render per workflow step; never creates an APK."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import sys

from audit_h3_paired_evidence import audit_media, audit_pair

ROOT = Path(__file__).resolve().parent
CASES = ("prior", "fixed-baseline", "fixed-corrected", "zoom-baseline", "zoom-corrected")
START_PROMPT = ("Full-body view of the woman from <Picture 1> beginning a slow controlled "
                "arm movement. Stationary camera, head and both feet fully visible. <lora:fusion:1>")
BODY_PROMPT = ("The woman from <Picture 1> continues the exercise by gently bending both elbows "
               "and lowering her hands slightly, then returning toward the starting pose. "
               "Her feet stay planted. ")
CAMERA_PROMPTS = {
    "fixed": "Keep camera position and background fixed; her head and both feet remain fully in frame.",
    "zoom": "Camera gently zooms toward her by about ten percent while retaining her full body and both feet in view.",
}


def plan_case(case, cli, width, height):
    if case not in CASES or (width,height) not in ((256,384),(384,256)):
        raise ValueError("invalid render case or image dimensions")
    common = [str(cli),"-M","vid_gen","--diffusion-model","weights/dit.gguf",
              "--vae","weights/vae.gguf","--audio-vae","weights/audio_vae.safetensors",
              "--llm","weights/llm.gguf","--llm_vision","weights/llm_vision.gguf",
              "--lora-model-dir","weights","-r","cpu-evidence/human-reference.png",
              "--cfg-scale","1","--mmap","--vae-tiling","--threads","4",
              "--sampling-method","euler","--flow-shift","12","--steps","4",
              "--seed","1234","-W",str(width),"-H",str(height),"--fps","24"]
    if case=="prior":
        name,frames,prompt,extra="human-probe",9,START_PROMPT,[]
    else:
        scenario,mode=case.split("-")
        name,frames=case,17
        prompt=BODY_PROMPT+CAMERA_PROMPTS[scenario]+" <lora:fusion:1>"
        extra=["-i","cpu-evidence/human-prior.png"]
        if mode=="corrected":
            extra+=["--extra-sample-args","nm_h3_continuation_anchor=1"]
    argv=common+["--video-frames",str(frames),"-p",prompt]+extra+["-o",f"cpu-evidence/{name}.avi"]
    return name,frames,argv


def run(cmd, **kwargs):
    return subprocess.run(cmd, check=True, **kwargs)


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument("--case",required=True,choices=CASES)
    parser.add_argument("--cli",required=True,type=Path)
    args=parser.parse_args()
    import cv2  # only the actual runner requires OpenCV
    evidence=Path("cpu-evidence")
    ref=evidence/"human-reference.png"
    image=cv2.imread(str(ref))
    if image is None:
        raise ValueError("unreadable preflight reference")
    height,width=image.shape[:2]
    name,frames,argv=plan_case(args.case,args.cli,width,height)
    if args.case!="prior" and not (evidence/"human-prior.png").is_file():
        raise ValueError("prior frame missing; refusing an unpaired continuation")
    os.environ["NM_H3_CLIPPROJ"]=str(Path("weights/clipproj.safetensors").resolve())
    run([sys.executable,str(ROOT/"measure_cpu_inference.py"),
         "--report",str(evidence/(name+".json")),"--timeout","3600","--"]+argv)
    media=evidence/(name+".avi")
    with (evidence/(name+"-media.json")).open("w") as f:
        run(["ffprobe","-v","error","-show_streams","-show_format","-of","json",str(media)],stdout=f)
    decoded=audit_media(media,(width,height,frames),24)
    (evidence/(name+"-decoded.json")).write_text(json.dumps(decoded,indent=2)+"\n")
    measure=ROOT/"measure_human_continuation.py"
    if args.case=="prior":
        prior=evidence/"human-prior.png"
        run(["ffmpeg","-y","-v","error","-i",str(media),"-vf",f"select=eq(n\\,{frames-1})","-frames:v","1",str(prior)])
        run([sys.executable,str(measure),"--prior",str(prior),"--preflight","--report",str(evidence/"prior-pose.json")])
    elif args.case.endswith("-corrected"):
        scenario=args.case.split("-")[0]
        baseline,corrected=f"{scenario}-baseline",f"{scenario}-corrected"
        record=audit_pair(evidence,baseline,corrected,(width,height,frames),24)
        (evidence/(scenario+"-strict-audit.json")).write_text(json.dumps(record,indent=2)+"\n")
        if not record["paired_comparison_admissible"]:
            raise ValueError("native anchor/media or identical-input audit failed")
        run([sys.executable,str(measure),"--prior",str(evidence/"human-prior.png"),
             "--baseline",str(evidence/(baseline+".avi")),"--corrected",str(media),
             "--scenario",scenario,"--frames",str(frames),
             "--report",str(evidence/(scenario+"-comparison.json"))])
    print("Diagnostic checkpoint saved; release approval remains false.")


if __name__=="__main__":
    main()
