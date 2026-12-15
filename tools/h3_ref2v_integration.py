#!/usr/bin/env python3
"""Stage the opt-in Ref2VA v1 integration after ABI113 and camera integration.

The existing LoRA picker selects the candidate by its exact published name.
No change to model catalog, installed legacy file, native ABI or default behavior.
"""
from pathlib import Path
import sys

def replace_once(source, old, new):
    count = source.count(old)
    if count != 1:
        raise ValueError(f"Ref2VA integration expected one match, found {count}: {old[:100]}")
    return source.replace(old, new, 1)

def integrate(root):
    root = Path(root)
    base = root / "app/src/main/java/com/abrah/nightmare"
    wan = base / "npu/WanVideoNode.kt"
    backend = base / "Backend.kt"
    text = wan.read_text(encoding="utf-8")
    ops = backend.read_text(encoding="utf-8")
    text = replace_once(text,
        "        if (loras.isNotEmpty()) {\n            ctx.say(\"  LoRAs: ",
        """        val ref2vCandidateShift = H3Ref2vTurbo.candidateShift(loras)
        if (ref2vCandidateShift != null) {
            require(node.type == H3Node.name && spec.id == ModelCatalog.MINIMAX_H3_REF.id) {
                "Ref2VA v1.0 requires MiniMax H3 Reference with a wired reference"
            }
            val candidate = File(loras.single { File(it.first).name == H3Ref2vTurbo.CANDIDATE }.first)
            require(H3Ref2vTurbo.verifyCandidate(candidate)) {
                "Ref2VA v1.0 file checksum mismatch; install the verified ComfyUI BF16 adapter"
            }
            ctx.say("  H3 Ref2VA candidate v1.0: Euler 4, CFG 1, video shift 6, audio shift 3")
        }
        if (loras.isNotEmpty()) {
            ctx.say("  LoRAs: """)
    text = replace_once(text,
        "(picked + tagged).map { File(it.first) }.distinct().forEach { f ->",
        "(picked + tagged).map { File(it.first) }.distinct().filterNot { ref2vCandidateShift != null && it.name == H3Ref2vTurbo.CANDIDATE }.forEach { f ->")
    text = replace_once(text,
        "spec.ownLoraFile(spec.dir(android))?.takeUnless { H3Node.probeNoOwnLora }?.let { it.absolutePath to 1.0 },",
        "spec.ownLoraFile(spec.dir(android))?.takeUnless { H3Node.probeNoOwnLora || ref2vCandidateShift != null }?.let { it.absolutePath to 1.0 },")
    text = replace_once(text,
        "        val fps = driving?.fps ?: prof.fps",
        """        if (ref2vCandidateShift != null) {
            require(prof.steps == 4 && prof.sampler == "euler" && prof.sigmas.isEmpty()) {
                "Ref2VA v1.0 requires the native four-step Euler schedule; remove any diagnostic sigma override"
            }
        }
        val fps = driving?.fps ?: prof.fps""")
    text = replace_once(text,
        '                vaeTile.takeIf { it > 0 }?.let { "vae_tile=$it" },',
        '''                ref2vCandidateShift?.let { "ref2v_v1=${H3Ref2vTurbo.SHA256}/shift=$it" },
                vaeTile.takeIf { it > 0 }?.let { "vae_tile=$it" },''')
    ops = replace_once(ops,
        '''            .put("cfg", 1.0)
            .put("sample_method", sampleMethod)''',
        '''            .put("cfg", 1.0)
            .apply {
                com.abrah.nightmare.npu.H3Ref2vTurbo.candidateShift(loras)?.let { shift ->
                    require(steps == 4 && sampleMethod == "euler" && sigmas.isEmpty()) {
                        "Ref2VA v1.0 requires four native Euler steps"
                    }
                    put("flow_shift", shift)
                }
            }
            .put("sample_method", sampleMethod)''')
    # All contexts validated before writing; both changes applied together.
    wan.write_text(text, encoding="utf-8")
    backend.write_text(ops, encoding="utf-8")

if __name__ == "__main__":
    integrate(sys.argv[1] if len(sys.argv) > 1 else ".")
