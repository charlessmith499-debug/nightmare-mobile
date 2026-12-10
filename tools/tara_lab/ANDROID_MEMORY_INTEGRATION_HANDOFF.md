# Priority device-test handoff — Android TARA memory and integration

User request, 2026-12-10: prioritize integration and better memory handling. Do not require another test of current APK or another log from user right now.

## Evidence
- Nightmare 1.6.364-two-person.12.14-tara.1, Samsung SM-S948U (SM8850), Android 17, 11,084 MB usable reported RAM. Separate installed app using shared downloads; both required files installed; advanced graph inputs prompt, image, clip, image_2, video configured. Low-RAM SDXL and Anima enabled in first report.
- First run: Android explicitly closed app to free memory. Start 2,809 MB free; 06:07:36 prompt 2,870, image 2,865, clip 2,832, image_2 2,827, video 2,822 MB. Minimum 807 MB at 06:12:01.
- Second run after user followed memory-clearing instructions: approximately 5 GB free at start; crashed before completing Preparing. No second log available. Suspect memory pressure but do not assert cause without diagnostics; native graph/adapter failure also possible.

## Engineering priorities
1. Audit actual Android preparation/inference integration, distinguishing installed APK behavior from standalone lab validation. Map concurrent model residency, adapter staging, weight conversion, media decoding, conditioning, graph compilation, CPU/NPU allocations and duplicate buffers.
2. Add persistent stage-level diagnostics flushed before/after expensive work: available RAM, PSS/RSS, native heap, backend allocations where available, allocation sizes, stage/model/adapter names, and recovered Android process exit reason on next launch where supported. Distinguish OS kill from native failure.
3. Implement a bounded-memory scheduler: sequential model residency where dependencies permit; release preprocessing buffers before sampling; bounded frame decoding; reuse backend allocations; avoid duplicate weight and LoRA staging; evaluate mmap/lazy loading and chunked adapter application with numerical compatibility tests. Account for shared physical memory and backend allocations. Use conservative per-stage preflight and controlled failure instead of OS termination; do not silently degrade resolution, motion conditioning or identity.
4. Continue standalone native TARA validation (temporal RoPE, compact attention, BF16 adapters, genuine full H3 forward) and integrate validated path into actual Android execution in coordinated branch. Preserve existing bridge and avoid unrelated APK churn. Assess existing phone/tablet distributed execution for compatible stage offload if local peak remains excessive; do not treat device RAM as a single shared pool.
5. Acceptance: persistent memory trace, tested failure handling, verified actual integration and genuine motion-transfer output with both identities, measured peak on target device. Compilation or synthetic probe alone does not prove end-to-end generation. Report commit/build evidence and unresolved limits. Do not ask user to retry until actionable fixes have been validated.

This is a handoff, not an implemented fix. The latest test evidence supersedes assumptions that freeing RAM alone will resolve the issue.
