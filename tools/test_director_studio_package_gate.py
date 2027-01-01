"""Exercise the real development-branch package gate without assembling an APK."""
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
GATE = ROOT / "tools/director_package_gate.sh"
APPROVAL = ".github/director-package-approval.json"
TABLET_APPROVAL = ".github/director-tablet-package-approval.json"
WORKFLOWS = {
    "1": "director-h3-studio-integration.yml",
    "2": "nightmare-director-h3-import.yml",
    "3": "director-phone-bridge-tests.yml",
    "4": "director-shot-text-tests.yml",
    "5": "director-tablet-plugin-compile.yml",
    "6": "director-package-preflight.yml",
    "52783084688": "director-abi115-studio-native.yml",
}
REQUIRED = {
    "1": ["compose-and-test (114)", "compose-and-test (115)"],
    "5": ["tablet-plugin-source", "photo-model-inference"],
    "52783084688": ["core", "engine", "pair"],
}


class StudioPackageGateTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.repo = Path(self.tmp.name) / "repo"
        self.repo.mkdir()
        self.bin = Path(self.tmp.name) / "bin"
        self.bin.mkdir()
        self.git("init", "-q")
        self.git("config", "user.name", "Director gate test")
        self.git("config", "user.email", "gate@example.invalid")
        for name in ("app/phone", "backend/core", "backend-patches/native",
                     "NightmareDirector/scene", "NightmareDirector/android_wifi_direct_plugin/plugin",
                     "tools/director-h3-studio/compose.py", "tools/director_photo/models.py"):
            self.write(name, "verified\n")
        self.commit("verified source")
        self.base = self.git("rev-parse", "HEAD")
        self.responses = {}
        for run, workflow in WORKFLOWS.items():
            self.responses[run] = dict(path=".github/workflows/" + workflow,
                head_branch="nightmare-director-wifidirect-build", head_sha=self.base,
                status="completed", conclusion="success")
            self.responses[run + "/jobs?per_page=100"] = {"jobs": [
                dict(name=name, status="completed", conclusion="success")
                for name in REQUIRED.get(run, [])]}
        self.mock = self.bin / "gh"
        self.mock.write_text(
            "#!/usr/bin/env python3\n"
            "import json, os, sys\n"
            "key=sys.argv[-1].split('/actions/runs/',1)[1]\n"
            "print(json.dumps(json.load(open(os.environ['RUN_FIXTURES']))[key]))\n")
        self.mock.chmod(0o755)
        self.fixture_path = Path(self.tmp.name) / "responses.json"

    def git(self, *args):
        return subprocess.check_output(["git", "-C", str(self.repo), *args], text=True).strip()

    def write(self, name, text):
        p = self.repo / name
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(text)

    def commit(self, message):
        self.git("add", ".")
        self.git("commit", "-qm", message)

    def approve(self, source=None, phrase="ALL APPROVED FEATURES VERIFIED", extra_change=False, record_path=APPROVAL):
        record = dict(schema=1, approved_source_sha=source or self.git("rev-parse", "HEAD"),
            approval=phrase, preflight_run="6", production_run="1", importer_run="2", bridge_run="3",
            godot_run="4", tablet_plugin_run="5")
        self.write(record_path, json.dumps(record))
        if extra_change:
            self.write("app/phone", "untested phone code\n")
        self.commit("request approved package")

    def run_gate(self, event="push", **overrides):
        self.fixture_path.write_text(json.dumps(self.responses))
        sha = self.git("rev-parse", "HEAD")
        env = dict(os.environ, PATH=str(self.bin) + os.pathsep + os.environ["PATH"],
                   RUN_FIXTURES=str(self.fixture_path), GITHUB_REPOSITORY="test/director",
                   GITHUB_REF="refs/heads/nightmare-director-wifidirect-build",
                   GITHUB_EVENT_NAME=event, GITHUB_SHA=sha, APPROVED_SHA="",
                   APPROVAL="", PREFLIGHT_RUN="", PRODUCTION_RUN="", IMPORTER_RUN="", BRIDGE_RUN="",
                   GODOT_RUN="", TABLET_PLUGIN_RUN="")
        env.update(overrides)
        return subprocess.run(["bash", str(GATE), "studio115"], cwd=self.repo,
                              env=env, capture_output=True, text=True)

    def assert_blocked(self, **kwargs):
        r = self.run_gate(**kwargs)
        self.assertNotEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertNotIn("DIRECTOR_STUDIO_ABI115_PACKAGE_SOURCE_VERIFIED", r.stdout)

    def test_approval_record_only_push_accepts_all_verified_inputs(self):
        self.approve()
        r = self.run_gate()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn("DIRECTOR_STUDIO_ABI115_PACKAGE_SOURCE_VERIFIED", r.stdout)

    def test_dispatch_requires_exact_explicit_approval(self):
        self.assert_blocked(event="workflow_dispatch")
        env = dict(APPROVED_SHA=self.base, APPROVAL="ALL APPROVED FEATURES VERIFIED",
                   PREFLIGHT_RUN="6", PRODUCTION_RUN="1", IMPORTER_RUN="2", BRIDGE_RUN="3",
                   GODOT_RUN="4", TABLET_PLUGIN_RUN="5")
        r = self.run_gate(event="workflow_dispatch", **env)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)

    def test_ordinary_push_does_not_authorize_packaging(self):
        self.assert_blocked()

    def test_approval_cannot_be_combined_with_unverified_source_change(self):
        self.approve(extra_change=True)
        self.assert_blocked()

    def test_older_approved_source_cannot_be_replayed(self):
        self.write("README.md", "unrelated later commit")
        self.commit("later")
        self.approve(source=self.base)
        self.assert_blocked()

    def test_failed_or_pending_tests_and_missing_matrix_variant_block(self):
        self.approve()
        self.responses["1"]["status"] = "in_progress"
        self.responses["1"]["conclusion"] = None
        self.assert_blocked()
        self.responses["1"].update(status="completed", conclusion="success")
        self.responses["1/jobs?per_page=100"]["jobs"].pop()
        self.assert_blocked()

    def test_package_preflight_is_required(self):
        self.approve()
        self.responses["6"]["conclusion"] = "failure"
        self.assert_blocked()

    def test_verified_run_must_cover_exact_current_source(self):
        self.write("tools/director-h3-studio/compose.py", "unverified change\n")
        self.commit("new phone production source")
        self.approve()
        self.assert_blocked()

    def test_main_and_missing_explicit_phrase_are_rejected(self):
        self.approve(phrase="not approved")
        self.assert_blocked()
        self.assert_blocked(GITHUB_REF="refs/heads/main")

    def test_tablet_only_approval_does_not_authorize_phone(self):
        self.approve(record_path=TABLET_APPROVAL)
        self.assert_blocked()
        result = self.run_gate(DIRECTOR_ALLOW_TABLET_ONLY="1")
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_tablet_only_approval_cannot_include_source_changes(self):
        self.approve(record_path=TABLET_APPROVAL, extra_change=True)
        self.assert_blocked(DIRECTOR_ALLOW_TABLET_ONLY="1")

    def test_package_recipes_advance_last_verified_signed_versions(self):
        phone = (ROOT / ".github/workflows/nightmare-director-phone-android.yml").read_text()
        tablet = (ROOT / ".github/workflows/nightmare-director-android.yml").read_text()
        # Verified previous signed jobs: phone 53015682921 (714),
        # tablet 53204372753 (6). Do not reissue those same versions.
        self.assertIn("versionCode = 715", phone)
        self.assertIn("versionCode='715' versionName='1.6.406-h3studioav.38'", phone)
        self.assertNotIn("versionCode = 714", phone)
        self.assertIn("run-id: 53204372753", tablet)
        self.assertNotIn("run-id: 53022282834", tablet)
        self.assertIn('echo "version_code=$((old + 1))"', tablet)
        self.assertIn('("version/name", f\'"1.0.{code}"\')', tablet)
        self.assertNotIn("run-id: 53015683014", tablet)

    def test_workflows_only_trigger_pushes_on_explicit_approval_file(self):
        for name in ("nightmare-director-phone-android.yml", "nightmare-director-android.yml"):
            workflow = (ROOT / ".github/workflows" / name).read_text()
            triggers = workflow.split("\non:\n", 1)[1].split("\npermissions:", 1)[0]
            self.assertEqual(triggers.count("paths:"), 1)
            if name == "nightmare-director-android.yml":
                self.assertIn("paths: ['" + APPROVAL + "', '" + TABLET_APPROVAL + "']", triggers)
                self.assertIn('DIRECTOR_ALLOW_TABLET_ONLY: "1"', workflow)
            else:
                self.assertIn("paths: ['" + APPROVAL + "']", triggers)
                self.assertNotIn(TABLET_APPROVAL, workflow)
                self.assertNotIn("DIRECTOR_ALLOW_TABLET_ONLY", workflow)
            self.assertIn("run: bash tools/director_package_gate.sh studio115", workflow)


if __name__ == "__main__":
    unittest.main()
