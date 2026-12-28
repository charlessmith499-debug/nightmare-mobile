#!/usr/bin/env python3
"""Bind the existing signed-candidate ABI114 native artifacts, without packaging."""
import hashlib
import json
from pathlib import Path
import sys

PIN = "61ed272afbfc25e8e55ad8d0c1bded090a97a3d4"
CORE_SHA = "41ed232600a7d7a58091cf1106c0c9c2a23e4b3e898730c67c22fe4290be2dab"


def sha(p):
    with p.open("rb") as stream:
        return hashlib.file_digest(stream,"sha256").hexdigest()


def bind(studio, bundle):
    app = studio / "app/src/main"
    assert (bundle/"source.txt").read_text().split()[0] == PIN
    assert "DIT_ENGINE_ABI_VERSION 114" in (studio/"backend/src/DitEngine.h").read_text()
    manifest = (app/"assets/h3-av-engine/manifest.txt").read_text().split()
    engine = app/"assets/h3-av-engine/libdit_engine.so"
    core = app/"jniLibs/arm64-v8a/libstable_diffusion_core.so"
    assert manifest == ["114",str(engine.stat().st_size),sha(engine)]
    assert sha(engine) == sha(bundle/engine.name)
    assert sha(core) == CORE_SHA
    record = dict(abi=114,application_id="com.abrah.nightmare.h3studioav",native_source=PIN,
                  engine_sha256=sha(engine),backend_sha256=sha(core))
    for arch in ("79","81"):
        name=f"libggml-htp-v{arch}.so"
        staged=app/"assets/ditlibs"/name
        assert sha(staged)==sha(bundle/name)
        record[f"skel_{arch}"]=sha(staged)
    for name in ("libstudio_h3_vae.so","libstudio_h3_vae_vk.so","libstudio_h3_rpc.so"):
        assert sha(app/"jniLibs/arm64-v8a"/name)==sha(bundle/name)
    (app/"assets/director-studio-runtime.json").write_text(json.dumps(record,sort_keys=True)+"\n")
    print("DIRECTOR_H3_STUDIO_ABI114_RUNTIME_BOUND")


if __name__=="__main__":
    bind(Path(sys.argv[1]),Path(sys.argv[2]))
