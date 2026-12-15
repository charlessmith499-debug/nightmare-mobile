# H3 cumulative camera and shot-seed candidate

## Candidate and validation

- Parent install package: 690 (1.6.381-h3studioav.13).
- Candidate source for camera plus selectable shot seeds: `00ccf963f26b4cc9f12a23b6097434b44fc081e5`.
- Exact-source Android validation: run 49583377891. Require conclusion success before assembly.
- Camera-only predecessor validation: run 49581877728, successful; not a substitute for the cumulative validation.

## Packaging requirements (do not assemble until explicitly requested)

The existing 690 packaging workflow is a historical, SHA-pinned workflow. Do not rerun it to produce the new candidate.

A successor package must:
1. Checkout the exact successfully validated cumulative source, and verify its SHA and ancestry from 690.
2. Apply existing ABI 113 patches, then `tools/h3_handoff_abi113.py app .`, then `tools/h3_camera_integration.py .`, matching the validation order.
3. Include H3ShotSeedsTest in the focused Android regression suite.
4. Preserve the native-source checksum and ABI verification. Update only the narrow reviewed Android-source allowlist for the candidate files; do not relax the native provenance gate. Reuse the verified Foxlet AAR and native inputs if the exact checks succeed.
5. Advance versionCode beyond installed build 690. Preserve the existing application ID and verified permanent signing identity, validate the signature and embedded native files, and refuse a mismatch.
6. Keep phone and tablet on one cumulative code line. A phone-only test candidate does not require a tablet installation. Do not mark experimental changes accepted for the tablet until phone render verification succeeds.
7. Retain the verified artifact and checksum for repeated downloads; do not assume the previous APK or a temporary URL remains available.

## Controlled phone-render test

Use the same reference images, prompt, soundtrack, dimensions, frame count, step count and smooth-motion setting for each comparison. Start with base seed 1234. Compare Sequential and Fixed; Random is optional. Record per-shot seed logs, retries, missing/edge detections, total render time, and whether both dancers remain visible, particularly through the hat removal and subsequent dance. Check that the final intentional close-up and original soundtrack survive. Assess visible continuity, not just detector results.

Fixed means normal shot attempts reuse the base seed; a framing retry intentionally uses an alternate seed. Filenames and continuation depend on shot index, not seed. Sequential is the default for old workflows. Random is reproducibly derived from the base seed so unfinished shots do not re-roll on resume with the same resolved seed.

## Acceptance boundary

Automated success validates compilation and selected regressions, not physical-device output quality. A failed detector or sustained framing loss is not proof of corrected camera choreography. Confirm camera behavior and bridge interoperability with the current tablet before treating the update as accepted. Do not uninstall either existing installation.
