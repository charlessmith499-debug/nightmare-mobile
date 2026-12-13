#!/usr/bin/env bash
# Build Foxlet (prompt translation, docs/TRANSLATE.md) from source into
# app/libs/foxlet-release.aar. One-time per Foxlet version, or after a fresh
# clone. Run from Git Bash: Foxlet ships no gradlew.bat.
#
#   tools/build_foxlet.sh            # clone beside this repo if missing, build, copy
#
# ⚠ Built FROM SOURCE on purpose: a young one-person project's prebuilt native
# binary was judged not worth shipping unseen.
#
# ⚠ tools/foxlet-overrides.patch holds the four local overrides this toolchain
# needs (NDK/CMake versions + CMake 4 policy floor, compileSdk 35, Kotlin 2.1
# metadata for our 2.0 compiler, `python` instead of `python3`). Applied once;
# a clone that already carries them is left alone.
set -euo pipefail

HERE="$(cd "$(dirname "$0")/.." && pwd)"
SRC="${FOXLET_DIR:-$HERE/../foxlet-translate}"
REPO=https://github.com/yinvoke/foxlet-translate
COMMIT=3e6b7b0   # v0.6.0 -- bump deliberately, and re-measure (docs/TRANSLATE.md)

if [ ! -d "$SRC/.git" ]; then
    git clone "$REPO" "$SRC"
    git -C "$SRC" checkout "$COMMIT"
fi
head="$(git -C "$SRC" rev-parse --short=7 HEAD)"
[ "$head" = "$COMMIT" ] || echo "!! $SRC is at $head, not $COMMIT -- building it anyway" >&2

if git -C "$SRC" apply --check "$HERE/tools/foxlet-overrides.patch" 2>/dev/null; then
    git -C "$SRC" apply "$HERE/tools/foxlet-overrides.patch"
    echo "applied foxlet-overrides.patch"
elif git -C "$SRC" apply --reverse --check "$HERE/tools/foxlet-overrides.patch" 2>/dev/null; then
    echo "overrides already applied"
else
    echo "!! foxlet-overrides.patch neither applies nor is applied -- fix it by hand" >&2
    exit 1
fi

# Building a local AAR does not need the Maven Central publishing plugin.
# The pinned Foxlet revision puts its publishing-only configuration at the end
# of the module build script. Remove that configuration from the local checkout
# when building H3 Studio, without changing runtime code or license resources.
python3 - "$SRC" <<'PY'
from pathlib import Path
import sys

root = Path(sys.argv[1])
project = root / "build.gradle.kts"
module = root / "foxlet/build.gradle.kts"
p = project.read_text()
m = module.read_text()
decl = '    id("com.vanniktech.maven.publish") version "0.37.0" apply false\n'
use = '    id("com.vanniktech.maven.publish")\n'
start = '// Keep the Maven group aligned with the GitHub owner;'
if decl in p and use in m:
    assert p.count(decl) == 1 and m.count(use) == 1
    assert m.count(start) == 1
    head, tail = m.split(start, 1)
    assert "mavenPublishing {" in tail and "publishing {" in tail
    assert "generateDistributionResources" in head and "tasks.named" in head
    project.write_text(p.replace(decl, ""))
    module.write_text(head.replace(use, ""))
elif "com.vanniktech.maven.publish" in p or "com.vanniktech.maven.publish" in m:
    raise SystemExit("Unexpected Foxlet publishing configuration; refusing partial edit")
# Dokka is documentation-only and is not needed for assembleRelease.
p = project.read_text()
m = module.read_text()
import re
p, pn = re.subn(r'(?m)^[ \t]*id\("org\.jetbrains\.dokka"\) version "2\.2\.0" apply false[ \t]*\n', '', p)
m, mn = re.subn(r'(?m)^[ \t]*id\("org\.jetbrains\.dokka"\)[ \t]*\n', '', m)
# Do not silently remove additional project configuration.
if pn or mn:
    assert pn == 1 and mn == 1
    m, bn = re.subn(r'(?ms)^dokka\s*\{\n.*?^\}[ \t]*\n', '', m)
    assert bn <= 1
    assert "org.jetbrains.dokka" not in p and "org.jetbrains.dokka" not in m
    project.write_text(p)
    module.write_text(m)
elif "org.jetbrains.dokka" in p or "org.jetbrains.dokka" in m:
    raise SystemExit("Unexpected Dokka configuration")
print("Local Foxlet AAR build: publishing and documentation plugins omitted")
PY

# ⚠ Forward slashes: a backslash path in local.properties is read as escapes.
if [ ! -f "$SRC/local.properties" ]; then
    sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-${LOCALAPPDATA:-}/Android/Sdk}}"
    echo "sdk.dir=$(echo "$sdk" | tr '\\' '/')" > "$SRC/local.properties"
fi

# ⚠ PYTHONUTF8: Windows' cp1252 default chokes on the licence files the AAR
# packages (package_notices.py).
# Maven Central occasionally throttles shared CI IPs (HTTP 429). Retry only
# transient network failures, not compiler or dependency configuration errors.
log="$(mktemp)"
trap 'rm -f "$log"' EXIT
for attempt in 1 2 3 4; do
    if (cd "$SRC" && PYTHONUTF8=1 ./gradlew :foxlet:assembleRelease) 2>&1 | tee "$log"; then
        break
    fi
    if [ "$attempt" -eq 4 ] || ! grep -Eiq 'status code (429|502|503|504)|Too Many Requests|Connection reset|Read timed out' "$log"; then
        exit 1
    fi
    delay=$((attempt * 30))
    echo "Transient dependency download failure; retry $((attempt + 1))/4 after ${delay}s"
    sleep "$delay"
done

mkdir -p "$HERE/app/libs"
cp "$SRC/foxlet/build/outputs/aar/foxlet-release.aar" "$HERE/app/libs/"
ls -l "$HERE/app/libs/foxlet-release.aar"
