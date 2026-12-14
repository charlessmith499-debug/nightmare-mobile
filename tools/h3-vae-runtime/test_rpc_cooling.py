"""Host-only GGML smoke test. Pass the CMake build directory as argv[1]."""
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time


def check(build, cancel):
    with tempfile.TemporaryDirectory(prefix="h3-") as temp:
        root = Path(temp)
        marker = root / "cooling"
        socket = root / "rpc.sock"
        times = root / "cooling.times"
        marker.touch()
        # Simulate exec from a large Android process. A tiny two-graph worker
        # must not report this launcher's 64 MiB high-water mark as its own.
        launcher = "import os,sys; a=bytearray(64*1024*1024); os.execv(sys.argv[1],sys.argv[1:])"
        worker = subprocess.Popen([sys.executable, "-c", launcher,
                                   build / "stage/libstudio_h3_rpc.so", socket, "CPU"],
                                  env=dict(os.environ, NM_STUDIO_RPC_COOLING_FILE=str(marker)))
        client = None
        try:
            deadline = time.monotonic() + 5
            while not socket.is_socket():
                if worker.poll() is not None or time.monotonic() > deadline:
                    raise RuntimeError("Studio RPC worker did not start")
                time.sleep(0.02)
            client = subprocess.Popen([build / "test_studio_rpc", socket])
            time.sleep(0.8)
            if worker.poll() is not None or client.poll() is not None or times.exists():
                raise RuntimeError("RPC graph did not wait at the cooling barrier")
            if cancel:
                # Stop the test client separately to avoid a deliberate GGML
                # transport failure when terminating the suspended server.
                client.terminate()
                client.wait(timeout=3)
                worker.terminate()
                worker.wait(timeout=3)
                if times.exists():
                    raise RuntimeError("Cancelled work was counted")
                print("Worker stopped while cooling, no completed graph recorded")
            else:
                marker.unlink()
                if client.wait(timeout=10) != 0:
                    raise RuntimeError("Studio RPC graph result failed")
                graphs, compute, cooling, peak = map(int, times.read_text().split())
                if graphs != 2 or compute <= 0 or cooling < 200000 or peak <= 0:
                    raise RuntimeError("Invalid worker timings")
                if peak >= 64 * 1024:
                    raise RuntimeError(f"Unexpected tiny graph peak {peak} KiB, check inherited launcher RSS")
                print(f"Same worker completed {graphs} graphs, compute {compute} us, cooling {cooling} us")
        finally:
            for process in (client, worker):
                if process is not None and process.poll() is None:
                    process.kill()
                    process.wait(timeout=3)


if __name__ == "__main__":
    for cancelled in (False, True):
        check(Path(sys.argv[1]).resolve(), cancelled)
