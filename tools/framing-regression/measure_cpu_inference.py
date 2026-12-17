#!/usr/bin/env python3
"""Measure an actual native CLI invocation; never infer success from memory alone."""
import argparse
import json
import pathlib
import resource
import re
import subprocess
import time
from audit_h3_paired_evidence import command_fingerprint, reference_fingerprints

def native_progress(log, previous=None):
    """Report observed native milestones, never guess percentage or anchor success.

    Four-step markers must be iteration timings, not a tensor-loading progress bar.
    The snapshot is diagnostic; final native and decoded-media audits remain authoritative.
    """
    state = dict(previous or {"stage":"process_running", "sampling_steps_observed":[],
                              "native_dimensions":None})
    state["sampling_steps_observed"] = sorted(set(state["sampling_steps_observed"]) |
        {int(x) for x in re.findall(r"\|\s*([1-4])/4\s+-\s*[0-9.]+s/it", log)})
    dimensions = re.findall(r"generate_video (\d+)x(\d+)x(\d+)", log)
    stages = ("process_running","native_video_request","sampling","sampling_completed",
              "video_decode_completed","native_generation_completed","native_save_logged")
    stage = state["stage"]
    candidates = [stage]
    if dimensions:
        state["native_dimensions"] = [int(x) for x in dimensions[-1]]
        candidates.append("native_video_request")
    if state["sampling_steps_observed"]:
        candidates.append("sampling")
    if "sampling completed, taking" in log:
        candidates.append("sampling_completed")
    if "decode_first_stage completed" in log:
        candidates.append("video_decode_completed")
    if "generate_video completed in" in log:
        candidates.append("native_generation_completed")
    if "save result video to" in log:
        candidates.append("native_save_logged")
    state["stage"] = max(candidates,key=stages.index)
    return state


def read_native_progress(path, previous):
    # CLI stdout is not repeated in CI; only recognized non-sensitive milestones are emitted.
    with path.open("rb") as log:
        log.seek(0,2)
        pos=log.tell()
        log.seek(max(0,pos-65536))
        return native_progress(log.read().decode("utf-8",errors="replace"),previous)


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--report", required=True, type=pathlib.Path)
    p.add_argument("--timeout", type=int, default=3600)
    p.add_argument("--heartbeat-seconds", type=float, default=60,
                   help="Diagnostic CI status cadence; 0 disables heartbeat output")
    p.add_argument("command", nargs=argparse.REMAINDER)
    a = p.parse_args()
    cmd = a.command[1:] if a.command[:1] == ["--"] else a.command
    if not cmd or a.timeout <= 0 or not 0 <= a.heartbeat_seconds < float("inf"):
        p.error("provide a command, positive timeout and nonnegative heartbeat interval")
    a.report.parent.mkdir(parents=True, exist_ok=True)
    fingerprint = command_fingerprint(cmd)
    fingerprint['input_images'] = reference_fingerprints(cmd)
    peak_rss = peak_swap = 0
    min_available = None
    samples = 0
    start = time.monotonic()
    timed_out = False
    heartbeat_count = 0
    state = native_progress("")
    log_path = a.report.with_suffix(".log")
    next_heartbeat = start+a.heartbeat_seconds
    with log_path.open("w") as log:
        proc = subprocess.Popen(cmd, stdout=log, stderr=subprocess.STDOUT)
        while proc.poll() is None:
            try:
                status = pathlib.Path(f"/proc/{proc.pid}/status").read_text()
                fields = {l.split(":")[0]: int(l.split()[1]) for l in status.splitlines()
                          if l.startswith(("VmRSS:", "VmHWM:", "VmSwap:"))}
                peak_rss = max(peak_rss, fields.get("VmHWM", 0), fields.get("VmRSS", 0))
                peak_swap = max(peak_swap, fields.get("VmSwap", 0))
                avail = next(int(l.split()[1]) for l in pathlib.Path("/proc/meminfo").read_text().splitlines()
                             if l.startswith("MemAvailable:"))
                min_available = avail if min_available is None else min(min_available, avail)
                samples += 1
            except (FileNotFoundError, ProcessLookupError):
                pass
            now=time.monotonic()
            if a.heartbeat_seconds and now>=next_heartbeat:
                state=read_native_progress(log_path,state)
                heartbeat_count+=1
                print(json.dumps({"cpu_render_heartbeat":heartbeat_count,
                                  "elapsed_seconds":round(now-start,1),
                                  "sampled_peak_process_rss_kib":peak_rss,
                                  "sampled_peak_process_swap_kib":peak_swap,
                                  "minimum_system_available_kib":min_available,
                                  "native_progress":state,
                                  "release_approved":False}),flush=True)
                next_heartbeat=now+a.heartbeat_seconds
            if now - start > a.timeout:
                timed_out = True
                proc.kill()
                break
            time.sleep(0.25)
        rc = proc.wait()
    state=read_native_progress(log_path,state)
    kernel_peak = resource.getrusage(resource.RUSAGE_CHILDREN).ru_maxrss
    result = dict(kernel_peak_child_rss_kib=kernel_peak, exit_code=rc, timed_out=timed_out, elapsed_seconds=round(time.monotonic()-start, 2),
                  sampled_peak_process_rss_kib=peak_rss, sampled_peak_process_swap_kib=peak_swap,
                  minimum_system_available_kib=min_available, samples=samples,
                  output_quality_verified=False, command_fingerprint=fingerprint,
                  heartbeat_count=heartbeat_count, last_observed_native_progress=state)
    a.report.write_text(json.dumps(result, indent=2)+"\n")
    print(json.dumps(result))
    return 124 if timed_out else (0 if rc == 0 else 1)

if __name__ == "__main__":
    raise SystemExit(main())
