# H3 reference reuse audit

Baseline: package 696 development branch. Candidate: reference-fidelity development branch.

## Verified source path

- ABI112 Android staging prepares the independent RGB8 references before dispatching the multipart loop. The same list is passed to each videoAv call.
- The Android API serializes the RGB8 list to Base64 in each request. The native endpoint validates its shape and decodes the bytes into the request-owned buffers.
- PipelineDit passes borrowed RGB pointers to generate_video for the duration of that call. The pointers are not a persistent cache contract.
- The downstream vision tower and model conditioning are not demonstrated to be reusable across different prompts, continuation frames, backend restarts, or model changes by these wrapper sources alone.

## Decision

Do not add a second Android reference cache or persist native conditioning tensors until the engine-level lifetime and equivalence are established. Keep the existing independent reference budget, model files, and safety limits. At 640x384 the reference budget is 245760 pixels, or at most 737280 RGB8 bytes per request before Base64 and JSON overhead.

The candidate reports one-time reference preparation duration, dimensions and RGB byte count. This is not a measurement of native vision encoding time.

## Verification before a native optimization

1. Collect timings for Android preparation, backend request parsing, vision encoding, reference latent conditioning, and sampling separately; check actual resident memory on each device.
2. Compare identical reference content under different shot prompts, continuation frames, seeds, and explicit appearance changes.
3. If an engine-level cache is justified, key it by ordered reference content and dimensions, model/adapter configuration and preprocessing contract. Include any other dependencies demonstrated by the encoder implementation.
4. Restrict cache lifetime to one authorized render/backend context and discard on model or backend changes, cancellation, or memory pressure. Do not cache prompt-dependent embeddings as if they were image-only features.
5. Require equivalent conditioning and repeatable visual output, no regression in memory, and a measurable speedup before enabling by default.

No native cache is implemented or benchmarked by this audit.
