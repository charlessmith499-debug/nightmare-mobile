#!/usr/bin/env python3
"""Re-review the known 39-frame challenge control videos, without rendering.
Rectangles are fixture-specific reviewer annotations in decoded image pixels.
They are not a generic automatic mask or an APK gate. No interpolation.
"""
import argparse,json,hashlib,subprocess
from pathlib import Path
import numpy as np
from PIL import Image,ImageDraw
from h3_camera_patch_audit import luminance,mask_from_boxes,estimate

EXPECTED={
 "fixed": ("e3dc7e618da00c62e25ac44437292df58770c54bdd6100c1d55029931b770868","ca9d6b53547328ad58c4c6aba527ddaffa3fea10cca4ad4e93ff4b7800bf26eb"),
 "zoom": ("1afa8bb16988955b6463c0db24eaf5c117cb8a45fe92666074e7122d3700b6ad","d654c50210add1b9d88dc1c6f11596ac039167589797b9d2a20e8ffa7e4ae03c"),
}
PRIOR_SHA="933d74539cbcf6123cbc584ce4c1a8e7483377b88ce7bfab03d2a661aa7ef7fd"
PRIOR_BOXES=[(0,0,78,219),(170,0,256,229)]
# Conservative, coarse regions chosen from all-frame visual review of the
# exercise-ball fixture. At intermediate motion, leave only a narrow left
# strip rather than following the prop. The right region expands only once
# both person and prop have moved left.
def boxes(scenario,i):
    if scenario=="fixed":
        if i<=15: return [(0,0,69,219),(184,0,256,235)]
        if i<=26: return [(0,0,30,219),(184,0,256,235)]
        return [(0,0,67,78),(170,0,256,235)]
    if scenario=="zoom":
        if i<=19: return [(0,0,65,219),(196,0,256,235)]
        if i<=26: return [(0,0,28,210),(184,0,256,235)]
        return [(0,0,65,62),(169,0,256,235)]
    raise ValueError("unexpected scenario")

def digest(p):
    return hashlib.sha256(p.read_bytes()).hexdigest()

def audit(folder,scenario,out,only=None):
    prior=folder/"human-prior.png"; video=folder/f"{scenario}-challenge-baseline.avi"
    report=folder/f"{scenario}-challenge-baseline-background.json"
    if digest(prior)!=PRIOR_SHA or (digest(video),digest(report))!=EXPECTED[scenario]:
        raise ValueError("archive hash mismatch")
    a=np.array(Image.open(prior).convert("RGB"))
    if a.shape!=(384,256,3): raise ValueError("unexpected prior resolution")
    media=json.loads(subprocess.check_output(["ffprobe","-v","error","-select_streams","v:0","-show_entries","stream=width,height","-of","json",str(video)]))
    s=media["streams"][0]
    if (s["width"],s["height"])!=(256,384): raise ValueError("unexpected video resolution")
    raw=subprocess.check_output(["ffmpeg","-v","error","-threads","1","-i",str(video),"-f","rawvideo","-pix_fmt","rgb24","-threads","1","-"])
    frames=np.frombuffer(raw,np.uint8).reshape(-1,384,256,3)
    if len(frames)!=39: raise ValueError("not the archived 39-frame challenge")
    seq=sorted((folder/f"{scenario}-challenge-baseline-visual"/"baseline").glob("*.png"))
    if [p.name for p in seq]!=[f"{i:04}.png" for i in range(1,40)] or not all(
            np.array_equal(np.array(Image.open(p).convert("RGB")),f) for p,f in zip(seq,frames)):
        raise ValueError("archived frame sequence differs from independently decoded video")
    pa=luminance(a)
    ma=mask_from_boxes(pa.shape,PRIOR_BOXES)
    old=json.loads(report.read_text())
    rows=[]
    out.mkdir(parents=True,exist_ok=True)
    for i,b in enumerate(frames,1):
        if only and i not in only: continue
        box=boxes(scenario,i)
        lb=luminance(b)
        mb=mask_from_boxes(lb.shape,box)
        result=estimate(pa,lb,ma,mb)
        rows.append({"frame":i,"target_background_boxes":box,**result,
                     "old_strict":old["frame_diagnostics"][i-1]["strict_background"],
                     "old_supplemental":old["frame_diagnostics"][i-1]["supplemental_background"]})
        print(scenario,i,result["reciprocal_matches"],result["failure"] or result["transform"]["scale"],flush=True)
        # Inlier overlay on the original frames is necessary for human review.
        im=Image.new("RGB",(512,384))
        im.paste(Image.fromarray(a),(0,0)); im.paste(Image.fromarray(b),(256,0))
        d=ImageDraw.Draw(im)
        for x0,y0,x1,y1 in PRIOR_BOXES: d.rectangle((x0,y0,x1-1,y1-1),outline="yellow")
        for x0,y0,x1,y1 in box: d.rectangle((x0+256,y0,x1+255,y1-1),outline="yellow")
        if result["transform"]:
            for x,y,u,v in result["transform"]["inlier_pairs"]:
                d.line((x,y,u+256,v),fill="#44ddff",width=1)
                for q,r in ((x,y),(u+256,v)):
                    d.ellipse((q-3,r-3,q+3,r+3),outline="red",width=2)
        im.save(out/f"review-{i:02}.png")
    usable=[r for r in rows if r["transform"] is not None]
    cross=[]
    for r in usable:
        t=r["transform"]
        for key in ("old_strict","old_supplemental"):
            o=r[key]
            if o is not None:
                cross.append({"frame":r["frame"],"method":key,
                  "agreement":bool(abs(t["scale"]-o["scale"])<=.02
                    and abs(t["roll_degrees"]-o["roll_degrees"])<=1
                    and np.linalg.norm(np.array(t["center_shift"])-o["center_shift"])<=.01)})
    output={"scenario":scenario,"prior_sha256":digest(prior),"video_sha256":digest(video),
            "archived_old_report_sha256":digest(report),"decoded_frames":len(frames),
            "sampled_frames":len(rows),"coverage":len(usable)/len(frames),"cross_checks":cross,"measured_frames":len(usable),
            "endpoint":next((r["transform"] for r in rows if r["frame"]==39),None),
            "peak_displacement":max((r["transform"]["max_frame_displacement"] for r in usable),default=None),
            "prior_background_boxes":PRIOR_BOXES,"release_approved":False,
            "limitations":"Retrospective manual-background camera audit only; no correction comparison, no statistical generalization, no release approval. Missing or rejected frames are never filled.",
            "frames":rows}
    (out/"report.json").write_text(json.dumps(output,indent=2,allow_nan=False)+"\n")
    return output

if __name__=="__main__":
    p=argparse.ArgumentParser()
    p.add_argument("scenario",choices=["fixed","zoom"])
    p.add_argument("folder",type=Path)
    p.add_argument("output",type=Path)
    p.add_argument("--sample",type=int,nargs="+")
    a=p.parse_args()
    audit(a.folder,a.scenario,a.output,a.sample)
