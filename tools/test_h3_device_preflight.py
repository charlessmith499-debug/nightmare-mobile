import contextlib
import io
from pathlib import Path
import unittest
from unittest.mock import patch

import h3_device_preflight as check


class PreflightTest(unittest.TestCase):
    package = f"package: name='{check.PACKAGE}' versionCode='685' versionName='test'"
    cert = "Signer #1 certificate SHA-256 digest: " + check.PERMANENT

    def test_single_signer_and_package(self):
        self.assertEqual(check.identity(self.package, self.cert), (685, check.PERMANENT))
        with self.assertRaises(ValueError):
            check.identity(self.package.replace(check.PACKAGE, "different"), self.cert)
        for invalid in ["", self.cert[:-2], self.cert + "\n" + self.cert.replace("#1", "#2")]:
            with self.assertRaises(ValueError):
                check.identity(self.package, invalid)

    def test_features_shared_between_cores(self):
        sample = check.capabilities("Features : asimd i8mm\nFeatures : asimd asimddp",
                                    "MemAvailable:  102400 kB\nMemTotal: 204800 kB",
                                    "feature:android.hardware.vulkan.version=4206592")
        self.assertIn("100/200 MiB", sample)
        self.assertIn("features asimd | Vulkan 1.3", sample)
        self.assertIn("unconfirmed | Vulkan unknown", check.capabilities("", "", ""))

    def test_device_read_only_and_cleanup_on_verify_failure(self):
        pulled = []

        def fake_run(tool, *args):
            if tool == "adb":
                self.assertEqual(args[:2], ("-s", "fake"))
                if args[2] == "pull":
                    self.assertEqual(args[3], "/test/base.apk")
                    pulled.append(args[4])
                    args[4].touch()
                else:
                    self.assertEqual(args[2], "shell")
                    if args[3:5] == ("pm", "path"):
                        self.assertEqual(args[5], check.PACKAGE)
                        return "package:/test/split.apk\npackage:/test/base.apk"
                return ""
            self.assertEqual(tool.name, "apksigner")
            raise ValueError("bad signature")

        with patch.object(check, "run", fake_run), contextlib.redirect_stdout(io.StringIO()):
            with self.assertRaisesRegex(ValueError, "bad signature"):
                check.device(Path("."), "adb", "fake")
        self.assertEqual(len(pulled), 1)
        self.assertFalse(pulled[0].parent.exists())

    def test_both_devices_must_match(self):
        for signer, status in [(check.PERMANENT, 0), ("0" * 64, 1)]:
            output = io.StringIO()
            with patch("sys.argv", ["tool", "--device", "first", "--device", "second"]), \
                    patch.object(check, "device", side_effect=[(685, signer), (684, check.PERMANENT)]), \
                    contextlib.redirect_stdout(output):
                self.assertEqual(check.main(), status)
            self.assertEqual("above 685" in output.getvalue(), status == 0)


if __name__ == "__main__":
    unittest.main()
