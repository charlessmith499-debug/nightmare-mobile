# Independent H3 performance-evidence workstream

Base: 3469146f3106450854cda1a2f8f039d73e7f0a4c (isolated low-memory branch).
No changes to the current validation revision or APK assembly.

The Studio history now includes a copyable comparison of the latest eligible explicit A (executor-only) and C (confirmed split-diffusion) trials. Both must use the same workflow scope and executor, have recent completed non-interrupted results, actual memory and thermal observations, comparable starting temperatures on both devices (within 2 C), and verified native worker compute for C. It reports render and generation wall time independently, executor native peak RSS, and peer graph count, compute time and peak RSS. A single comparison is preliminary, not proof of repeatability or image quality. The report does not affect scheduler decisions and does not copy prompts, media or peer identifiers.

Physical test sequence: preserve the same workflow, inputs, seed, resolution, clip duration, LoRAs, soundtrack and thermal limit. Run A and C twice each, allowing both devices to cool to similar start temperatures. Compare output for character consistency and motion quality in addition to the measured timing. If C is unconfirmed, do not treat it as a split trial. B is media assistance only. No APK until requested.

Focused tests added to StudioBridgeTest; Android compile and test results pending.
