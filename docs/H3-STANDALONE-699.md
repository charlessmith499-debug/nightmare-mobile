# Standalone validation candidate 699

## Reproducible baseline

[Signed run 49829188680](https://github.com/charlessmith499-debug/nightmare-mobile/actions/runs/49829188680) succeeded on workflow commit 9dc79695e6268ef79b1d08fa10d461e32fe7b27b. It explicitly checked out **cac115dedaf0471c7f44e18c76ca73b8dc1a9b2f**, the parent of this performance work, applied the ABI113 and H3 staging scripts, and verified com.abrah.nightmare.h3studioav, code 698, name 1.6.389-h3studioav.21. Native bundle 49696148380 was built at b5e294358ca385716353903716bfe7e568c431a7. Core 49696179723 was built twice at 34cc0ea15d0e4fc9e52c2b126956c0c0e67cd37e and verified as SHA-256 4b39cd991211fd600f1946670aabd806b1fc1fde88913334ee03e704fbfb20c9. Upstream pins observed during replay were local-dream 18be9aa6, stable-diffusion.cpp 35a3d48b, ggml f8758628.

## Decisions

* Keep the existing segmented preload and eviction plan, ggml cache reuse, chunked pread, HTP scale and fused RoPE patches. No extra weight cache or expanded resident set. ModelManager groups compatible destinations and copies duplicates. Reusing repacked tensors across model/adapter changes would need independent ownership, invalidation and a measured memory budget.
* Keep the ordered reference preparation and borrowed request buffers described in H3-REFERENCE-REUSE-AUDIT.md. Reusing conditioning across prompts and poses lacks an equivalence test. No sampler, seed, LoRA, shot, camera or bridge changes.
* The existing 061 helper spawned all workers and then waited. One range now runs on the caller with identical partition boundaries. Direct Q4_0 packing removes the explicit 1024-byte temporary per tile and second pass over scales. Padded rows keep 0x88 and zero scale. This reduces scratch work. Peak RSS and DRAM traffic require measurement.
* Patch 089 already reduced silent progress polling to 1 ms. The file-specific streaming path in model_loader_files.cpp passes false. There is no progress to report in that mode so the caller joins immediately, still checking failures after all workers finish. Visible progress is unchanged.
* Existing 45/40 C hysteresis and Android protections remain. Sample every 2 seconds within 1 C of the active edge, otherwise every 10 seconds. This trades extra sensor queries near the edge for earlier detection. Backend resume uses a condition variable with 5-second disconnect heartbeats instead of a 500 ms polling loop. This cannot interrupt an in-flight inference step. Sensor lag, long steps and cooldown physics can still dominate. No measured cooling or energy gain yet.

## Host evidence

Run tools/test_h3_repack.py with the ggml-hexagon.cpp paths immediately before and after the performance patch, as in h3-performance-native.yml. The host test compiles both real packing functions using minimal ggml tensor metadata. All 24 geometry cases matched byte for byte over two slices at a nonzero offset, with padding and guard bytes. Five invocations gave 25 timed samples per implementation on a two-CPU-quota x86 host. Each sample packed two 4097 by 2048 slices eight times with the same pseudo-random data and alternating order.

| Scope | 698 median (range) | candidate median (range) |
|---|---:|---:|
| Packing wall ms | 58.32 (48.49–78.71) | 22.85 (20.20–65.91) |
| Packing process CPU ms | 62.76 (29.34–85.90) | 26.41 (14.19–55.78) |

No phone inference was timed. These are component measurements. The render benefit depends on the fraction of exposed packing time, overlap, Android thread scheduling and cooling. Retain the 250-minute observation and 36-hour planning estimate until matched data exist.

## Inexpensive phone protocol

Before updating, retain a completed short 698 run with its settings and media if possible. Otherwise capture one repeatable 2.33-second control. Use the same phone unplugged, identical physical cooling, display state, temperature within 1 C, charging history and warm/cold model state. Keep offline standalone operation, four steps, exact weights, references in order, motion/pose, prompt, camera, soundtrack, seed, frame count and resolution fixed. Use a fresh output path. Record whole-job elapsed time including recovery/cooling. Do not combine resumed and uninterrupted trials. Repeat only if results are ambiguous. Check one manual cut and recovery before any long sequence.

Save one complete deduplicated log per trial, including the app and backend output. Keep the native peak VmHWM if available. It is per process, and peaks from different processes cannot simply be summed. Studio graph timing reports segmented weight wait and combined execution. H3PERF compute_us includes synchronization and possible fallback. preload_us overlaps it. alloc_scope_us includes capacity checks and workspace preparation. upload_us covers graph inputs. Scheduler assignments are counts, not accelerator time. With no scheduler, zero assigned nodes gives no fallback evidence. Hardware timing requires a supported profiler. thermal_wait_us covers actual backend holds including heartbeat handling. App coolingMs may include time before a step stops. Clip time excludes work outside BatteryHeat.watch. Battery delta is a whole-device counter change only. Discard it on charging, coarse or resetting counters, and collect temperature rise from comparable samples. Missing counters are unknown.

Run python3 tools/h3_standalone_compare.py baseline.json candidate.json with ffmpeg and ffprobe available. Each record uses the following keys, replacing all placeholders with real values. Hash the same canonical input/settings manifest including content digests. Keep identifying details local.

    {"package":698,"inputs_sha256":"<64 lowercase hex digits>","phone":"A","standalone":true,"completed":true,"steps":4,"wall_ms":0,"start_c":0,"video":"control.mp4","log":"control.log"}

The tool rejects mismatched controls and checks decoded audio and video with timestamps. Manually inspect any differences, identity, pose, framing, motion, audio sync and continuity at cuts. Byte differences can result from encoding. Even a matching short clip cannot validate long-run thermal behavior. Project 36 times the measured representative time ratio in hours only after steady thermal behavior has been observed.

## Independent checks

[Native build 50337274607](https://github.com/charlessmith499-debug/nightmare-mobile/actions/runs/50337274607) passed ARM64, Hexagon, RPC and VAE gates. The independent CI host median Q4 batch took 43.65 ms on the original and 16.04 ms on the candidate (five samples each). [Core 50337274482](https://github.com/charlessmith499-debug/nightmare-mobile/actions/runs/50337274482) produced matching binaries after retrying a truncated NDK download. [Android 50337577759](https://github.com/charlessmith499-debug/nightmare-mobile/actions/runs/50337577759) passed targeted tests including BatteryHeat. The package workflow pins native source 33aaad32634d8e4010e75c083b59526b8e61e255 and restores the tested app tree from f210d95622c4255e83edc300c2118caab9baf058. The only app changes from 698 are BatteryHeat and its tests.
