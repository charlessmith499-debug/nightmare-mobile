#!/usr/bin/env python3
"""Replace the built-in H3 Ref2VA turbo, not the user's LoRA selection.

Run after the existing sampler integrations. Keep the model ID and canonical
filename; only the pinned adapter changes. Never resume into old weight bytes.
"""
from pathlib import Path
import sys

def integrate(root):
    base = Path(root) / "app/src/main/java/com/abrah/nightmare"
    edits = {
        "ModelCatalog.kt": [
            ('RemoteFile(HF + "Comfy-Org/MiniMax-H3/resolve/main/loras/minimax_h3_ref2v_turbo_4step_v0.1_comfyui_bf16.safetensors", H3_REF_LORA, 1_956_193_000L)',
             'RemoteFile(com.abrah.nightmare.npu.H3Ref2vTurbo.FUSION_URL, H3_REF_LORA, com.abrah.nightmare.npu.H3Ref2vTurbo.FUSION_BYTES)'),
        ],
        "ModelInstaller.kt": [
            ("val have = out.takeIf { it.isFile }?.length() ?: 0L\n                when {",
             """val have = if (spec.id == "minimax_h3_ref" && f.name == ModelCatalog.H3_REF_LORA) {
                    File(modelDir, f.name + ".fusion-upgrade").length().coerceAtMost(f.bytes)
                } else out.takeIf { it.isFile }?.length() ?: 0L
                when {"""),
            ("""                } else if (convert == null) {
                    fetch(f.url, out, f.bytes, "downloading", { p ->""",
             """                } else if (spec.id == "minimax_h3_ref" && f.name == ModelCatalog.H3_REF_LORA) {
                    val adapter = com.abrah.nightmare.npu.H3Ref2vTurbo
                    check(f.url == adapter.FUSION_URL && f.bytes == adapter.FUSION_BYTES)
                    val staged = File(modelDir, f.name + ".fusion-upgrade")
                    fetch(f.url, staged, f.bytes, "downloading", { p ->
                        onProgress(Progress(p.phase, before + p.done, total))
                    }, isCancelled)
                    onProgress(Progress("verifying", before + f.bytes, total))
                    if (LoraInstall.sha256(staged, isCancelled) != adapter.FUSION_SHA256) {
                        staged.delete()
                        throw IOException("H3 Fusion Lite checksum mismatch; original adapter retained")
                    }
                    if (isCancelled()) throw Cancelled()
                    if (BackendProcess.launchedKey?.model == spec.id) BackendProcess.stop()
                    // Atomic same-directory replacement; no copy and no retained second adapter.
                    android.system.Os.rename(staged.absolutePath, out.absolutePath)
                    Log.i(TAG, "Installed verified H3 Fusion Lite; previous built-in adapter replaced")
                } else if (convert == null) {
                    fetch(f.url, out, f.bytes, "downloading", { p ->"""),
        ],
        "ModelSpec.kt": [
            ("""val have = File(own, f.name).takeIf { it.isFile }?.length() ?: 0L
                (f.bytes - have).coerceAtLeast(0L)""",
             """val have = File(own, f.name).takeIf { it.isFile }?.length() ?: 0L
                if (id == "minimax_h3_ref" && f.name == ModelCatalog.H3_REF_LORA && have != f.bytes)
                    (f.bytes - File(own, f.name + ".fusion-upgrade").length()).coerceAtLeast(0L)
                else (f.bytes - have).coerceAtLeast(0L)"""),
        ],
        "npu/WanVideoNode.kt": [
            ("val ref2vCandidateShift = H3Ref2vTurbo.candidateShift(loras)",
             """val ref2vCandidateShift = H3Ref2vTurbo.candidateShift(loras)
        if (spec.id == ModelCatalog.MINIMAX_H3_REF.id) {
            require(ref2vCandidateShift == null && loras.none {
                val name = File(it.first).name
                name == H3Ref2vTurbo.LEGACY || name.startsWith("minimax_h3_ref2v_turbo", ignoreCase = true)
            }) { "H3 Reference includes its own Fusion Lite turbo; remove extra turbo adapters from the picker" }
            if (!H3Node.probeNoOwnLora) {
                val builtIn = spec.ownLoraFile(spec.dir(android))
                require(builtIn?.length() == H3Ref2vTurbo.FUSION_BYTES) {
                    "Update MiniMax H3 Reference in Models before generating"
                }
                ctx.say("  H3 built-in Fusion Lite: Euler 4, CFG 1, video shift 12, audio shift 3")
            }
        }"""),
            ('ref2vRecipeActive?.let { "ref2v_training_grid_v1=${it.sigmas.joinToString(",")}" },',
             '''ref2vRecipeActive?.let { "ref2v_training_grid_v1=${it.sigmas.joinToString(",")}" },
                H3Ref2vTurbo.FUSION_SHA256.takeIf { spec.id == ModelCatalog.MINIMAX_H3_REF.id && !H3Node.probeNoOwnLora }?.let { "ref2v_builtin_fusion=$it" },'''),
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
