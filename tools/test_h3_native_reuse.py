"""Exercise the production artifact gate without a native build or an APK."""
from pathlib import Path
import hashlib
import subprocess
import sys
import tempfile
import unittest

SCRIPT = Path(__file__).with_name("stage_h3_bridge_inputs.py").resolve()
NAMES = ["libdit_engine.so", "libggml-htp-v79.so", "libggml-htp-v81.so",
         "libstudio_h3_vae.so", "libstudio_h3_vae_vk.so", "libstudio_h3_rpc.so"]
DOWNLOAD = "app/src/main/java/com/abrah/nightmare/ModelInstaller.kt"


class NativeReuseTest(unittest.TestCase):
    def test_exact_and_explicit_reuse_and_rejection(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            repo = root / "repo"
            repo.mkdir()
            bundle = root / "bundle"
            bundle.mkdir()

            def git(*args):
                return subprocess.check_output(["git", "-C", str(repo), *args], text=True).strip()

            def write(relative, contents):
                p = repo / relative
                p.parent.mkdir(parents=True, exist_ok=True)
                p.write_text(contents)

            def commit(message):
                git("add", ".")
                git("commit", "-qm", message)
                return git("rev-parse", "HEAD")

            def embed(*args, ok):
                result = subprocess.run([sys.executable, str(SCRIPT), "embed",
                                         str(repo), str(bundle), *args],
                                        capture_output=True, text=True)
                self.assertEqual(result.returncode == 0, ok, result.stdout + result.stderr)
                return result

            git("init", "-q")
            git("config", "user.name", "Test")
            git("config", "user.email", "test@example.invalid")
            write("app/build.gradle.kts", 'keepDebugSymbols += "**/libstable_diffusion_core.so"\n')
            write(DOWNLOAD, "old\n")
            write("backend/src/DitEngine.h", "#define DIT_ENGINE_ABI_VERSION 113\n")
            source = commit("native source")
            contract = hashlib.sha256(("studio-h3-abi113-v1\n" + source + "\n").encode()).hexdigest()
            (bundle / "source.txt").write_text(source + "\n" + contract + "\n")
            elf = bytearray(4096)
            elf[:6] = b"\x7fELF\x02\x01"
            elf[18:20] = (183).to_bytes(2, "little")
            for name in NAMES:
                (bundle / name).write_bytes(elf)
            (bundle / "SHA256SUMS").write_text("".join(
                hashlib.sha256((bundle / name).read_bytes()).hexdigest() + "  " + name + "\n"
                for name in NAMES + ["source.txt"]))

            def reset_generated():
                git("reset", "--hard", "HEAD")
                git("clean", "-fd")

            embed(ok=True)
            reset_generated()
            write(DOWNLOAD, "new\n")
            commit("Android downloader only")
            embed(ok=False)
            embed("--verified-native-source", source, ok=True)
            self.assertIn(contract, (repo / "app/src/main/assets/h3-rpc-runtime/manifest.txt").read_text())
            self.assertIn(contract, (repo / "app/src/main/assets/h3-vae-runtime/manifest.txt").read_text())
            reset_generated()
            (bundle / NAMES[0]).write_bytes(elf + b"corrupt")
            embed("--verified-native-source", source, ok=False)
            (bundle / NAMES[0]).write_bytes(elf)
            write("backend/src/DitEngine.h", "#define DIT_ENGINE_ABI_VERSION 114\n")
            commit("native change")
            result = embed("--verified-native-source", source, ok=False)
            self.assertIn("native reuse forbidden", result.stderr)


if __name__ == "__main__":
    unittest.main()
