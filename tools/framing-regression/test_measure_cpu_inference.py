import json
import pathlib
import subprocess
import sys
import tempfile
import unittest

HARNESS = pathlib.Path(__file__).with_name("measure_cpu_inference.py")

class MeasurementTest(unittest.TestCase):
    def run_case(self, code, expected, timeout=5):
        with tempfile.TemporaryDirectory() as d:
            report = pathlib.Path(d)/"result.json"
            p = subprocess.run([sys.executable, str(HARNESS), "--report", str(report),
                                "--timeout", str(timeout), "--", sys.executable, "-c", code],
                               capture_output=True, text=True)
            self.assertEqual(p.returncode, expected, p.stderr)
            data = json.loads(report.read_text())
            self.assertFalse(data["output_quality_verified"])
            self.assertEqual(len(data["command_fingerprint"]["normalized_argv_sha256"]),64)
            self.assertEqual(data["command_fingerprint"]["anchor_option_count"],0)
            self.assertGreater(data["kernel_peak_child_rss_kib"], 0)
            return data, report.with_suffix(".log").read_text()

    def test_memory(self):
        data, log = self.run_case("import time; x=bytearray(64*1024*1024); print('fixture',flush=True); time.sleep(0.6)",0)
        self.assertGreaterEqual(data["kernel_peak_child_rss_kib"], 64*1024)
        self.assertGreater(data["samples"], 0)
        self.assertIn("fixture",log)

    def test_failure(self):
        data,_ = self.run_case("raise SystemExit(7)",1)
        self.assertEqual(data["exit_code"],7)

    def test_timeout(self):
        data,_ = self.run_case("import time; time.sleep(10)",124,1)
        self.assertTrue(data["timed_out"])

if __name__ == "__main__":
    unittest.main()
