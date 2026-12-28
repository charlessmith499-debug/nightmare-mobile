"""Bind a future signed phone APK to the exact ABI 113 runtime it can activate.

This tool does not build, sign, or publish an APK.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import struct
import zipfile

BACKEND = "libstable_diffusion_core.so"
ENGINE = "libdit_engine.so"
ENGINE_ZIP = "dit-engine-abi113.zip"
SKELS = ("libggml-htp-v79.so", "libggml-htp-v81.so")
MANIFEST = "director-abi113-manifest.json"
FILES = (BACKEND, ENGINE_ZIP, ENGINE, *SKELS)
LIMIT = 128 * 1024 * 1024
TOTAL = 192 * 1024 * 1024


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def verify_upgrade_identity(gradle, installed_id):
    """Fail before build if the checked-out source targets another installed app."""
    pattern = r"[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*)+"
    require(re.fullmatch(pattern, installed_id) is not None,
            "Supply the installed phone APK application ID")
    # Accept only the unambiguous literal default ID used by this project.
    # If Gradle later computes IDs or adds variant suffixes, fail closed until
    # the release gate understands those variants.
    source = Path(gradle).read_text()
    declarations = re.findall(r"(?m)^\s*applicationId\s*=\s*([^\n]+)", source)
    require(len(declarations) == 1 and
            not re.search(r"(?m)^\s*applicationIdSuffix\b", source),
            "Ambiguous phone application ID in Gradle source")
    match = re.fullmatch(r'\s*"(' + pattern + r')"\s*(?://[^\n]*)?', declarations[0])
    require(match is not None, "Phone application ID must be a verified literal")
    built_id = match.group(1)
    require(built_id == installed_id,
            f"Upgrade blocked: source targets {built_id}, installed app is {installed_id}. "
            "Integrate the correct phone baseline before packaging; do not uninstall the existing app.")
    print(f"Phone source and installed application ID agree: {built_id}")
    return built_id


def digest(stream):
    result = hashlib.sha256()
    for chunk in iter(lambda: stream.read(65536), b""):
        result.update(chunk)
    return result.hexdigest()


def hash_file(path):
    with path.open("rb") as stream:
        return digest(stream)


def check_elf(path):
    with path.open("rb") as stream:
        header = stream.read(20)
    require(len(header) == 20 and header[:7] == b"\x7fELF\x02\x01\x01"
            and struct.unpack_from("<HH", header, 16) == (3, 183),
            f"Not arm64 ET_DYN: {path.name}")


def validate(root):
    root = Path(root)
    require({p.name for p in root.iterdir()} == set(FILES) | {MANIFEST},
            "Unexpected or incomplete paired runtime payload")
    require(all(p.is_file() and not p.is_symlink() for p in root.iterdir()),
            "Payload must contain only regular files")
    require((root / MANIFEST).stat().st_size <= 65536, "Oversized manifest")
    manifest = json.loads((root / MANIFEST).read_text())
    require(manifest["schema"] == 1 and manifest["native_abi"] == 113
            and manifest["architecture"] == "arm64-v8a", "Incorrect runtime contract")
    for key in ("backend_run", "engine_run"):
        require(isinstance(manifest[key], str) and re.fullmatch(r"[1-9][0-9]*", manifest[key]),
                f"Invalid {key}")
    records = manifest["files"]
    require(len(records) == len(FILES) and {r["name"] for r in records} == set(FILES),
            "Invalid manifest file list")
    total = (root / MANIFEST).stat().st_size
    hashes = {}
    for record in records:
        f = root / record["name"]
        size = f.stat().st_size
        require(1024 < size <= LIMIT and record["bytes"] == size, f"Wrong size: {f.name}")
        total += size
        hashes[f.name] = hash_file(f)
        require(hashes[f.name] == record["sha256"].lower(), f"Wrong digest: {f.name}")
    require(total <= TOTAL, "Phone importer payload limit exceeded")
    check_elf(root / BACKEND)
    check_elf(root / ENGINE)
    with zipfile.ZipFile(root / ENGINE_ZIP) as z:
        require(z.namelist() == [ENGINE], "Unexpected nested engine ZIP entries")
        require(z.getinfo(ENGINE).file_size == (root / ENGINE).stat().st_size,
                "Nested engine size mismatch")
        with z.open(ENGINE) as stream:
            require(digest(stream) == hashes[ENGINE], "Nested engine digest mismatch")
    return manifest, hashes


def stage(root, app):
    _, hashes = validate(root)
    app = Path(app)
    native = app / "src/main/jniLibs/arm64-v8a"
    require(not (native / ENGINE).exists(), "Stale bundled engine; import the matching runtime instead")
    # Ordinary ABI 111 rendering still uses assets/ditlibs before activation.
    # Keep those stock skels intact; the paired ZIP supplies the ABI 113
    # replacements only through the verified on-phone activation transaction.
    native.mkdir(parents=True, exist_ok=True)
    out = native / BACKEND
    shutil.copyfile(Path(root) / BACKEND, out)
    require(hash_file(out) == hashes[BACKEND], "Native backend staging failed")


def verify_apk(root, app, apk, runtime):
    manifest, hashes = validate(root)
    with zipfile.ZipFile(apk) as z:
        names = z.namelist()
        require(len(names) == len(set(names)), "Duplicate APK entries")
        require(all(n.startswith("lib/arm64-v8a/") for n in names if n.startswith("lib/")),
                "Unexpected APK ABI")
        require("lib/arm64-v8a/" + ENGINE not in names, "APK has an obsolete bundled engine")
        backend_path = f"lib/arm64-v8a/{BACKEND}"
        require(backend_path in names, "Missing APK backend")
        with z.open(backend_path) as stream:
            require(digest(stream) == hashes[BACKEND], "APK/runtime backend mismatch")
        # Compare ordinary assets to the pinned release assets fetched before
        # Gradle. Runtime skels in the separate import ZIP are already hashed
        # by validate(); do not install them before the ABI 113 engine.
        for name in SKELS:
            path = f"assets/ditlibs/{name}"
            stock = Path(app) / "src/main" / path
            require(stock.is_file() and path in names, f"Missing ordinary skel: {name}")
            with z.open(path) as stream:
                require(digest(stream) == hash_file(stock), f"APK ordinary skel mismatch: {name}")
        for name in ("libnmjs.so", "libnmqnn.so"):
            require(f"lib/arm64-v8a/{name}" in names, f"Missing phone JNI: {name}")
        require(any(n.startswith("assets/npu/canary_") for n in names),
                "Missing packaged NPU canary assets")
    runtime = Path(runtime)
    runtime.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(runtime, "w", compression=zipfile.ZIP_STORED) as z:
        for name in (*FILES, MANIFEST):
            z.write(Path(root) / name, name)
    print(f"APK bound to native ABI 113 engine run {manifest['engine_run']}, backend run {manifest['backend_run']}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)
    identity = sub.add_parser("check-upgrade-identity")
    identity.add_argument("gradle", type=Path)
    identity.add_argument("installed_id")
    check = sub.add_parser("check")
    check.add_argument("pair", type=Path)
    st = sub.add_parser("stage")
    st.add_argument("pair", type=Path)
    st.add_argument("app", type=Path)
    apk = sub.add_parser("verify-apk")
    apk.add_argument("pair", type=Path)
    apk.add_argument("app", type=Path)
    apk.add_argument("apk", type=Path)
    apk.add_argument("runtime", type=Path)
    args = parser.parse_args()
    if args.command == "check-upgrade-identity":
        verify_upgrade_identity(args.gradle, args.installed_id)
    elif args.command == "check":
        validate(args.pair)
    elif args.command == "stage":
        stage(args.pair, args.app)
    else:
        verify_apk(args.pair, args.app, args.apk, args.runtime)
