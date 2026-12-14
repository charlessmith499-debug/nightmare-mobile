#!/usr/bin/env python3
"""Stage ABI113 native inputs into an isolated package checkout.
No signing or APK creation. Exact revision by default; explicitly verified Android-only successors may reuse native inputs.
Usage: stage_h3_bridge_inputs.py collect|embed <repo> <bundle> [native-root cpu-exe gpu-exe | --verified-native-source SHA]
"""
from pathlib import Path
import hashlib, re, shutil, subprocess, sys

mode, repo, bundle, *extra = sys.argv[1:]
repo, bundle = Path(repo).resolve(), Path(bundle).resolve()
def digest(p):
    h=hashlib.sha256()
    with p.open("rb") as f:
        for block in iter(lambda:f.read(1024*1024), b""):
            h.update(block)
    return h.hexdigest()
def git(*args):
    return subprocess.check_output(["git","-C",str(repo),*args],text=True).strip()
def checked_elf(p):
    with p.open("rb") as f:
        h=f.read(64)
    # ELF64 little endian; ARM64 host executable or shared library.
    if len(h)!=64 or h[:6]!=b"\x7fELF\x02\x01" or int.from_bytes(h[18:20],"little")!=183:
        raise RuntimeError(f"invalid ARM64 ELF: {p.name}")
    if p.stat().st_size<4096: raise RuntimeError(f"short ELF: {p.name}")
def source_id(commit=None):
    # Identify the actual compiled native source, not an Android-only successor.
    return hashlib.sha256(("studio-h3-abi113-v1\n"+(commit or git("rev-parse","HEAD"))+"\n").encode()).hexdigest()

# Deliberately narrow exception. Native inputs, ABI patches, Gradle, signing,
# upstream pins, runtime manifests and native-facing Kotlin are NOT allowed.
ANDROID_DOWNLOAD_ONLY = {
    "app/src/main/java/com/abrah/nightmare/ModelInstaller.kt",
    "app/src/main/java/com/abrah/nightmare/bridge/StudioDiffusionWeights.kt",
    "app/src/main/java/com/abrah/nightmare/bridge/StudioVaeWeights.kt",
    "app/src/test/java/com/abrah/nightmare/StudioDownloadRecoveryTest.kt",
    ".github/workflows/h3-studio-av-check.yml",
    ".github/workflows/h3-av-native-reuse-check.yml",
    "tools/stage_h3_bridge_inputs.py",
    "tools/test_h3_native_reuse.py",
}
def verify_native_source(commit):
    if not re.fullmatch(r"[0-9a-f]{40}", commit):
        raise RuntimeError("expected full native source SHA")
    if git("rev-parse",commit+"^{commit}") != commit:
        raise RuntimeError("unrecognized native source")
    if subprocess.call(["git","-C",str(repo),"merge-base","--is-ancestor",commit,"HEAD"]):
        raise RuntimeError("native source must be an ancestor of package source")
    changed=set(git("diff","--no-renames","--name-only",commit,"HEAD","--").splitlines())
    if changed-ANDROID_DOWNLOAD_ONLY:
        raise RuntimeError("native reuse forbidden: "+", ".join(sorted(changed-ANDROID_DOWNLOAD_ONLY)))
    # Staging intentionally applies the existing ABI patches before embedding.
    # Verify tracked revisions here, not the disposable staging worktree.
    return commit
names=["libdit_engine.so","libggml-htp-v79.so","libggml-htp-v81.so","libstudio_h3_vae.so","libstudio_h3_vae_vk.so","libstudio_h3_rpc.so"]
if mode=="collect":
    if len(extra)!=3: raise SystemExit("collect requires native app root, CPU and GPU executable")
    native,cpu,gpu=map(Path,extra)
    bundle.mkdir(parents=True,exist_ok=False)
    sources=[native/"jniLibs/arm64-v8a/libdit_engine.so",native/"assets/ditlibs/libggml-htp-v79.so",
        native/"assets/ditlibs/libggml-htp-v81.so",cpu,gpu,cpu.parent/"libstudio_h3_rpc.so"]
    # DSP skels are Hexagon ELF; only validate host binaries as AArch64.
    for name,p in zip(names,sources):
        if "htp" not in name: checked_elf(p)
        elif not p.is_file() or p.stat().st_size<4096: raise RuntimeError("missing DSP library")
        shutil.copyfile(p,bundle/name)
    (bundle/"source.txt").write_text(git("rev-parse","HEAD")+"\n"+source_id()+"\n")
    (bundle/"SHA256SUMS").write_text("".join(f"{digest(bundle/n)}  {n}\n" for n in names+["source.txt"]))
elif mode=="embed":
    if not extra:
        native_source=git("rev-parse","HEAD")
    elif len(extra)==2 and extra[0]=="--verified-native-source":
        native_source=verify_native_source(extra[1])
    else:
        raise SystemExit("embed expects no extra arguments or --verified-native-source SHA")
    if (bundle/"source.txt").read_text().split()!=[native_source,source_id(native_source)]:
        raise RuntimeError("native artifacts do not match this checkout")
    expected={n:digest(bundle/n) for n in names+["source.txt"]}
    sums=(bundle/"SHA256SUMS").read_text().splitlines()
    if sorted(sums)!=sorted(f"{h}  {n}" for n,h in expected.items()):
        raise RuntimeError("native bundle checksum mismatch")
    for name in names:
        if "htp" not in name: checked_elf(bundle/name)
    app=repo/"app/src/main"
    engine=app/"assets/h3-av-engine"
    vae=app/"assets/h3-vae-runtime"
    dsp=app/"assets/ditlibs"
    jni=app/"jniLibs/arm64-v8a"
    for d in (engine,vae,dsp,jni): d.mkdir(parents=True,exist_ok=True)
    shutil.copyfile(bundle/names[0],engine/names[0])
    for n in names[1:3]: shutil.copyfile(bundle/n,dsp/n)
    for n in names[3:]: shutil.copyfile(bundle/n,jni/n)
    (engine/"manifest.txt").write_text(f"113 {(engine/names[0]).stat().st_size} {expected[names[0]]}\n")
    (vae/"manifest.txt").write_text(f"v1 {source_id(native_source)} {expected[names[3]]}\n")
    (vae/"vulkan-manifest.txt").write_text(f"v1 {source_id(native_source)} {expected[names[4]]}\n")
    rpc=app/"assets/h3-rpc-runtime"
    rpc.mkdir(parents=True,exist_ok=True)
    (rpc/"manifest.txt").write_text(f"v1 {source_id(native_source)} {expected[names[5]]}\n")
    # Keep identical native bytes: runtime checks signed manifest hashes.
    gradle=repo/"app/build.gradle.kts"
    text=gradle.read_text(encoding="utf-8-sig")
    anchor='keepDebugSymbols += "**/libstable_diffusion_core.so"'
    if text.count(anchor)!=1: raise RuntimeError("missing packaging anchor")
    text=text.replace(anchor,anchor+'\n            keepDebugSymbols += "**/libstudio_h3_vae*.so"\n            keepDebugSymbols += "**/libstudio_h3_rpc.so"')
    gradle.write_text(text,encoding="utf-8-sig")
else:
    raise SystemExit("mode must be collect or embed")
print("Verified ABI113 native input",mode,"for",git("rev-parse","HEAD"))
