#!/usr/bin/env bash
# Reuse the real Android core compile command in a temporary directory. Keep
# the shipped ABI 111 header, build objects and artifact untouched.
set -euo pipefail
cd "$(dirname "$0")/../.."
root=$PWD
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir "$work/include"
tr -d '\r' <backend/src/DitEngine.h >"$work/include/DitEngine.h"
for patch in backend-patches/dit/107-h3-timed-guides-abi112.patch backend-patches/dit/109-director-identities-abi113.patch; do
  git -C "$work" apply --include=include/DitEngine.h "$root/$patch"
  abi=$(awk '/^#define DIT_ENGINE_ABI_VERSION / { print $3 }' "$work/include/DitEngine.h")
  case "$patch:$abi" in */107-*:112|*/109-*:113) ;; *) exit 1;; esac
  if [[ ${1:-} == --headers-only ]]; then continue; fi
  python3 - "$work" "$abi" <<'PY'
import json, pathlib, shlex, subprocess, sys
work = pathlib.Path(sys.argv[1])
commands = json.loads(pathlib.Path("backend/build/android/compile_commands.json").read_text())
source = pathlib.Path("backend/src/main.cpp").resolve()
entry, = [c for c in commands if pathlib.Path(c["file"]).resolve() == source]
args = shlex.split(entry["command"])
args[args.index("-o") + 1] = str(work / ("main-" + sys.argv[2] + ".o"))
# DitEngine.h uses the same DITENGINE_H include guard across all revisions.
args.extend(["-include", str(work / "include/DitEngine.h")])
subprocess.run(args, cwd=entry["directory"], check=True)
print("PASS Android backend main.cpp with staged ABI", sys.argv[2])
PY
done
