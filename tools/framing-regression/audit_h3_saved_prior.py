#!/usr/bin/env python3
"""Re-measure an archived human clip without rerendering or selecting a favorable frame."""
import argparse
import json
from pathlib import Path
import subprocess

from render_h3_human_case import verify_render, resolve_native_frames


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--evidence", type=Path, required=True)
    p.add_argument("--output", type=Path, required=True)
    p.add_argument("--width", type=int, required=True)
    p.add_argument("--height", type=int, required=True)
    p.add_argument("--requested", type=int, required=True)
    args = p.parse_args()
    import cv2
    import mediapipe as mp
    from measure_human_continuation import BODY, camera, evaluate, geometry, pose_frame
    root, output = args.evidence, args.output
    output.mkdir(parents=True, exist_ok=True)
    native = verify_render(root, "human-probe", args.width, args.height, args.requested)
    count = native["actual_frames"]
    frame_dir = output/"frames"
    frame_dir.mkdir(exist_ok=True)
    if any(frame_dir.iterdir()):
        raise ValueError("refuse stale frame directory")
    subprocess.run(["ffmpeg","-v","error","-xerror","-i",str(root/"human-probe.avi"),
                    "-map","0:v:0","-vsync","0",str(frame_dir/"%03d.png")],check=True)
    paths = sorted(frame_dir.glob("*.png"))
    if len(paths) != count:
        raise ValueError("missing or extra decoded frames")
    frames = [cv2.imread(str(path)) for path in paths]
    ref = cv2.imread(str(root/"human-reference.png"))
    if ref is None or any(f is None or f.shape != ref.shape for f in frames):
        raise ValueError("reference or frame load mismatch")
    with mp.solutions.pose.Pose(static_image_mode=True,model_complexity=1,
                               min_detection_confidence=.5) as pose:
        measured = evaluate(pose,ref,frames,count)
        endpoint = frames[-1]
        a = pose_frame(pose,endpoint)
        g = geometry(a)
        g["landmark_visibility"] = {str(i):float(a[i,2]) for i in BODY} if a is not None else {}
        g["background_self_match"] = camera(endpoint,endpoint,g,g)
        prior_ok = g["full_body"] and not g["edge"] and g["background_self_match"] is not None
    # Always retain the true endpoint, but never mark a failed one eligible for continuation.
    (output/"actual-endpoint.png").write_bytes(paths[-1].read_bytes())
    report = {"native_and_media":native, "used_endpoint_index":count-1,
              "previously_checked_index":args.requested-1,
              "prior_pose":g, "eligible_for_paired_continuation":prior_ok,
              "all_frame_metrics":measured,"human_anchor_activation_verified":False,
              "release_approved":False}
    (output/"endpoint-audit.json").write_text(json.dumps(report,indent=2,allow_nan=False)+"\n")
    print(json.dumps({k:v for k,v in report.items() if k!="all_frame_metrics"},indent=2))
    return 0 if prior_ok else 1


if __name__ == "__main__":
    raise SystemExit(main())
