#!/usr/bin/env bash
# Exercise the downloaded NPU engine lineage independently of the minimal ABI tests.
# Only exported copies of the three pinned repositories are patched.
set -euo pipefail
trap 'rc=$?; echo "Director native production-series failure at line $LINENO: $BASH_COMMAND (exit $rc)" >&2' ERR
original=${1:?path to local-dream with pinned submodules}
root=$(cd "$(dirname "$0")/../.." && pwd)
cd "$root"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
src="$work/app/src/main/cpp"
vendor="$src/3rdparty/stable-diffusion.cpp"
sd=app/src/main/cpp/3rdparty/stable-diffusion.cpp
test "$(git -C "$original" rev-parse HEAD)" = 18be9aa6e8365d6efb9601acf7c13f7147214aa7
test "$(git -C "$original/$sd" rev-parse HEAD)" = 35a3d48b23581d2be7c3ad95e92f34662bb5f305
test "$(git -C "$original/$sd/ggml" rev-parse HEAD)" = f8758628270072da26ad44baf5e189d4695d9800
for suffix in "" "/$sd" "/$sd/ggml"; do
    mkdir -p "$work$suffix"
    git -C "$original$suffix" archive HEAD | tar -xf - -C "$work$suffix"
done
while read -r patch; do
  case "$patch" in
    \#*|"") continue ;;
    *.ggml.patch) dir="$vendor/ggml" ;;
    *.sdcpp.patch|*/108-h3-timed-guides-sd-dependency.patch) dir="$vendor" ;;
    *) dir="$src" ;;
  esac
  echo "$patch"
  git -C "$dir" apply --check "$PWD/$patch"
  git -C "$dir" apply "$PWD/$patch"
done < <(cat backend-patches/dit/series; echo backend-patches/dit/107-h3-timed-guides-abi112.patch; echo backend-patches/dit/108-h3-timed-guides-sd-dependency.patch)
test "$(grep -c '^#define DIT_ENGINE_ABI_VERSION 112$' "$src/include/DitEngine.h")" = 1
c++ -std=c++17 -ffunction-sections -fdata-sections -Wl,--gc-sections \
    -I "$src/include" -I "$src/dit" -I "$vendor" -I "$vendor/include" \
    backend/tests/director_engine_abi112_test.cpp -o "$work/wrapper"
"$work/wrapper"
echo "PASS NPU production series plus Director wrapper and conditioning patches"
git -C "$src" apply --check "$root/backend-patches/dit/109-director-identities-abi113.patch"
git -C "$src" apply "$root/backend-patches/dit/109-director-identities-abi113.patch"
git -C "$vendor" apply --check "$root/backend-patches/dit/110-director-identities.sdcpp.patch"
git -C "$vendor" apply "$root/backend-patches/dit/110-director-identities.sdcpp.patch"
# ABI115 experimental native sampler: run after Director identity/guide patches.
# The separate ABI115 backend layout is not applied until the ABI114 base is
# recovered; never mislabel an ABI113 struct as ABI115.
git -C "$vendor" apply --check "$root/backend-patches/dit/301-h3-continue-abi115-upstream.sdcpp.patch"
git -C "$vendor" apply "$root/backend-patches/dit/301-h3-continue-abi115-upstream.sdcpp.patch"
git -C "$vendor" apply --check "$root/backend-patches/dit/302-director-h3-continuation-identity.sdcpp.patch"
git -C "$vendor" apply "$root/backend-patches/dit/302-director-h3-continuation-identity.sdcpp.patch"
test "$(grep -c '^#define DIT_ENGINE_ABI_VERSION 113
for expected in 'params->identity_rgb' 'gen.h3_identity_count = params->identity_count'; do
  if ! grep -Fq -- "$expected" "$src/dit/DitEngine.cpp"; then
    echo "ABI 113 patched engine is missing expected expression: $expected" >&2
    exit 1
  fi
done
# Apply final vendor fixes from the production engine build.
git -C "$vendor" apply --check "$src/dit/stable-diffusion.cpp.patch"
git -C "$vendor" apply "$src/dit/stable-diffusion.cpp.patch"
git -C "$vendor/ggml" apply --check "$src/dit/ggml.patch"
git -C "$vendor/ggml" apply "$src/dit/ggml.patch"
python3 backend/tests/director_layout.py "$vendor/src/model/diffusion/minimax_h3.hpp" "$work/layout.cpp"
c++ -std=c++17 -Wall -Wextra -Werror "$work/layout.cpp" -o "$work/layout"
"$work/layout"
c++ -std=c++17 -ffunction-sections -fdata-sections -Wl,--gc-sections \
    -I "$src/include" -I "$src/dit" -I "$vendor" -I "$vendor/include" \
    backend/tests/director_engine_abi112_test.cpp -o "$work/identities"
"$work/identities"
test -s "$work/identities"
echo "PASS staged ABI 113 identity and timed guide layout, wrapper and vendor patches"
compiler=${DIRECTOR_CXX:-c++}
"$compiler" -std=c++17 -c -fPIC -I "$src/include" -I "$vendor" -I "$vendor/include" \
    "$src/dit/DitEngine.cpp" -o "$work/DitEngine.o"
"$compiler" -std=c++17 -c -fPIC -DGGML_MAX_NAME=160 \
    -I "$vendor/include" -I "$vendor/src" -I "$vendor/thirdparty" \
    -I "$vendor/ggml/include" -I "$vendor/ggml/src" \
    "$vendor/src/pipeline/video.cpp" -o "$work/video.o"
test -s "$work/DitEngine.o"
test -s "$work/video.o"
file "$work/DitEngine.o" "$work/video.o"
if [[ "${DIRECTOR_CXX:-}" == *aarch64-linux-android* ]]; then
  for object in "$work/DitEngine.o" "$work/video.o"; do
    readelf -h "$object" | grep -q 'Machine:.*AArch64' ||
      { echo "Wrong Android native object architecture: $object" >&2; exit 1; }
  done
fi
echo "PASS experimental H3 continuation sampler compiled with Director identities and timed guides; ABI115 backend not yet compiled"
 "$src/include/DitEngine.h")" = 1
for expected in 'params->identity_rgb' 'gen.h3_identity_count = params->identity_count'; do
  if ! grep -Fq -- "$expected" "$src/dit/DitEngine.cpp"; then
    echo "ABI 113 patched engine is missing expected expression: $expected" >&2
    exit 1
  fi
done
# Apply final vendor fixes from the production engine build.
git -C "$vendor" apply --check "$src/dit/stable-diffusion.cpp.patch"
git -C "$vendor" apply "$src/dit/stable-diffusion.cpp.patch"
git -C "$vendor/ggml" apply --check "$src/dit/ggml.patch"
git -C "$vendor/ggml" apply "$src/dit/ggml.patch"
python3 backend/tests/director_layout.py "$vendor/src/model/diffusion/minimax_h3.hpp" "$work/layout.cpp"
c++ -std=c++17 -Wall -Wextra -Werror "$work/layout.cpp" -o "$work/layout"
"$work/layout"
c++ -std=c++17 -ffunction-sections -fdata-sections -Wl,--gc-sections \
    -I "$src/include" -I "$src/dit" -I "$vendor" -I "$vendor/include" \
    backend/tests/director_engine_abi112_test.cpp -o "$work/identities"
"$work/identities"
test -s "$work/identities"
echo "PASS staged ABI 113 identity and timed guide layout, wrapper and vendor patches"
compiler=${DIRECTOR_CXX:-c++}
"$compiler" -std=c++17 -c -fPIC -I "$src/include" -I "$vendor" -I "$vendor/include" \
    "$src/dit/DitEngine.cpp" -o "$work/DitEngine.o"
"$compiler" -std=c++17 -c -fPIC -DGGML_MAX_NAME=160 \
    -I "$vendor/include" -I "$vendor/src" -I "$vendor/thirdparty" \
    -I "$vendor/ggml/include" -I "$vendor/ggml/src" \
    "$vendor/src/pipeline/video.cpp" -o "$work/video.o"
test -s "$work/DitEngine.o"
test -s "$work/video.o"
file "$work/DitEngine.o" "$work/video.o"
if [[ "${DIRECTOR_CXX:-}" == *aarch64-linux-android* ]]; then
  for object in "$work/DitEngine.o" "$work/video.o"; do
    readelf -h "$object" | grep -q 'Machine:.*AArch64' ||
      { echo "Wrong Android native object architecture: $object" >&2; exit 1; }
  done
fi
echo "PASS staged ABI 113 Android engine and H3 video pipeline translation units"
