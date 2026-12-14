"""Exercise the real staged worker's allocation cap and a successful graph."""
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time


def check(build):
    with tempfile.TemporaryDirectory(prefix="h3-budget-") as temp:
        root = Path(temp)
        socket = root / "rpc.sock"
        cap = root / "buffer.cap"
        marker = root / "cooling"
        cap.write_text(str(8 * 1024 * 1024))
        worker = subprocess.Popen(
            [build / "stage/libstudio_h3_rpc.so", socket, "CPU"],
            env=dict(os.environ,
                     NM_STUDIO_RPC_BUFFER_CAP_FILE=str(cap),
                     NM_STUDIO_RPC_COOLING_FILE=str(marker)))
        try:
            deadline = time.monotonic() + 10
            while not socket.is_socket():
                if worker.poll() is not None or time.monotonic() > deadline:
                    raise RuntimeError("Worker unavailable")
                time.sleep(0.02)
            subprocess.run([build / "test_studio_rpc", socket, "--budget"],
                           check=True, timeout=30)
            graphs, compute, cooling, peak = map(int, (root / "cooling.times").read_text().split())
            if graphs != 2 or compute <= 0 or peak <= 0:
                raise RuntimeError("Successful graph evidence missing after allocation refusal")
            print(f"Two correct graphs after memory pressure, worker peak {peak} KiB")
            if worker.wait(timeout=5):
                raise RuntimeError("Worker exited unsuccessfully")
        finally:
            if worker.poll() is None:
                worker.kill()
                worker.wait(timeout=3)


if __name__ == "__main__":
    check(Path(sys.argv[1]).resolve())
