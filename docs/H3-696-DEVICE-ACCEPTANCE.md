# Package 696: physical-device acceptance

Status: protocol only. Successful CI is not proof of camera behavior or NPU adapter compatibility.

## Install and model replacement

- Use a signed package with the existing application ID and signing certificate; do not uninstall.
- Record free storage, installed model list, and current H3 Reference settings before upgrading.
- Open Models and repair MiniMax H3 Reference once. Do not use the LoRA picker.
- Expected transfer: 818925468 bytes for the new built-in adapter, apart from any genuinely missing prerequisites.
- Preserve the existing DiT, vision encoder, shared text encoder, both VAEs and other downloaded weights.
- An interrupted or corrupt download must not replace the old file. Successful checksum verification must replace the original file atomically; the final model directory should contain one canonical ref2v_turbo4.safetensors, not two turbo adapters.
- Final adapter size: 818925468 bytes. Expected storage recovery compared with the old adapter: 1137267532 bytes.
- Leave the LoRA picker empty. The render log must identify H3 built-in Fusion Lite and the explicit four-evaluation schedule.

## Minimal controlled render

Use the same project, reference pictures, pose, seed, soundtrack, resolution, frame count and camera controls as the last package 695 comparison. Record any deviations. Start with the same short three-shot sequence (approach, hat removal, dance hold); do not repeat a 30-second render.

Inspect the original frames, not an auto-cropped or retried substitute. Retain the run log and rejected diagnostics if any. Compare the following against 695:

1. Both dancers stay inside frame for the first two shots; stationary background landmarks do not show an unintended pan toward the hat.
2. The discarded hat retains its appearance and the dancers do not disappear or teleport at shot boundaries.
3. Warm Victorian gas lanterns have recognizable flame illumination, not modern fixtures; visible falling snow remains consistent.
4. Each dancer retains identity, hairstyle and wardrobe. The soundtrack remains continuous.
5. Four Euler evaluations per shot; video shift 12 and audio shift 3. Capture actual effective sampler evidence when available.
6. Record total wall time, peak memory, temperature, cooling events, and any retries. Do not claim the smaller disk footprint guarantees lower peak NPU RAM.

If the short test passes, perform a separate intentional zoom test (face/head/shoulders near the final kiss). Do not penalize intended close-ups for losing full-body framing.

If the short test fails, preserve all evidence and isolate the adapter, tokenizer, or shot-conditioning path before another long render. Both the tokenizer and adapter change in this candidate, so an improvement cannot be attributed uniquely to one of them without controlled comparisons. Do not introduce corrective rerenders merely to hide a root-cause defect.
