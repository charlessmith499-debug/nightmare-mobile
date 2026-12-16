#!/usr/bin/env python3
"""Check comparability of two real device trials; not a camera-quality verdict.
No personal images required in the repository. Run against a local manifest.
"""
import hashlib
import json
import re
import sys
from pathlib import Path

MATCH = ("engine_sha256", "weights_sha256", "references_sha256", "prompt_sha256",
         "audio_window_sha256", "start_frame_sha256", "seed", "seed_strategy",
         "width", "height", "frames", "fps", "steps", "schedule", "bridge_roles")
HASHES = {k for k in MATCH if k.endswith("_sha256")}
HEX = re.compile(r"[0-9a-f]{64}")

def check(report):
    errors = []
    def need(ok, message):
        if not ok: errors.append(message)
    off, on = report.get("off"), report.get("on")
    if not isinstance(off, dict) or not isinstance(on, dict):
        return ["Both OFF and ON device records required"]
    for k in MATCH:
        need(k in off and k in on and off[k] is not None and off[k] == on[k], "A/B mismatch or missing: "+k)
        if k in HASHES:
            need(isinstance(off.get(k), str) and HEX.fullmatch(off[k]), "Missing real hash: "+k)
    for label, row in (("OFF",off),("ON",on)):
        need(row.get("source")=="physical_device", label+": physical-device record required")
        need(row.get("steps")==4 and row.get("width")==640 and row.get("height")==384
             and row.get("frames")==56 and row.get("fps")==24, label+": test settings changed")
        need(row.get("raw_first_attempt") is True and row.get("cache_hit") is False
             and row.get("resumed") is False and row.get("cropped") is False
             and row.get("retry") is False, label+": compare raw fresh first attempts")
        for k in ("raw_sha256","native_log_sha256"):
            need(isinstance(row.get(k),str) and HEX.fullmatch(row[k]), label+": missing "+k)
        need(isinstance(row.get("cache_key"),str) and bool(row["cache_key"].strip()), label+": missing cache identity")
    need(off.get("cache_key")!=on.get("cache_key"), "OFF and ON cache identities collide")
    need(off.get("sampler")=="euler" and off.get("anchor_updates")==0, "OFF must use ordinary Euler")
    need(on.get("sampler")=="h3_anchor_euler_v1" and on.get("anchor_updates")==4
         and on.get("anchor_admitted") is True, "ON must record all four native anchor updates")
    return errors

def main():
    if len(sys.argv)!=2:
        print("Usage: h3_device_ab_gate.py evidence.json",file=sys.stderr); return 2
    try:
        report=json.loads(Path(sys.argv[1]).read_text())
        if not isinstance(report,dict): raise ValueError("expected JSON object")
        errors=check(report)
    except (OSError, ValueError) as exc:
        errors=[str(exc)]
    if errors:
        print("INCONCLUSIVE:\n- "+"\n- ".join(errors),file=sys.stderr); return 1
    print("Manifest comparability checks passed. Independently verify raw files and native logs; assess framing, action, audio and resource outcomes separately. Not production acceptance.")
    return 0

if __name__=="__main__":
    sys.exit(main())
