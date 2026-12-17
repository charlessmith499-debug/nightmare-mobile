#!/usr/bin/env python3
"""Measure an actual native CLI invocation; never infer success from memory alone."""
import argparse
import json
import pathlib
import resource
import subprocess
import time
from audit_h3_paired_evidence import command_fingerprint, reference_fingerprints

def main():
    p = argparse.ArgumentParser()
    p.add_argument("--report", required=True, type=pathlib.Path)
    p.add_argument("--timeout", type=int, default=3600)
    p.add_argument("command", nargs=argparse.REMAINDER)
    a = p.parse_args()
    cmd = a.command[1:] if a.command[:1] == ["--"] else a.command
    if not cmd or a.timeout <= 0:
        p.error("provide a command and positive timeout")
    a.report.parent.mkdir(parents=True, exist_ok=True)
    fingerprint = command_fingerprint(cmd)
    fingerprint['input_images'] = reference_fingerprints(cmd)
    peak_rss = peak_swap = 0
    min_available = None
    samples = 0
    start = time.monotonic()
    timed_out = False
    with a.report.with_suffix(".log").open("w") as log:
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
            if time.monotonic() - start > a.timeout:
                timed_out = True
                proc.kill()
                break
            time.sleep(0.25)
        rc = proc.wait()
    kernel_peak = resource.getrusage(resource.RUSAGE_CHILDREN).ru_maxrss
    result = dict(kernel_peak_child_rss_kib=kernel_peak, exit_code=rc, timed_out=timed_out, elapsed_seconds=round(time.monotonic()-start, 2),
                  sampled_peak_process_rss_kib=peak_rss, sampled_peak_process_swap_kib=peak_swap,
                  minimum_system_available_kib=min_available, samples=samples,
                  output_quality_verified=False, command_fingerprint=fingerprint)
    a.report.write_text(json.dumps(result, indent=2)+"\n")
    print(json.dumps(result))
    return 124 if timed_out else (0 if rc == 0 else 1)

if __name__ == "__main__":
    raise SystemExit(main())
