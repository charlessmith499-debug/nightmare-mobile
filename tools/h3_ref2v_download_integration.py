#!/usr/bin/env python3
"""Add a pinned, optional H3 v1 LoRA download using the existing download latch.

Apply after h3_ref2v_integration.py. No model replacement, new downloader,
or extra native dependency. The normal LoRA picker remains the selector.
"""
from pathlib import Path
import sys

def integrate(root):
    base = Path(root) / "app/src/main/java/com/abrah/nightmare"
    edits = {
        "npu/H3Ref2vTurbo.kt": [
            ('/resolve/30f485e/', '/resolve/30f485ed874aa44c8183348ad361c5eabad318da/'),
        ],
        "LoraSources.kt": [
            ('''        if (!file.url.contains("/api/download/models/")) {
            return Resolved(Prefs.apply(file.url), file.bytes)
        }''',
             '''        if (!file.url.contains("/api/download/models/")) {
            val url = Prefs.apply(file.url)
            // Only the pinned Ref2VA candidate may request a size probe here.
            // Its publisher UI rounds the byte count; do not guess a length.
            val pinnedH3 = file.bytes == 0L &&
                file.name == com.abrah.nightmare.npu.H3Ref2vTurbo.CANDIDATE &&
                file.url == com.abrah.nightmare.npu.H3Ref2vTurbo.URL &&
                file.sha256 == com.abrah.nightmare.npu.H3Ref2vTurbo.SHA256
            return Resolved(url, if (pinnedH3) lengthOf(url) else file.bytes)
        }'''),
        ],
        "LoraInstall.kt": [
            ('''        if (resolved.bytes > LoraSources.MAX_LORA_BYTES) {''',
             '''        if (resolved.bytes <= 0L) throw IOException("Invalid LoRA download size")
        if (resolved.bytes > LoraSources.MAX_LORA_BYTES) {'''),
            ('''        val existing = File(dir, base)
        if (!existing.exists() || existing.length() == bytes) return base''',
             '''        val existing = File(dir, base)
        // The pinned H3 adapter must retain its exact identity. Never create
        // an alias which would bypass the special sampler or mix distillations.
        if (base == com.abrah.nightmare.npu.H3Ref2vTurbo.CANDIDATE &&
            file.sha256 == com.abrah.nightmare.npu.H3Ref2vTurbo.SHA256 &&
            file.url == com.abrah.nightmare.npu.H3Ref2vTurbo.URL) return base
        if (!existing.exists() || existing.length() == bytes) return base'''),
            ('''        if (!part.renameTo(dest)) {
            part.copyTo(dest, overwrite = true)
            part.delete()
        }''',
             '''        if (!part.renameTo(dest)) {
            if (name == com.abrah.nightmare.npu.H3Ref2vTurbo.CANDIDATE) {
                // Keep the verified partial and old adapter intact on rename failure.
                throw IOException("Could not atomically install H3 Ref2VA v1.0; retry the download")
            }
            part.copyTo(dest, overwrite = true)
            part.delete()
        }'''),
        ],
        "HarnessViewModel.kt": [
            ('''    fun downloadLora(label: String, version: LoraSources.Version) {''',
             '''    fun downloadH3Ref2vCandidate() {
        val adapter = com.abrah.nightmare.npu.H3Ref2vTurbo
        // Use the existing downloader, cancellation, resume, progress and SHA checks.
        downloadLora("H3 Ref2VA Turbo v1.0 (experimental)", LoraSources.Version(
            id = "h3-ref2v-turbo-v1-30f485e",
            name = "H3 Ref2VA Turbo v1.0",
            baseModel = "MiniMax H3 Reference",
            trigger = emptyList(),
            file = LoraSources.LoraFile(adapter.CANDIDATE, 0L, adapter.SHA256, adapter.URL),
        ))
    }

    fun downloadLora(label: String, version: LoraSources.Version) {'''),
        ],
        "MainActivity.kt": [
            ('''            loras = vm.loraRows,
            onImportLora = {''',
             '''            loras = vm.loraRows,
            onDownloadH3Ref2v = vm::downloadH3Ref2vCandidate,
            onImportLora = {'''),
        ],
        "ui/SettingsScreen.kt": [
            ('''    onDeleteLora: ((String) -> Unit)? = null,''',
             '''    onDeleteLora: ((String) -> Unit)? = null,
    onDownloadH3Ref2v: (() -> Unit)? = null,'''),
            ('''                    // ⭐ GitHub #137: in the folders the node's picker files them in, with the same ⋮.''',
             '''                    onDownloadH3Ref2v?.let { download ->
                        val present = loras.orEmpty().any {
                            it.name == com.abrah.nightmare.npu.H3Ref2vTurbo.CANDIDATE
                        }
                        StudioOutlinedButton(
                            onClick = download, enabled = !installing,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(if (present) "Verify / repair H3 Ref2VA v1.0" else "Download H3 Ref2VA v1.0 (1.96 GB)")
                        }
                        Text(
                            "Experimental four-step adapter. Original model stays installed. Select v1.0 at 1.0 in the H3 LoRA picker to test.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    // ⭐ GitHub #137: in the folders the node's picker files them in, with the same ⋮.'''),
        ],
    }
    staged = {}
    for name, pairs in edits.items():
        path = base / name
        source = path.read_text(encoding="utf-8")
        for old, new in pairs:
            count = source.count(old)
            if count != 1:
                raise ValueError(f"{name}: expected one match, got {count}: {old[:80]}")
            source = source.replace(old, new, 1)
        staged[path] = source
    for path, source in staged.items():
        path.write_text(source, encoding="utf-8")

if __name__ == "__main__":
    integrate(sys.argv[1] if len(sys.argv) > 1 else ".")
