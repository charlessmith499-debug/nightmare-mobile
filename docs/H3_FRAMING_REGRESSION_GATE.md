# H3 framing regression release gate

Status: BLOCKED for a replacement phone APK claiming to fix framing until evidence below is satisfied. Compilation and synthetic unit-test success alone are not framing validation.

## Recorded physical-device baselines (2026-12-16)

These are anonymized observations from existing user reports, not newly run tests. Original image pixels remain outside this repository.

| Build | Attempt | Samples | Body missing | Edge | Longest missing | Endpoint | Full-body missing | Full-body unsafe | Safe bottom | Corroborated pairs |
|---|---|---:|---:|---:|---:|---|---:|---:|---:|---:|
| 697 | 1 | 11 | 6 | 11 | 6 | RISK | 6 | 0 | 5 | not reported |
| 697 | retry | 11 | 6 | 11 | 6 | RISK | 6 | 1 | 4 | not reported |
| 698 | 1 | 11 | 6 | 11 | 6 | RISK | 6 | 0 | 5 | 0 |
| 698 | retry | 11 | 6 | 11 | 6 | RISK | 6 | 1 | 4 | 0 |

Both builds accepted shot 1, rejected shot 2 twice, and reported preserving completed shots. All 11 sampled frames required full-body framing. Earlier reviewed 697 sheets reportedly showed both subjects still visible through the end in both attempts despite the validator rejection; verify full-body margins separately. An older reviewed render exhibited genuine subject loss after camera drift. Exact 698 sheets have not been visually recovered in this review. Do not assume identical metrics establish identical pixels.

## Required regression matrix

- Real subject leaves frame or sustained drift: reject, including unsafe continuation endpoint.
- Natural two-person embrace/occlusion, both subjects actually retained: do not reject solely for a missing detector slot or padded bounding-box edge; independently validate visibility and shot intent. A visible head alone is not proof of full-body composition.
- Intentional final close-up: require appropriate face evidence instead of full-body margins; retain general-purpose moving-camera support.
- Uncertain detector evidence: report uncertainty separately from proven clipping; never silently accept a bad continuation, synthesize evidence or loosen thresholds simply to pass the case.
- Retry: demonstrate the actual effective seed, prompt, reference order, continuation input and camera conditioning changes where applicable; identical aggregate outcomes are not progress.
- Preserve earlier accepted shots, identity/reference roles, uninterrupted soundtrack, bridge compatibility, thermal limits and low-memory behavior. Do not add a second heavy model or increase render settings as a hidden workaround.
- Use previous comparison configuration when applicable: 640x384, 24 fps, 4 steps, same seed, same references and prompt; no additional user-selected LoRA. Record any differences.

## Evidence and release procedure

1. Trace the actual installed build to a source commit and identify the changed execution path. Investigate generator/continuation and validator separately.
2. Recover original rejected sheets or raw frame/candidate records when available. Label actual subject visibility, clipping, natural occlusion and intended shot type sample-by-sample, including the endpoint. Keep private imagery out of the public repo. Build replay fixtures from labeled evidence; aggregate counts alone cannot replay the detector. Synthetic cases supplement, not replace, the real replay.
3. Run focused tests against old and candidate implementations on the same evidence; publish expected/actual results and demonstrate that the old failure is reproduced and candidate behavior improves without accepting genuine drift. Preserve the original evidence and add newly discovered failures to it.
4. Run relevant unit/integration tests and Android compile checks. Report exact commit, test commands/results, and remaining blockers. Clearly separate host replay, synthetic tests, and physical-device results.
5. Before requesting another device package, require successful relevant replay and regression checks, and a concrete change to the failed path. If replay inputs cannot be recovered, report the gate blocked rather than claiming success. Do not keep issuing replacement APKs for equivalent failures. A specifically authorized diagnostic-only package may be an exception, clearly labeled.
6. A physical-device test is the final acceptance gate, not something host validation can guarantee. Prefer a minimal shot-2 continuation test if supported, reusing the accepted shot-1 input, before a long full render. Compare actual visual results, runtime, RAM and thermal behavior; record new evidence and reopen the gate on any regression.

A package may be called **fixed** only after the relevant physical-device acceptance test succeeds. No validation result is implied by this policy document.
