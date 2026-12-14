"""Linux host comparison of client and worker peak RSS, without Android or H3 weights."""
import os
from pathlib import Path
import subprocess
import struct
import sys
import tempfile
import time


def peak(process, deadline):
    while time.monotonic() < deadline:
        pid, status, usage = os.wait4(process.pid, os.WNOHANG)
        if pid:
            process.returncode = os.waitstatus_to_exitcode(status)
            if process.returncode:
                raise RuntimeError(f"{process.args[0]} exited {process.returncode}")
            return usage.ru_maxrss
        time.sleep(0.01)
    raise TimeoutError(process.args[0])


def fixture(path):
    # GGUF v3, one I8 tensor, default 32-byte alignment. Same bytes as
    # test_studio_rpc's first transfer; its second pass intentionally differs.
    size=32*1024*1024+113
    name=b"studio.weight"
    header=(b"GGUF"+struct.pack("<IQQ",3,1,0)+struct.pack("<Q",len(name))+name+
            struct.pack("<IQIQ",1,size,24,0))
    block=bytes((i*31+i//257)%251 for i in range(257*251))
    with path.open("wb") as f:
        f.write(header+b"\0"*((-len(header))%32))
        q,r=divmod(size,len(block))
        for _ in range(q): f.write(block)
        f.write(block[:r])


def run(build):
    with tempfile.TemporaryDirectory(prefix="studio-") as temp:
        path = Path(temp) / "rpc.sock"
        model=Path(temp)/"weights.gguf"
        fixture(model)
        log=Path(temp)/"worker.log"
        env=dict(os.environ,NM_STUDIO_RPC_WEIGHTS=str(model))
        with log.open("wb") as output:
            worker = subprocess.Popen([build / "stage/libstudio_h3_rpc.so", path, "CPU"],
                                      env=env, stdout=output, stderr=subprocess.STDOUT)
        client = None
        try:
            deadline = time.monotonic() + 30
            while not path.is_socket():
                if worker.poll() is not None or time.monotonic() >= deadline:
                    raise RuntimeError("Worker unavailable")
                time.sleep(0.01)
            client = subprocess.Popen([build / "test_studio_rpc", path, "--transfer"], env=dict(os.environ,NM_STUDIO_RPC_LOCAL_LOOKUP="1"))
            client_peak = peak(client, deadline)
            worker_peak = peak(worker, deadline)
            assert "Studio RPC verified local weight reuse" in log.read_text(), log.read_text()
            print(f"Verified local weights plus fallback, peak RSS (KiB) client={client_peak} worker={worker_peak}")
        finally:
            for process in (client, worker):
                if process and process.poll() is None:
                    process.kill()
                    process.wait(timeout=3)


if __name__ == "__main__":
    run(Path(sys.argv[1]).resolve())
