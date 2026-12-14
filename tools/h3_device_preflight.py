#!/usr/bin/env python3
"""Read-only H3 Studio AV checks. Never sign, install, or modify a device."""

import argparse
import os
from pathlib import Path
import re
import subprocess
import tempfile

PACKAGE = "com.abrah.nightmare.h3studioav"
PERMANENT = "fe6acee88575b4a41a9d2eb2d5d7651eeb0a9e7d15140794657fb5c9d2348c0f"


def run(*args):
    result = subprocess.run(args, capture_output=True, text=True, errors="replace", timeout=120)
    if result.returncode:
        # Do not include the adb serial, app path or device output in errors.
        raise ValueError(f"{Path(args[0]).name} {args[1] if args[1] != '-s' else args[3]} failed")
    return result.stdout.strip()


def identity(badging, verified):
    package = re.search(r"^package: name='([^']+)' versionCode='([0-9]+)'", badging, re.M)
    if not package or package[1] != PACKAGE:
        raise ValueError("Missing or unexpected application ID")
    digests = re.findall(r"^Signer #\d+ certificate SHA-256 digest: (.+)$", verified, re.M)
    if len(digests) != 1 or not re.fullmatch("[a-fA-F0-9]{64}", digests[0]):
        raise ValueError("Expected exactly one verified signer")
    return int(package[2]), digests[0].lower()


def inspect(tools, apk):
    verified = run(tools / "apksigner", "verify", "--print-certs", apk)
    return identity(run(tools / "aapt", "dump", "badging", apk), verified)


def capabilities(cpuinfo, meminfo, features):
    rows = re.findall(r"^Features[ \t]*:([^\n]*)", cpuinfo, re.M)
    flags = set.intersection(*(set(row.split()) for row in rows)) if rows else set()
    extensions = [k for k in ("asimd", "asimddp", "i8mm", "sve", "sve2") if k in flags]
    memory = {k: int(n) // 1024 for k, n in re.findall(
        r"^(MemAvailable|MemTotal):\s+(\d+) kB", meminfo, re.M)}
    v = re.search(r"^feature:android\.hardware\.vulkan\.version=(\d+)$", features, re.M)
    version = int(v[1]) if v else 0
    vulkan = f"{(version >> 22) & 127}.{(version >> 12) & 1023}" if version else "unknown"
    return (f"RAM available/total {memory.get('MemAvailable', '?')}/{memory.get('MemTotal', '?')} MiB"
            f" | reported CPU features {', '.join(extensions) or 'unconfirmed'} | Vulkan {vulkan}")


def device(tools, adb, serial):
    def query(*args):
        try:
            return run(adb, "-s", serial, "shell", *args)
        except (ValueError, subprocess.TimeoutExpired):
            return ""

    model, android, soc = (query("getprop", k) or "unknown" for k in
                           ("ro.product.model", "ro.build.version.release", "ro.soc.model"))
    print(f"{model} | Android {android} | SoC {soc}")
    print(capabilities(query("cat", "/proc/cpuinfo"), query("cat", "/proc/meminfo"),
                       query("pm", "list", "features")))
    # Limit output to the GPU description. Do not retain window or layer details.
    gles = query("dumpsys SurfaceFlinger | grep '^GLES:'")
    print(gles.splitlines()[0][:200] if gles.startswith("GLES:") else "GPU unknown")
    paths = run(adb, "-s", serial, "shell", "pm", "path", PACKAGE)
    base = [line[8:] for line in paths.splitlines()
            if line.startswith("package:/") and line.endswith("/base.apk")]
    if len(base) != 1:
        raise ValueError("Cannot identify one installed Studio base APK")
    with tempfile.TemporaryDirectory(prefix="h3-inspect-") as scratch:
        local = Path(scratch) / "base.apk"
        run(adb, "-s", serial, "pull", base[0], local)
        return inspect(tools, local)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--device", action="append", help="Authorized adb serial, repeat for both devices")
    source.add_argument("--archive", type=Path, action="append", help="Existing APK only, no device access")
    sdk = Path(os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or ".")
    parser.add_argument("--tools", type=Path, default=sdk / "build-tools/35.0.0")
    adb = sdk / "platform-tools/adb"
    args = parser.parse_args()
    if args.device and len(set(args.device)) != len(args.device):
        parser.error("Repeated device serial")
    codes = []
    ok = True
    for index, target in enumerate(args.device or args.archive, 1):
        print(f"Device {index}" if args.device else f"Archive only | {target.name}")
        try:
            code, signer = (device(args.tools, adb if adb.is_file() else "adb", target)
                            if args.device else inspect(args.tools, target))
            print(f"{PACKAGE} | versionCode {code} | signer SHA-256 {signer}")
            if signer != PERMANENT:
                print("STOP | Permanent certificate mismatch. Preserve this installation and data.")
                ok = False
            else:
                print("Permanent certificate matches")
            codes.append(code)
        except (OSError, subprocess.SubprocessError, ValueError) as error:
            reason = type(error).__name__ if isinstance(error, subprocess.SubprocessError) else str(error)
            print("STOP | Verification incomplete |", reason)
            ok = False
    if ok and args.device:
        print(f"Choose an update versionCode above {max(codes)} for the checked devices.")
    return 0 if ok else 1


if __name__ == "__main__":
    raise SystemExit(main())
