#!/usr/bin/env python3
"""Apply the published Ref2VA timestep grid after the other candidate patches."""
from pathlib import Path
import sys

def once(text, old, new):
    if text.count(old) != 1:
        raise ValueError(f"Expected one Ref2VA schedule anchor: {old[:100]}")
    return text.replace(old, new, 1)

def integrate(root):
    base = Path(root) / "app/src/main/java/com/abrah/nightmare"
    wan = base / "npu/WanVideoNode.kt"
    backend = base / "Backend.kt"
    w = wan.read_text(encoding="utf-8")
    b = backend.read_text(encoding="utf-8")
    w = once(w, "        val fps = driving?.fps ?: prof.fps",
        '''        val ref2vRecipe = H3Ref2vSchedule.forLoras(clipLoras)
        val ref2vRecipeActive = ref2vRecipe?.takeIf { prof.steps == 4 && prof.sampler == "euler" && prof.sigmas.isEmpty() }
        ref2vRecipeActive?.let { recipe ->
            ctx.say("  H3 Ref2VA explicit training grid: video " + recipe.sigmas.joinToString(",") +
                "; audio " + recipe.audioSigmas.joinToString(",") + " (four Euler evaluations)")
        }
        val fps = driving?.fps ?: prof.fps''')
    w = once(w,
        '                ref2vCandidateShift?.let { "ref2v_v1=${H3Ref2vTurbo.SHA256}/shift=$it" },',
        '''                ref2vCandidateShift?.let { "ref2v_v1=${H3Ref2vTurbo.SHA256}/shift=$it" },
                ref2vRecipeActive?.let { "ref2v_training_grid_v1=${it.sigmas.joinToString(",")}" },''')
    b = once(b,
        '''                com.abrah.nightmare.npu.H3Ref2vTurbo.candidateShift(loras)?.let { shift ->
                    require(steps == 4 && sampleMethod == "euler" && sigmas.isEmpty()) {
                        "Ref2VA v1.0 requires four native Euler steps"
                    }
                    put("flow_shift", shift)
                }''',
        '''                val candidate = com.abrah.nightmare.npu.H3Ref2vTurbo.candidateShift(loras)
                if (candidate != null) require(steps == 4 && sampleMethod == "euler" && sigmas.isEmpty()) {
                    "Ref2VA v1.0 requires four Euler evaluations on its training grid"
                }
                com.abrah.nightmare.npu.H3Ref2vSchedule.forLoras(loras)?.let { recipe ->
                    // Preserve explicit diagnostic overrides on the legacy adapter.
                    if (steps == 4 && sampleMethod == "euler" && sigmas.isEmpty()) {
                        put("flow_shift", recipe.videoShift)
                        put("sigmas", org.json.JSONArray(recipe.sigmas))
                    }
                }''')
    wan.write_text(w, encoding="utf-8")
    backend.write_text(b, encoding="utf-8")

if __name__ == "__main__":
    integrate(sys.argv[1] if len(sys.argv) > 1 else ".")
