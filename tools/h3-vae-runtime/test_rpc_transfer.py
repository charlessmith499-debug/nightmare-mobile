"""Linux host comparison of client and worker peak RSS, without Android or H3 weights."""
import os
from pathlib import Path
import subprocess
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


def run(build):
    with tempfile.TemporaryDirectory(prefix="studio-") as temp:
        path = Path(temp) / "rpc.sock"
        worker = subprocess.Popen([build / "stage/libstudio_h3_rpc.so", path, "CPU"])
        client = None
        try:
            deadline = time.monotonic() + 30
            while not path.is_socket():
                if worker.poll() is not None or time.monotonic() >= deadline:
                    raise RuntimeError("Worker unavailable")
                time.sleep(0.01)
            client = subprocess.Popen([build / "test_studio_rpc", path, "--transfer"])
            client_peak = peak(client, deadline)
            worker_peak = peak(worker, deadline)
            print(f"Peak RSS (KiB) client={client_peak} worker={worker_peak}")
        finally:
            for process in (client, worker):
                if process and process.poll() is None:
                    process.kill()
                    process.wait(timeout=3)


if __name__ == "__main__":
    run(Path(sys.argv[1]).resolve())
