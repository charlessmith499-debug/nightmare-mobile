"""Synthetic fixtures only: no Android build or proprietary binaries."""
import json
from pathlib import Path
import struct
import tempfile
import unittest
import zipfile
import director_package_preflight as p


class UpgradeIdentityTests(unittest.TestCase):
    def check(self, source, installed):
        with tempfile.TemporaryDirectory() as temp:
            gradle = Path(temp) / "build.gradle.kts"
            gradle.write_text(source)
            return p.verify_upgrade_identity(gradle, installed)

    def test_same_application(self):
        self.assertEqual(self.check('android {\n  defaultConfig {\n    applicationId = "com.abrah.nightmare"\n  }\n}', "com.abrah.nightmare"),
                         "com.abrah.nightmare")

    def test_h3_studio_av_is_not_standard_nightmare(self):
        with self.assertRaisesRegex(ValueError, "Upgrade blocked"):
            self.check('applicationId = "com.abrah.nightmare"', "com.abrah.nightmare.h3studioav")

    def test_explicit_h3_studio_source(self):
        self.assertEqual(self.check('applicationId = "com.abrah.nightmare.h3studioav"', "com.abrah.nightmare.h3studioav"),
                         "com.abrah.nightmare.h3studioav")

    def test_ambiguous_or_dynamic_variants_rejected(self):
        for source in ('applicationId = getInstalledId()',
                       'applicationId = "com.abrah.nightmare"\napplicationIdSuffix = ".dev"',
                       'applicationId = "com.abrah.nightmare"\napplicationId = "com.abrah.nightmare.h3studioav"'):
            with self.subTest(source=source), self.assertRaises(ValueError):
                self.check(source, "com.abrah.nightmare")

    def test_invalid_installed_id(self):
        for identity in ("", "com.abrah.nightmare h3", "com.abrah.nightmare;"):
            with self.subTest(identity=identity), self.assertRaises(ValueError):
                self.check('applicationId = "com.abrah.nightmare"', identity)


class PairingTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.pair = self.root / "pair"
        self.pair.mkdir()
        self.app = self.root / "app"
        self.stock = self.app / "src/main/assets/ditlibs"
        self.stock.mkdir(parents=True)
        for name in p.SKELS:
            (self.stock / name).write_bytes(b"ordinary ABI111 " + name.encode())
        elf = bytearray(2048)
        elf[:7] = b"\x7fELF\x02\x01\x01"
        struct.pack_into("<HH", elf, 16, 3, 183)
        for name in (p.BACKEND, p.ENGINE):
            (self.pair / name).write_bytes(elf)
        for name in p.SKELS:
            (self.pair / name).write_bytes(name.encode() * 256)
        self.write_engine()
        self.manifest()

    def write_engine(self, entry=p.ENGINE, payload=None):
        with zipfile.ZipFile(self.pair / p.ENGINE_ZIP, "w") as z:
            z.writestr(entry, payload if payload is not None else (self.pair / p.ENGINE).read_bytes())

    def manifest(self):
        data = dict(schema=1, native_abi=113, architecture="arm64-v8a",
                    engine_run="123", backend_run="456", files=[
                        dict(name=n, bytes=(self.pair / n).stat().st_size, sha256=p.hash_file(self.pair / n))
                        for n in p.FILES])
        (self.pair / p.MANIFEST).write_text(json.dumps(data))

    def fake_apk(self, *, corrupt=None, omit=None):
        apk = self.root / "fixture.apk"
        entries = {f"lib/arm64-v8a/{p.BACKEND}": (self.pair / p.BACKEND).read_bytes(),
                   **{f"assets/ditlibs/{n}": (self.stock / n).read_bytes() for n in p.SKELS},
                   "lib/arm64-v8a/libnmjs.so": b"fixture",
                   "lib/arm64-v8a/libnmqnn.so": b"fixture",
                   "assets/npu/canary_test": b"fixture"}
        if corrupt:
            entries[corrupt] = b"wrong"
        if omit:
            del entries[omit]
        with zipfile.ZipFile(apk, "w") as z:
            for name, contents in entries.items():
                z.writestr(name, contents)
        return apk

    def test_stage_and_roundtrip(self):
        app = self.app
        p.stage(self.pair, app)
        self.assertEqual(p.hash_file(app / "src/main/jniLibs/arm64-v8a" / p.BACKEND),
                         p.hash_file(self.pair / p.BACKEND))
        for name in p.SKELS:
            self.assertEqual((self.stock / name).read_bytes(),b"ordinary ABI111 " + name.encode())
        out = self.root / "runtime.zip"
        p.verify_apk(self.pair, self.app, self.fake_apk(), out)
        with zipfile.ZipFile(out) as z:
            self.assertEqual(set(z.namelist()), set(p.FILES) | {p.MANIFEST})
            extracted = self.root / "extracted"
            z.extractall(extracted)
        p.validate(extracted)

    def test_corrupt_backend(self):
        (self.pair / p.BACKEND).write_bytes(b"bad")
        with self.assertRaises(ValueError):
            p.validate(self.pair)

    def test_wrong_elf(self):
        (self.pair / p.BACKEND).write_bytes(bytes(2048))
        self.manifest()
        with self.assertRaises(ValueError):
            p.validate(self.pair)

    def test_nested_mismatch(self):
        self.write_engine(payload=bytes(2048))
        self.manifest()
        with self.assertRaises(ValueError):
            p.validate(self.pair)

    def test_unsafe_nested_path(self):
        self.write_engine(entry="../" + p.ENGINE)
        self.manifest()
        with self.assertRaises(ValueError):
            p.validate(self.pair)

    def test_corrupt_apk_contents(self):
        for entry in (f"lib/arm64-v8a/{p.BACKEND}", f"assets/ditlibs/{p.SKELS[0]}"):
            with self.subTest(entry=entry), self.assertRaises(ValueError):
                p.verify_apk(self.pair, self.app, self.fake_apk(corrupt=entry), self.root / "runtime.zip")

    def test_missing_native_jni(self):
        with self.assertRaises(ValueError):
            p.verify_apk(self.pair, self.app, self.fake_apk(omit="lib/arm64-v8a/libnmqnn.so"), self.root / "runtime.zip")

    def test_bad_manifest(self):
        path = self.pair / p.MANIFEST
        data = json.loads(path.read_text())
        data["native_abi"] = 111
        path.write_text(json.dumps(data))
        with self.assertRaises(ValueError):
            p.validate(self.pair)


if __name__ == "__main__":
    unittest.main()
