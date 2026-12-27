#!/usr/bin/env bash
# Compile the actual phone backend header in its supported ABI 111 and ABI 113
# modes. The ABI 112/113 fields are already present in backend/src/DitEngine.h;
# applying the historical upstream header patches again is incorrect.
set -euo pipefail
cd "$(dirname "$0")/../.."
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
python3 - "$work" "${1:-}" <<'PY'
import json,pathlib,shlex,subprocess,sys
work=pathlib.Path(sys.argv[1])
header=pathlib.Path('backend/src/DitEngine.h').read_text()
required=('end_image_rgb','end_width','end_height','timed_guide_rgb',
          'timed_guide_frames','timed_guide_count','identity_rgb',
          'identity_widths','identity_heights','identity_count')
for name in required:
    if name not in header:
        raise SystemExit('Missing native ABI 113 field: '+name)
if sys.argv[2]=='--headers-only':
    print('PASS native ABI 113 fields in production backend header')
    raise SystemExit(0)
commands=json.loads(pathlib.Path('backend/build/android/compile_commands.json').read_text())
source=pathlib.Path('backend/src/main.cpp').resolve()
entry,=[c for c in commands if pathlib.Path(c['file']).resolve()==source]
for abi in (111,113):
    args=shlex.split(entry['command'])
    args[args.index('-o')+1]=str(work/f'main-{abi}.o')
    args=[a for a in args if not a.startswith('-DDIT_ENGINE_ABI_VERSION=')]
    args.append(f'-DDIT_ENGINE_ABI_VERSION={abi}')
    subprocess.run(args,cwd=entry['directory'],check=True)
    print(f'PASS Android backend main.cpp with production header ABI {abi}')
PY
