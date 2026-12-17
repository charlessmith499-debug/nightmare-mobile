#!/usr/bin/env python3
"""Validate paired H3 CLI evidence without treating a diagnostic as release approval."""
import argparse
import hashlib
import json
import re
import subprocess
from fractions import Fraction
from pathlib import Path

ANCHOR = "Nightmare H3 experimental continuation anchor:"
ENABLED = "enabled, strength 0.25, first video slice only;"
VALID = "valid comparison, updates=4/4"
ANCHOR_ARG = "nm_h3_continuation_anchor=1"


def command_fingerprint(argv):
    """Record comparison input parity without including prompt text in the report."""
    normalized = []
    outputs = anchors = 0
    i = 0
    while i < len(argv):
        arg = argv[i]
        if arg in ("-o", "--output") and i + 1 < len(argv):
            outputs += 1
            i += 2
        elif arg == "--extra-sample-args" and i+1 < len(argv) and argv[i+1] == ANCHOR_ARG:
            anchors += 1
            i += 2
        else:
            normalized.append(arg)
            i += 1
    canonical = json.dumps(normalized, ensure_ascii=False, separators=(",",":")).encode()
    return {"normalized_argv_sha256":hashlib.sha256(canonical).hexdigest(),
            "output_option_count":outputs,"anchor_option_count":anchors}


def reference_fingerprints(argv):
    """Hash the actual initial/reference images before execution, no paths or prompts."""
    flags={"-i":"start","--init-img":"start","-r":"reference","--ref-image":"reference"}
    out=[]
    for i, arg in enumerate(argv[:-1]):
        if arg in flags:
            path=Path(argv[i+1])
            digest=None
            if path.is_file():
                digest=hashlib.sha256(path.read_bytes()).hexdigest()
            out.append({"kind":flags[arg],"sha256":digest})
    return out


def matching_input_files(b,c):
    inputs=b.get("input_images")
    return (isinstance(inputs,list) and inputs==c.get("input_images")
            and {i.get("kind") for i in inputs}=={"start","reference"}
            and all(i.get("sha256") for i in inputs))


def audit_log(log, corrected, expected):
    messages = re.findall(re.escape(ANCHOR) + r"[^\r\n]*", log)
    dimensions = [tuple(map(int,m)) for m in re.findall(r"generate_video (\d+)x(\d+)x(\d+)",log)]
    sampling = re.findall(r"\|\s*([1-4])/4\s+-",log)
    failures = []
    if dimensions != [expected]:
        failures.append("missing or mismatched native video dimensions/frame count")
    if "sampling using Euler method" not in log or "MiniMax H3 AV FLOW mode" not in log:
        failures.append("wrong or unproven H3 Euler/AV execution")
    if set(sampling) != {"1","2","3","4"}:
        failures.append("four sampling-step progress markers not observed")
    if corrected:
        if (len(messages)!=2 or not messages[0].startswith(ANCHOR+" "+ENABLED)
                or messages[1]!=ANCHOR+" "+VALID):
            failures.append("expected exactly one anchor admission and one exact 4/4 completion")
        elif log.index(messages[0]) >= log.index(messages[1]):
            failures.append("anchor completion order invalid")
    elif messages:
        failures.append("anchor diagnostics appeared in the baseline log")
    if "generate_video completed" not in log or "save result video to" not in log:
        failures.append("native generation/save completion not observed")
    return {"anchor_messages":messages,"sampling_steps_seen":sorted(set(sampling)),
            "native_dimensions":dimensions,"failures":failures}


def run_json(cmd):
    p = subprocess.run(cmd, text=True, capture_output=True, check=True, timeout=120)
    return json.loads(p.stdout)


def audit_media(path, expected, fps):
    if not path.is_file() or not path.stat().st_size:
        raise ValueError("missing or empty media: "+str(path))
    data = run_json(["ffprobe","-v","error","-count_frames","-show_streams","-of","json",str(path)])
    v = [s for s in data["streams"] if s.get("codec_type")=="video"]
    a = [s for s in data["streams"] if s.get("codec_type")=="audio"]
    if len(v)!=1 or len(a)!=1:
        raise ValueError("expected exactly one video and one audio stream")
    w,h,frames = expected
    actual = (v[0].get("width"), v[0].get("height"), int(v[0].get("nb_read_frames","0")))
    if actual!=(w,h,frames) or Fraction(v[0]["avg_frame_rate"])!=Fraction(fps):
        raise ValueError("decoded frame count, dimensions or fps mismatch: "+str(actual))
    subprocess.run(["ffmpeg","-v","error","-xerror","-i",str(path),"-map","0:v:0","-map","0:a:0","-f","null","-"],
                   text=True,capture_output=True,check=True,timeout=120)
    return {"decoded_dimensions":actual,"fps":str(Fraction(fps)),"audio_and_video_decode":True,
            "sha256":hashlib.sha256(path.read_bytes()).hexdigest()}


def audit_pair(root, baseline, corrected, expected, fps):
    pairs = {}
    for name, active in ((baseline, False),(corrected, True)):
        info = {"failures":[]}
        try:
            m = json.loads((root/(name+".json")).read_text())
            if m.get("exit_code")!=0 or m.get("timed_out") is not False:
                info["failures"].append("measurement reports unsuccessful inference")
            info["command_fingerprint"] = m.get("command_fingerprint")
            log = audit_log((root/(name+".log")).read_text(),active,expected)
            info.update({k:v for k,v in log.items() if k!="failures"})
            info["failures"].extend(log["failures"])
            info["media"] = audit_media(root/(name+".avi"),expected,fps)
        except (ValueError, TypeError, OSError, subprocess.SubprocessError, KeyError) as exc:
            info["failures"].append(str(exc))
        pairs[name]=info

    b,c = pairs[baseline].get("command_fingerprint"),pairs[corrected].get("command_fingerprint")
    if not b or not c:
        parity = "UNRECORDED: verify paired settings against exact workflow source"
    elif (b.get("normalized_argv_sha256")==c.get("normalized_argv_sha256")
          and b.get("output_option_count")==c.get("output_option_count")==1
          and b.get("anchor_option_count")==0 and c.get("anchor_option_count")==1
          and matching_input_files(b,c)):
        parity = "PASS: same normalized command and source-image bytes apart from output filename and anchor option"
    else:
        parity = "FAIL: command fingerprint, source-image bytes or expected options differ"
    passed = all(not item["failures"] for item in pairs.values()) and not parity.startswith("FAIL")
    return {"paired_render_evidence_valid":passed,
            "command_parity":parity,"paired_input_parity_verified":parity.startswith("PASS"),
            "paired_comparison_admissible":passed and parity.startswith("PASS"),"clips":pairs,
            "release_approved":False,
            "limitations":"Native execution, anchor counters and media decoding only; not proof of camera/framing improvement, human action or Android performance."}


def main():
    p=argparse.ArgumentParser()
    p.add_argument("--directory",type=Path,required=True)
    p.add_argument("--baseline",default="baseline")
    p.add_argument("--corrected",default="corrected")
    p.add_argument("--width",type=int,required=True)
    p.add_argument("--height",type=int,required=True)
    p.add_argument("--frames",type=int,required=True)
    p.add_argument("--fps",type=int,default=24)
    p.add_argument("--report",type=Path,required=True)
    a=p.parse_args()
    if min(a.width,a.height,a.frames,a.fps)<=0:
        p.error("dimensions, frames and fps must be positive")
    report=audit_pair(a.directory,a.baseline,a.corrected,(a.width,a.height,a.frames),a.fps)
    a.report.write_text(json.dumps(report,indent=2)+"\n")
    print(json.dumps(report,indent=2))
    return 0 if report["paired_render_evidence_valid"] else 1


if __name__=="__main__":
    raise SystemExit(main())
