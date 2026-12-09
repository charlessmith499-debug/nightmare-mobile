# Nightmare Duo Bridge

Status: experimental scheduler, pinned mutual-TLS transport, bounded request/result protocol, controller leases, and Android worker lifecycle source. Not integrated into an Android APK. Based on the V10 build-32 device-test branch. Do not alter that candidate while device validation is underway.

## User experience
Both devices run the same compatible Nightmare Mobile edition. Enable Worker mode on the tablet, pair once from the phone using a QR code or authenticated local pairing, then operate the normal image/video workflow entirely from the phone. The worker displays status and an explicit stop/disconnect button. Results are returned to the controller; no cloud relay or public listener.

## General execution contract
- Advertise per-device available RAM (not installed RAM), thermal status, compatible model/runtime fingerprints, backend (CPU/GPU/NPU), measured stage rates, input/output tensor formats, and free storage. Never assume two NPUs are interchangeable.
- Controller owns the job graph, seeds, model/config hashes, dependency order, user settings, progress and final output. Each worker executes approved stage types only; no remote arbitrary code or shell.
- Use authenticated encrypted local connections (TLS with pinned paired identity, ephemeral pairing secret, revocation); discover via local network service discovery. No media or prompts in discovery advertisements. Worker must explicitly enable accepting jobs.
- Assign independently runnable inference batches, entire jobs, or graph stages. Stage leases carry job/stage/attempt identifiers; reject duplicate or late results. Verify input/output hashes and declared shape/type/size; apply bounded streaming and cancellation.
- Cache verified intermediate artifacts by model/runtime hash, input hash, seed, and settings. Store in app-private storage; support explicit cleanup. Do not duplicate installed models unnecessarily.
- Keep stateful tracking passes intact unless a tested temporal-state checkpoint adapter is available. Reconcile identities centrally.
- Image/video pipeline examples: text encoding, image/reference encoding, denoising, VAE decoding, frame upscaling, audio and final media encoding. Only offload after implementing and testing each adapter against local execution. No implied compatibility for a model's proprietary NPU execution path.
- Never sum RAM budgets for an indivisible stage. Layer/tensor partitioning of a single denoiser is a later, runtime-specific experiment, requiring explicit partitionable graphs, intermediate activation transfer, memory profiling and numerical equivalence tests. Wi-Fi transfer may dominate. A pipeline with serial dependencies may not get faster even if offloaded.
- On failure, retry from the last verified stage checkpoint on a compatible device; otherwise pause and report why. Do not silently reduce quality. No unpaired devices, internet exposure, or automatic model uploads.

## Implementation sequence
1. Pure Kotlin frame-batch and general graph planners, capability gates and smoke tests (source committed).
2. Android worker/controller service, consent UI, pairing, encrypted transport, discovery and safe job leasing.
3. Benchmark real devices and add first independent frame adapter; verify identity continuity with existing tracking.
4. Integrate general image/video graph adapters in the actual upstream runtime, then VAE/encoder/upscale and independent job support; compare output to local baseline.
5. Investigate single-model partitioning only where backend support and benchmarks establish feasibility.

Standalone scheduler and mutual-TLS loopback tests passed GitHub Actions run 48325395058. Android worker source checks ActivityManager available memory and Android thermal status, and exposes explicit start/close lifecycle hooks; SDK compilation is separately checked in CI. No Android foreground service, pairing interface, capability advertisement, model adapter, chunked tensor transfer, or distributed AI inference is complete. Current messages are bounded to 16 MiB; larger artifacts require an authenticated streaming extension. In-flight native cancellation and end-to-end device validation remain necessary. No new APK. Test fixtures are synthetic, not device benchmarks.
