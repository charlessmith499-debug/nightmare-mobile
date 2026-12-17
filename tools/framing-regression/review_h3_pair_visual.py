#!/usr/bin/env python3
"""Independent visual review for H3 CPU continuations; always no release approval."""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
from PIL import Image, ImageDraw, ImageFont, ImageChops, ImageStat

from audit_h3_paired_evidence import audit_pair
from render_h3_human_case import verify_render


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def exact_archived_inputs(report, prior, reference):
    expected = {"start":sha(prior),"reference":sha(reference)}
    if len(report["clips"])!=2:
        return False
    for info in report["clips"].values():
        records=(info.get("command_fingerprint") or {}).get("input_images")
        if not isinstance(records,list) or len(records)!=2 or any(not isinstance(r,dict) for r in records):
            return False
        if {r.get("kind"):r.get("sha256") for r in records} != expected:
            return False
    return True


def decode(path, destination, frames, width, height):
    destination.mkdir(parents=True,exist_ok=False)
    subprocess.run(["ffmpeg","-v","error","-xerror","-i",str(path),
                    "-map","0:v:0","-vsync","0",str(destination/"%04d.png")],
                   check=True,timeout=120)
    seq=sorted(destination.glob("*.png"))
    if len(seq)!=frames or [p.name for p in seq]!=[f"{i:04d}.png" for i in range(1,frames+1)]:
        raise ValueError("frame count or numbering mismatch")
    for f in seq:
        with Image.open(f) as image:
            if image.size!=(width,height):
                raise ValueError("decoded frame size mismatch")
    return seq


def mean_absolute_difference(a,b):
    if a.size!=b.size:
        raise ValueError("unmatched image dimensions")
    diff=ImageChops.difference(a.convert("RGB"),b.convert("RGB"))
    return sum(ImageStat.Stat(diff).mean)/3


def pages(output, sequences, prior, fps, per_page=4):
    """Uncropped, every frame exactly once in each video row; compare matched timestamps."""
    n=len(sequences[0][1])
    if n==0 or per_page<=0 or any(len(s)!=n for _,s in sequences):
        raise ValueError("no synchronized comparison frames")
    w,h=prior.size
    font=ImageFont.load_default()
    label_width=94
    cell_w=max(w,150)
    row_height=h+26
    footer=30
    names=[]
    for start in range(0,n,per_page):
        count=min(per_page,n-start)
        canvas=Image.new("RGB",(label_width+count*cell_w,36+len(sequences)*row_height+footer),(22,22,22))
        draw=ImageDraw.Draw(canvas)
        draw.text((8,8),f"Original pixels | paired frame review {start+1}-{start+count} / {n}",font=font,fill="white")
        for j in range(count):
            ix=start+j
            x=label_width+j*cell_w
            draw.text((x+4,23),f"Frame {ix+1} | {ix/fps:.3f}s",font=font,fill="white")
            for row,(label,paths) in enumerate(sequences):
                y=36+row*row_height
                if j==0:
                    draw.text((4,y+5),label,font=font,fill="white")
                with Image.open(paths[ix]) as im:
                    if im.size!=prior.size:
                        raise ValueError("visual-review frame size mismatch")
                    canvas.paste(im.convert("RGB"),(x+(cell_w-w)//2,y))
        draw.text((8,canvas.height-22),"Inspection copy only; original media and native logs are the evidence.",font=font,fill="white")
        path=output/f"frames-{start+1:03d}-{start+count:03d}.png"
        canvas.save(path)
        names.append(path.name)
    return names


def main():
    p=argparse.ArgumentParser()
    p.add_argument("--directory",required=True,type=Path)
    p.add_argument("--output",required=True,type=Path)
    p.add_argument("--prior",required=True,type=Path)
    p.add_argument("--reference",required=True,type=Path)
    p.add_argument("--baseline",default="fixed-baseline")
    p.add_argument("--corrected",default="fixed-corrected")
    p.add_argument("--width",required=True,type=int)
    p.add_argument("--height",required=True,type=int)
    p.add_argument("--requested",required=True,type=int)
    p.add_argument("--baseline-only",action="store_true")
    a=p.parse_args()
    if a.output.exists():
        raise ValueError("refusing stale output directory")
    a.output.mkdir(parents=True)
    with Image.open(a.prior) as image:
        prior=image.convert("RGB")
    with Image.open(a.reference) as image:
        ref=image.convert("RGB")
    if prior.size!=(a.width,a.height) or ref.size!=prior.size:
        raise ValueError("unexpected archived input size")
    prior.save(a.output/"prior.png")
    ref.save(a.output/"reference.png")
    base=verify_render(a.directory,a.baseline,a.width,a.height,a.requested)
    n=base["actual_frames"]
    sequences=[("Anchor off",decode(a.directory/(a.baseline+".avi"),a.output/"baseline",n,a.width,a.height))]
    report={"baseline_native_and_media":base,"prior_sha256":sha(a.prior),"reference_sha256":sha(a.reference),
            "paired_comparison_admissible":False,"anchor_4_of_4_verified":False,
            "release_approved":False,"visual_review_only":True}
    if not a.baseline_only:
        corr=verify_render(a.directory,a.corrected,a.width,a.height,a.requested,True)
        if corr["actual_frames"]!=n:
            raise ValueError("different decoded pair lengths")
        sequences.append(("Anchor on",decode(a.directory/(a.corrected+".avi"),a.output/"corrected",n,a.width,a.height)))
        strict=audit_pair(a.directory,a.baseline,a.corrected,(a.width,a.height,n),24)
        archived=exact_archived_inputs(strict,a.prior,a.reference)
        report.update({"corrected_native_and_media":corr,"strict_audit":strict,
                       "exact_archived_inputs":archived,
                       "paired_comparison_admissible":bool(strict["paired_comparison_admissible"] and archived)})
        # Anchor activation is evidenced by the native log; admissibility additionally requires exact inputs.
        report["anchor_4_of_4_verified"]=True
        differences=[]
        for x,y in zip(sequences[0][1],sequences[1][1]):
            with Image.open(x) as lhs, Image.open(y) as rhs:
                differences.append(mean_absolute_difference(lhs,rhs))
        report["frame_pair_pixel_mae"]=differences
    report["contact_pages"]=pages(a.output,sequences,prior,24)
    report["frame_count"]=n
    report["fps"]=24
    report["limitations"]="Pixel differences and images support manual visual inspection, not action compliance or release approval. Native anchor verification alone is not quality improvement."
    (a.output/"visual-review.json").write_text(json.dumps(report,indent=2)+"\n")
    print(json.dumps({k:v for k,v in report.items() if k not in ("strict_audit","frame_pair_pixel_mae")},indent=2))


if __name__=="__main__":
    main()
