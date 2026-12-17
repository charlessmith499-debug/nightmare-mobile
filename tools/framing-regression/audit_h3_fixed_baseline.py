#!/usr/bin/env python3
"""Audit the completed, anchor-disabled human continuation while its pair renders."""
import argparse
import json
from pathlib import Path
import hashlib
from render_h3_human_case import verify_render


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def baseline_interpretation(metrics):
    # Same predeclared coverage, motion and drift criteria as expanded paired camera diagnostic.
    if (metrics["decoded_frames"]!=metrics["expected_frames"] or
        not metrics["prior_geometry"]["full_body"] or metrics["prior_geometry"]["edge"] or
        metrics["camera_coverage"]<.7 or metrics["endpoint_camera"] is None or
        metrics["peak_frame_displacement"] is None):
        return "INCONCLUSIVE: insufficient strict background coverage for fixed-camera drift assessment"
    if metrics["peak_frame_displacement"]<.04:
        return "NO DRIFT CHALLENGE: baseline does not demonstrate the predeclared magnitude of camera drift"
    return "DRIFT CHALLENGE OBSERVED: compare corrected clip without assuming improvement"


def main():
    import cv2
    import mediapipe as mp
    from measure_human_continuation import evaluate
    p=argparse.ArgumentParser()
    p.add_argument("--evidence",type=Path,required=True)
    p.add_argument("--prior",type=Path,required=True)
    p.add_argument("--reference",type=Path,required=True)
    p.add_argument("--frames-dir",type=Path,required=True)
    p.add_argument("--report",type=Path,required=True)
    a=p.parse_args()
    native=verify_render(a.evidence,"fixed-baseline",256,384,17)
    expected={"reference":sha(a.reference),"start":sha(a.prior)}
    timing=json.loads((a.evidence/"fixed-baseline.json").read_text())
    fingerprint=timing["command_fingerprint"]
    records=fingerprint["input_images"]
    if len(records)!=2 or {x["kind"]:x["sha256"] for x in records}!=expected:
        raise ValueError("archive source hash does not match actual inference fingerprint")
    if fingerprint["anchor_option_count"]!=0 or fingerprint["output_option_count"]!=1:
        raise ValueError("baseline not uniquely anchor disabled")
    prior=cv2.imread(str(a.prior))
    frames=[cv2.imread(str(f)) for f in sorted(a.frames_dir.glob("*.png"))]
    count=native["actual_frames"]
    if prior is None or len(frames)!=count or any(f is None or f.shape!=prior.shape for f in frames):
        raise ValueError("invalid decoded visual frames")
    with mp.solutions.pose.Pose(static_image_mode=True,model_complexity=1,min_detection_confidence=.5) as pose:
        metrics=evaluate(pose,prior,frames,count)
    report={"native_and_media":native,"exact_archived_inputs":True,
            "baseline_drift_interpretation":baseline_interpretation(metrics),
            "elapsed_seconds":timing["elapsed_seconds"],"peak_process_rss_kib":timing["sampled_peak_process_rss_kib"],
            "human_anchor_activation_verified":False,"release_approved":False,
            "strict_metrics":metrics,
            "limitations":"Baseline only, no corrected output available; pose confidence is not equivalent to clipping, and absence of drift is not evidence that an anchor reduces drift."}
    a.report.parent.mkdir(parents=True,exist_ok=True)
    a.report.write_text(json.dumps(report,indent=2,allow_nan=False)+"\n")
    print(json.dumps({**{k:v for k,v in report.items() if k!="strict_metrics"},
                      "strict_metrics":{k:v for k,v in metrics.items() if k!="frames"}},indent=2))

if __name__=="__main__":
    main()
