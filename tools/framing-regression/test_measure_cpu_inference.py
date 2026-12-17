import json
import pathlib
import subprocess
import sys
import tempfile
import unittest
from measure_cpu_inference import native_progress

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

    def test_observed_progress_not_loading_or_anchor(self):
        s=native_progress("generate_video 256x384x22\n| 1/4 - 45.00MB/s\n")
        self.assertEqual(s["native_dimensions"],[256,384,22])
        self.assertEqual(s["sampling_steps_observed"],[])
        self.assertEqual(s["stage"],"native_video_request")
        s=native_progress("\r |====| 1/4 - 429.20s/it\n| 2/4 - 428.00s/it",s)
        self.assertEqual(s["sampling_steps_observed"],[1,2])
        self.assertEqual(s["stage"],"sampling")
        s=native_progress("valid comparison, updates=4/4",s)
        self.assertEqual(s["sampling_steps_observed"],[1,2])
        self.assertEqual(s["stage"],"sampling")
        s=native_progress("sampling completed, taking 1724.18s",s)
        self.assertEqual(s["stage"],"sampling_completed")
        s=native_progress("decode_first_stage completed, taking 172.66s\ngenerate_video completed in 1941.60s\nsave result video to result.avi",s)
        self.assertEqual(s["stage"],"native_save_logged")
        self.assertEqual(s["sampling_steps_observed"],[1,2])

    def test_live_heartbeat_no_raw_log(self):
        with tempfile.TemporaryDirectory() as d:
            report=pathlib.Path(d)/"result.json"
            code="import time; print('private fixture prompt'); print('generate_video 256x384x22'); print('| 1/4 - 3.0s/it',flush=True); time.sleep(.8)"
            p=subprocess.run([sys.executable,str(HARNESS),"--report",str(report),"--timeout","5",
                              "--heartbeat-seconds","0.2","--",sys.executable,"-c",code],
                             capture_output=True,text=True)
            self.assertEqual(p.returncode,0,p.stderr)
            rows=[json.loads(line) for line in p.stdout.splitlines()]
            heartbeats=[x for x in rows if "cpu_render_heartbeat" in x]
            self.assertGreater(len(heartbeats),0)
            self.assertNotIn("private fixture prompt",p.stdout)
            self.assertIn("private fixture prompt",report.with_suffix(".log").read_text())
            self.assertEqual(json.loads(report.read_text())["heartbeat_count"],len(heartbeats))
            self.assertEqual(heartbeats[-1]["native_progress"]["sampling_steps_observed"],[1])
            self.assertFalse(heartbeats[-1]["release_approved"])

    def test_timeout(self):
        data,_ = self.run_case("import time; time.sleep(10)",124,1)
        self.assertTrue(data["timed_out"])

if __name__ == "__main__":
    unittest.main()
