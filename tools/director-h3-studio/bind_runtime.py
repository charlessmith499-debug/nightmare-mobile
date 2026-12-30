#!/usr/bin/env python3
"""Bind the existing signed-candidate ABI114 native artifacts, without packaging."""
import hashlib
import json
from pathlib import Path
import sys
import shutil

PIN = "61ed272afbfc25e8e55ad8d0c1bded090a97a3d4"
ABI115_COMMIT = "dbf678834431ef13f6ac67030cf4f50473f9fc45"
ABI115_RUN = 52783084688
ABI115_HASHES = {
    "libdit_engine.so": "5348cd3ed703727aebb47b2accf266f335b727b41b0eabf06f6b602ed7978429",
    "libstable_diffusion_core.so": "eb469dc56d62e41e95b061d241ebb1d4d5e38d905e2fb97a89f98ac549593197",
    "libggml-htp-v81.so": "88e4b8f261dd56ba51e90f0e5da5b489412be63d08304950403504ca77b58c5f",
}
CORE_SHA = "41ed232600a7d7a58091cf1106c0c9c2a23e4b3e898730c67c22fe4290be2dab"


def sha(p):
    with p.open("rb") as stream:
        return hashlib.file_digest(stream,"sha256").hexdigest()


def bind(studio, bundle, abi115=None):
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
    if abi115 is not None:
        # The native pair has already passed the exact full layout comparison.
        # Never mix only an engine or only a backend with the original pair.
        sources = {}
        for name, digest in ABI115_HASHES.items():
            source, = abi115.rglob(name)
            assert sha(source) == digest, name
            with source.open("rb") as stream:
                elf = stream.read(64)
            if "htp" not in name:
                assert elf[:6] == b"\x7fELF\x02\x01" and int.from_bytes(elf[18:20], "little") == 183
            sources[name] = source
        # Native handoff protocol and v79 DSP source are unchanged by the
        # sampler-only port. Keep the separately verified original helpers.
        destinations = {engine.name: engine, core.name: core,
                        "libggml-htp-v81.so": app/"assets/ditlibs/libggml-htp-v81.so"}
        for name, dest in destinations.items():
            shutil.copyfile(sources[name], dest)
        (app/"assets/h3-av-engine/manifest.txt").write_text(f"115 {engine.stat().st_size} {sha(engine)}\n")
        record.update(abi=115, native_source=ABI115_COMMIT, native_run=ABI115_RUN,
                      engine_sha256=sha(engine), backend_sha256=sha(core),
                      skel_81=sha(destinations["libggml-htp-v81.so"]))
    (app/"assets/director-studio-runtime.json").write_text(json.dumps(record,sort_keys=True)+"\n")
    print(f"DIRECTOR_H3_STUDIO_ABI{record['abi']}_RUNTIME_BOUND")


if __name__=="__main__":
    bind(Path(sys.argv[1]), Path(sys.argv[2]), Path(sys.argv[3]) if len(sys.argv) == 4 else None)
