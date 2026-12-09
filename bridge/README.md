# Nightmare Duo Bridge

Status: V11 build 33 compiled the initial scheduler, transport and worker foundation. Subsequent source adds authenticated readiness exchange, Android NSD discovery, Android Keystore identity, explicit full-fingerprint pin verification and a capability-only controller/worker path. These later changes are not yet included in build 33.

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

Standalone scheduler and mutual-TLS loopback tests passed GitHub Actions run 48325395058. Android worker source checks ActivityManager available memory and Android thermal status, and exposes explicit start/close lifecycle hooks; SDK compilation is separately checked in CI. No Android foreground service, pairing interface, model adapter, chunked tensor transfer, or distributed AI inference is complete. The capability endpoint reports actual readiness and advertises no unverified model adapter. Current messages are bounded to 16 MiB; larger artifacts require an authenticated streaming extension. In-flight native cancellation and end-to-end device validation remain necessary. Build 33 is an internal APK candidate. Test fixtures are synthetic, not device benchmarks.

## Pairing and discovery implementation
- Both users must independently verify the other device's complete SHA-256 certificate fingerprint before storing the pin. No trust-on-first-use and no shortened PIN claim; QR/manual UI is still pending. Keys are non-exportable Android Keystore EC keys; TLS requires matching certificate pins on both sides.
- DNS-SD lists nearby explicitly advertised workers, and resolves the selected endpoint. Discovered service names and addresses are not trusted identities. No media, prompts, model data or keys are advertised.
- Capability-only worker supports an authenticated connection test with no remote inference adapters registered; controller reports memory, storage and thermal readiness even when execution is blocked. Stop active sessions before revoking pairing. No listener starts by itself.
- Current SDK uses legacy NSD discovery; Android 17 target SDK 37+ requires local-network permission or a supported system service picker. On-device permission/lifecycle/UI verification remains required.
