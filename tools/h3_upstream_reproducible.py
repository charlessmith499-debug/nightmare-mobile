#!/usr/bin/env python3
"""Backport upstream reproducible backend builds (c37edfaa), after ABI113 staging.

Keep H3-specific sources and pinned dependencies unchanged. Apply only the
upstream compiler path mapping and Rust toolchain settings.
"""
from pathlib import Path
import sys

def once(source, old, new):
    if source.count(old) != 1:
        raise ValueError("Expected a unique upstream reproducibility anchor: " + repr(old))
    return source.replace(old, new, 1)

def integrate(root):
    base = Path(root) / "backend"
    cmake = base / "CMakeLists.txt"
    build = base / "build.sh"
    c = cmake.read_bytes()
    newline = b"\r\n" if b"\r\n" in c else b"\n"
    old = b"    -fvisibility=hidden" + newline
    c = once(c, old, old + b"    -ffile-prefix-map=${CMAKE_CURRENT_SOURCE_DIR}=backend" + newline)
    s = build.read_text(encoding="utf-8")
    s = once(s, '''if command -v rustup >/dev/null; then
    rustup target list --installed | grep -qx aarch64-linux-android''',
        '''# Upstream #166: pinned release Rust toolchain.
RUST_VERSION=1.91.0
if command -v rustup >/dev/null && rustup toolchain list | grep -q "^$RUST_VERSION-"; then
    export RUSTUP_TOOLCHAIN=$RUST_VERSION
fi
have_rust="$(rustc --version | cut -d' ' -f2)"
[ "$have_rust" = "$RUST_VERSION" ] || die "Reproducible backend requires rustc $RUST_VERSION"
if command -v rustup >/dev/null; then
    rustup target list --installed | grep -qx aarch64-linux-android''')
    s = once(s, '# --- NDK --------------------------------------------------------------------------------------',
        '''# Upstream #166: fixed paths in Rust objects, including cargo dependencies.
export CARGO_ENCODED_RUSTFLAGS="--remap-path-prefix=$(native "${CARGO_HOME:-$HOME/.cargo}")=/cargo""--remap-path-prefix=$(native "$HERE")=backend"
unset RUSTFLAGS

# --- NDK --------------------------------------------------------------------------------------''')
    cmake.write_bytes(c)
    build.write_text(s, encoding="utf-8")

if __name__ == "__main__":
    integrate(sys.argv[1] if len(sys.argv) > 1 else ".")
\x1f'"--remap-path-prefix=$(native "$HERE")=backend"
unset RUSTFLAGS

# --- NDK --------------------------------------------------------------------------------------''')
    cmake.write_bytes(c)
    build.write_text(s, encoding="utf-8")

if __name__ == "__main__":
    integrate(sys.argv[1] if len(sys.argv) > 1 else ".")
