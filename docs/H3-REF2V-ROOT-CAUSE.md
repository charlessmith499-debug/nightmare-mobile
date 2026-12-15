# Ref2VA four-step camera-drift root-cause investigation

Status: candidate only. No release, no change to installed models or native engine.

## Evidence

- Package 694 ModelCatalog.kt (lines 2187–2211) installs Comfy-Org's minimax_h3_ref2v_turbo_4step_v0.1_comfyui_bf16.safetensors as ref2v_turbo4.safetensors, at strength 1.0 in WanVideoNode.kt.
- InvokeAI documents rightward panning with video references using v0.1: https://invoke.ai/users-guide/video-generation/minimax-h3/
- Whether this explains our image-reference / continuation drift remains unverified.
- The authors now publish Ref2V 4-step v1.0 768p, including ComfyUI BF16 conversion, revision 30f485e:
  https://huggingface.co/lightx2v/Minimax-h3-Turbo/blob/30f485e/minimax_h3_ref2v_turbo_4step_v1.0_768p_comfyui_bf16.safetensors
  SHA256 b4da466e43588004097dfbcde245ccc439c34a26bc997cb76a0b53a1d549ea0d; displayed size 1.96 GB.
- Original v0.1 recommended shifts 12 video / 3 audio, 4 Euler evaluations, CFG 1. Source: https://github.com/ModelTC/Minimax-H3-Turbo
- v1.0 Ref2VA four-step published third-party reproduction uses shifts 6 / 3, CFG 1, Euler. Source: https://huggingface.co/Spectrallic/MiniMax-H3-LightX2V-int8-convrot . Confirm against the authors' current workflow before integrating.
- WanVideoNode.H3 sets Euler, steps 4, sigmas empty (native schedule). The actual ABI 113 video AND audio schedules must be traced; the existing diagnostic sigma override is not proof of independent correct audio scheduling.

## Reference numerical schedules

For unshifted q = [1, .75, .5, .25, 0], shift s gives s*q/(1+(s-1)*q). Expected values:
- v0.1 video (12): [1, 36/37, 12/13, 4/5, 0]
- candidate v1.0 video (6): [1, 18/19, 6/7, 2/3, 0]
- both audio (3): [1, 9/10, 3/4, 1/2, 0]

Do not assume a shared sigma override, a generic flow shift, or a simple filename replacement supplies these two schedules. Verify native H3's interpretation and log the effective schedule and NFE count.

## Integration and acceptance gates

1. Trace native engine ABI 113 and model selection, including independent audio/video shift, pdd settings, adapter injection and model tensor layout. Verify candidate's key/shape/alpha matching and no simultaneous v0.1 adapter.
2. Candidate must have distinct storage identity and verified checksum; retain the original installed adapter and reuse the existing GGUF, VAE, audio VAE, encoders. Never redownload the full model or switch to FL2VA.
3. Select version and associated sampler configuration together; no changes to existing default until validation. Preserve application ID, signing, reference mapping, soundtrack, shot phaser, bridge and thermal settings. No APK without explicit request.
4. Controlled A/B: same seed 1234, 640x384, 56 frames at 24 fps (2.33 s), four actual Euler evaluations, reference images, pose and soundtrack, first-shot and continuation case. Disable corrective crop/retry and compare raw framing; retain diagnostics only. Compare v0.1 with its correct schedule and v1.0 with its correct schedule. If old schedule is incorrect, isolate that first. Use the minimum two-shot case, not the 30-second render.
5. Compare visual camera drift against background motion, both subjects retained, action, identity, audio, intentional movement/close-up, time, RAM and temperature. Do not claim the defect fixed without device evidence. No forced 768p, no extra inference steps, no new tracking pass.

A corrected v1.0 adapter is a hypothesis, not proof of a fix. Keep prior camera development isolated as a fallback, not a required postprocess.
