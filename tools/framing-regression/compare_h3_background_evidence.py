#!/usr/bin/env python3
"""Matched timestamp, supplementary camera diagnostic; no effect on release gates."""
import argparse
import json
from pathlib import Path
from statistics import median
import math


def rows(report, frames):
    records=report["frame_diagnostics"]
    if report["frames"]!=frames or [x["frame"] for x in records]!=list(range(1,frames+1)):
        raise ValueError("incomplete or unsynchronized frame index")
    return {x["frame"]:x for x in records}


def compare(baseline,corrected,frames):
    b,c=rows(baseline,frames),rows(corrected,frames)
    common=[i for i in b if b[i]["supplemental_background"] is not None and c[i]["supplemental_background"] is not None]
    out={"frames":frames,"common_camera_frames":len(common),"matched_frame_indices":common,
         "common_coverage":len(common)/frames,"endpoint_measured_in_both":frames in common,
         "release_approved":False}
    for name,report,r in (("baseline",baseline,b),("corrected",corrected,c)):
        values=[r[i]["supplemental_background"]["max_frame_displacement"] for i in common]
        if any(not math.isfinite(v) or v<0 for v in values):
            raise ValueError("invalid camera displacement")
        out[name]={"usable_frames":sum(x["supplemental_background"] is not None for x in r.values()),
                   "strict_overlap_frames":report["overlapping_frames"],
                   "agreement_frames":report["agreement_frames"],
                   "common_peak_frame_displacement":max(values,default=None),
                   "common_median_frame_displacement":median(values) if values else None}
    if (out["common_coverage"]<.7 or not out["endpoint_measured_in_both"] or
        any(out[name]["strict_overlap_frames"]==0 or out[name]["strict_overlap_frames"]!=out[name]["agreement_frames"]
            for name in ("baseline","corrected"))):
        verdict="INCONCLUSIVE: inadequate matched background coverage or independent agreement"
    elif out["baseline"]["common_peak_frame_displacement"]<.04:
        verdict="NO DRIFT CHALLENGE: baseline background was stable on measurable matched frames"
    elif out["corrected"]["common_peak_frame_displacement"]>.8*out["baseline"]["common_peak_frame_displacement"]:
        verdict="NO MEANINGFUL CAMERA REDUCTION on matched measured frames"
    else:
        verdict="SUPPLEMENTAL CANDIDATE ONLY: reduced camera displacement on matched measured frames"
    out["diagnostic_verdict"]=verdict
    out["limitations"]="Only matched measurable timestamps; not a framing or release pass, not multi-person or Android validation."
    return out


def main():
    p=argparse.ArgumentParser()
    p.add_argument("--baseline",required=True,type=Path)
    p.add_argument("--corrected",required=True,type=Path)
    p.add_argument("--frames",required=True,type=int)
    p.add_argument("--report",required=True,type=Path)
    a=p.parse_args()
    result=compare(json.loads(a.baseline.read_text()),json.loads(a.corrected.read_text()),a.frames)
    a.report.write_text(json.dumps(result,indent=2)+"\n")
    print(json.dumps(result,indent=2))

if __name__=="__main__":
    main()
