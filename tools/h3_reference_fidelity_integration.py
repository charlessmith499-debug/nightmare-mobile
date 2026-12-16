#!/usr/bin/env python3
"""Stage Android-only reference diagnostics after the verified ABI113 integration."""
import sys
from pathlib import Path

def stage(root):
    wan = "app/src/main/java/com/abrah/nightmare/npu/WanVideoNode.kt"
    path = root / wan
    source = path.read_text()
    def edit(relative, old, new):
        nonlocal source
        if relative != wan or source.count(old) != 1:
            raise ValueError("Reference fidelity integration context mismatch: " + old[:160])
        source = source.replace(old, new, 1)
    edit(wan, "        val avReferences = if (studio) {",
         "        val referencePrepStart=System.nanoTime()\n        val avReferences = if (studio) {")
    # Report the exact reference footprint without logging any image pixels.
    edit(wan, "            remote ?: H3ReferenceSheet.encodeIndependent(w, h, studioRoles, ::referenceBitmap)",
         """            val prepared = remote ?: H3ReferenceSheet.encodeIndependent(w, h, studioRoles, ::referenceBitmap)
            val referenceRoles = H3ReferenceSheet.ports.filter { it in studioRoles }
            check(prepared.size == referenceRoles.size)
            val dimensions = referenceRoles.zip(prepared).joinToString("; ") { (role, ref) ->
                // Diagnostics must not retrieve or decode the source bitmap again.
                val source = inputs[role] as? Value.Image
                val declared = source?.let { "${it.width}x${it.height}" } ?: "unknown"
                "$role: declared $declared -> ${ref.width}x${ref.height}"
            }
            val actualPixels = prepared.sumOf { it.width.toLong() * it.height }
            ctx.say("  H3 reference fidelity: $dimensions; pixels=$actualPixels/${H3ReferenceBudget.totalPixels(w, h)}; helper=${remote != null}; preparationMs=${(System.nanoTime()-referencePrepStart)/1_000_000}; rgbBytes=${actualPixels*3}")
            prepared""")
    path.write_text(source)

if __name__ == "__main__":
    stage(Path(sys.argv[1] if len(sys.argv) > 1 else "."))
