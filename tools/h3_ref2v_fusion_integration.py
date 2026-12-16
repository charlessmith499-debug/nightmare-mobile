#!/usr/bin/env python3
"""Extend package 695's staged Ref2VA integration without touching native ABI.

Run after h3_ref2v_schedule_integration.py. Existing v1 and legacy adapters
remain selectable. The new download uses the verified existing downloader.
"""
from pathlib import Path
import sys


def integrate(root):
    base = Path(root) / "app/src/main/java/com/abrah/nightmare"
    edits = {
        "npu/WanVideoNode.kt": [
            ("val ref2vCandidateShift = H3Ref2vTurbo.candidateShift(loras)\n        if (ref2vCandidateShift != null) {",
             "val ref2vAdapter = H3Ref2vTurbo.selected(loras)\n        val ref2vCandidateShift = ref2vAdapter?.shift\n        if (ref2vAdapter != null) {"),
            ("File(loras.single { File(it.first).name == H3Ref2vTurbo.CANDIDATE }.first)",
             "File(loras.single { File(it.first).name == ref2vAdapter.name }.first)"),
            ("Ref2VA v1.0 requires MiniMax H3 Reference with a wired reference",
             "Ref2VA candidate requires MiniMax H3 Reference with a wired reference"),
            ("Ref2VA v1.0 file checksum mismatch; install the verified ComfyUI BF16 adapter",
             "Ref2VA candidate checksum mismatch; install the verified adapter"),
            ('ctx.say("  H3 Ref2VA candidate v1.0: Euler 4, CFG 1, video shift 6, audio shift 3")',
             'ctx.say("  H3 Ref2VA candidate ${ref2vAdapter.name}: Euler 4, CFG 1, video shift ${ref2vAdapter.shift}, audio shift 3")'),
            ("ref2vCandidateShift != null && it.name == H3Ref2vTurbo.CANDIDATE",
             "it.name == ref2vAdapter?.name"),
            ("Ref2VA v1.0 requires the native four-step Euler schedule; remove any diagnostic sigma override",
             "Ref2VA candidate requires the native four-step Euler schedule; remove any diagnostic sigma override"),
            ('ref2vCandidateShift?.let { "ref2v_v1=${H3Ref2vTurbo.SHA256}/shift=$it" },',
             'ref2vAdapter?.let { "ref2v_adapter=${it.sha256}/shift=${it.shift}" },'),
        ],
        "Backend.kt": [
            ("Ref2VA v1.0 requires four Euler evaluations on its training grid",
             "Ref2VA candidate requires four Euler evaluations on its training grid"),
        ],
        "LoraSources.kt": [
            ("""file.name == com.abrah.nightmare.npu.H3Ref2vTurbo.CANDIDATE &&
                file.url == com.abrah.nightmare.npu.H3Ref2vTurbo.URL &&
                file.sha256 == com.abrah.nightmare.npu.H3Ref2vTurbo.SHA256""",
             """com.abrah.nightmare.npu.H3Ref2vTurbo.isPinned(file.name, file.url, file.sha256)"""),
        ],
        "LoraInstall.kt": [
            ("""base == com.abrah.nightmare.npu.H3Ref2vTurbo.CANDIDATE &&
            file.sha256 == com.abrah.nightmare.npu.H3Ref2vTurbo.SHA256 &&
            file.url == com.abrah.nightmare.npu.H3Ref2vTurbo.URL""",
             """com.abrah.nightmare.npu.H3Ref2vTurbo.isPinned(base, file.url, file.sha256)"""),
            ("name == com.abrah.nightmare.npu.H3Ref2vTurbo.CANDIDATE",
             "com.abrah.nightmare.npu.H3Ref2vTurbo.byName(name) != null"),
            ("Could not atomically install H3 Ref2VA v1.0; retry the download",
             "Could not atomically install H3 Ref2VA adapter; retry the download"),
        ],
        "HarnessViewModel.kt": [
            ('downloadLora("H3 Ref2VA Turbo v1.0 (experimental)", LoraSources.Version(',
             'downloadLora("H3 Ref2VA Fusion Lite (experimental)", LoraSources.Version('),
            ('id = "h3-ref2v-turbo-v1-30f485e",', 'id = "h3-ref2v-fusion-lite-660ce29",'),
            ('name = "H3 Ref2VA Turbo v1.0",', 'name = "H3 Ref2VA Fusion Lite v1.0",'),
            ("LoraSources.LoraFile(adapter.CANDIDATE, 0L, adapter.SHA256, adapter.URL)",
             "LoraSources.LoraFile(adapter.FUSION, 0L, adapter.FUSION_SHA256, adapter.FUSION_URL)"),
        ],
        "ui/SettingsScreen.kt": [
            ("it.name == com.abrah.nightmare.npu.H3Ref2vTurbo.CANDIDATE",
             "it.name == com.abrah.nightmare.npu.H3Ref2vTurbo.FUSION"),
            ('"Verify / repair H3 Ref2VA v1.0" else "Download H3 Ref2VA v1.0 (1.96 GB)"',
             '"Verify / repair H3 Fusion Lite" else "Download H3 Fusion Lite (819 MB)"'),
            ('"Experimental four-step adapter. Original model stays installed. Select v1.0 at 1.0 in the H3 LoRA picker to test."',
             '"Experimental four-step Ref2VA adapter for pruned H3 Reference. Original weights stay installed. Select Fusion Lite at strength 1.0 in the H3 LoRA picker. MiniMax H3 community license applies; separate authorization is required for excluded territories."'),
        ],
    }
    staged = {}
    for name, pairs in edits.items():
        path = base / name
        source = path.read_text(encoding="utf-8")
        for old, new in pairs:
            count = source.count(old)
            if count != 1:
                raise ValueError(f"{name}: expected one match, got {count}: {old[:100]}")
            source = source.replace(old, new, 1)
        staged[path] = source
    for path, source in staged.items():
        path.write_text(source, encoding="utf-8")


if __name__ == "__main__":
    integrate(sys.argv[1] if len(sys.argv) > 1 else ".")
