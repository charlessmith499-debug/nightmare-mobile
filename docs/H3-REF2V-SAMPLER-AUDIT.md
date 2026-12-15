# Ref2VA native sampler audit findings

Audit run: https://github.com/charlessmith499-debug/nightmare-mobile/actions/runs/49678078048 — job 153019702065 completed successfully.
The workflow reconstructed the shipping native source at 5537ad077fad5bced92c56314c8111c1c0ed96c7 using the original patch series and ABI 113 staging. No new native binary was compiled.

## Verified native mechanism

Pinned stable-diffusion.cpp upstream: happyyzy/stable-diffusion.cpp@35a3d48b23581d2be7c3ad95e92f34662bb5f305.
- src/pipeline/diffusion_engine.cpp:1270–1271 defaults MiniMax H3 video flow shift to 12.
- Lines 1334–1336 instantiate H3AVFlowDenoiser with video shift and audio shift 3. Audit logs confirm this survives the patches (staged line 1384).
- Lines 2328–2331 forward active_flow_shift and audio shift 3 into H3 extra sample arguments.
- Lines 2664–2672 set the discrete flow denoiser's shift and active_flow_shift together.
- src/pipeline/video.cpp:1457–1461 sets flow shift from sample_params before applying LoRAs.
- Staged minimax_h3.hpp:1284 maps video sigma to audio sigma using their shift ratio; lines 1401–1407 convert audio velocity to the video-sigma carrier.
- Patch 072's special nine-row knot table is for Gestura FastH3. Do not change those physical knot locations when testing a different adapter; the reference GGUF's actual curve grid must be verified separately.
- Android BackendProcess.kt:1098 already exports NM_DIT_FLOW_SHIFT when the launch key or model specifies a shift. Whether the video request preserves this through native sample_params remains to be checked.

This establishes that 12/3 is the native default, consistent with the original v0.1 training. It does not yet prove exact four-Euler sigma values at runtime, and it is not evidence of an incorrect v0.1 default.

## Candidate verification

Official v1.0 Ref2V four-step ComfyUI weight file:
https://huggingface.co/lightx2v/Minimax-h3-Turbo/blob/30f485ed874aa44c8183348ad361c5eabad318da/minimax_h3_ref2v_turbo_4step_v1.0_768p_comfyui_bf16.safetensors

The authors' GitHub README still only lists v0.1 for Ref2VA, despite the newer file in their Hugging Face repository. Independent documented Ref2VA v1.0 reproduction:
https://huggingface.co/Spectrallic/MiniMax-H3-LightX2V-int8-convrot/blob/main/README.md
Reports Euler, four steps, CFG 1, shifts 6/3; describes rank 128 with fused QKV rank 384 and 208 targets. This is a different quantization/backend and 1344x768, not evidence of success on our GGUF at 640x384. Treat 6/3 as the candidate operating point pending official workflow or device verification. Do not advertise v1.0 as a confirmed drift fix.

## Next implementation gate

Trace NM_DIT_FLOW_SHIFT through the staged core request and DitEngine.cpp to sample_params.flow_shift. Verify the exact effective sigma grid, CFG and NFE. Audit duplicate own-LoRA injection paths, and ensure model/cache identity includes both adapter version and shift. Reuse existing native engine only if its request pathway handles 6/3 correctly. Add an opt-in v1.0 candidate with separately verified file, leave v0.1 intact and keep the raw two-shot controlled comparison. No APK packaging until requested.
