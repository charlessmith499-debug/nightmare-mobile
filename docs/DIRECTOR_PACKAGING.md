# Director Android package readiness

Development branch only: `nightmare-director-wifidirect-build`. Neither
package workflow runs on push. Source verification is not hardware rendering
or permission to release. Do not dispatch either package workflow until
Charles has approved all implemented production requirements.

## Source-only verification

Require the Godot editor regression, tablet plugin Kotlin compile, full
Nightmare Mobile Kotlin import tests, live Godot/Kotlin phone bridge tests, and
package preflight tests. The two-shot live calendar fixture exercises real
editor dispatch, authenticated H3 settings, future shot editing, actual media
transfer, native-wire conversion, previous-frame continuation, persisted
revisions and completion receipt. A live loopback additionally verifies
manual Receive reuses the exact durable shot and the independent render
heartbeat cancels a silent/cooling shot before its next sampler progress event.
Fixture rigs, guides, inference output,
and ffmpeg assembly are not device inference or Android codec validation.

The package gate accepts a successful development-branch CI run only if its
relevant inputs are identical to the approved commit. It rejects a changed
source or missing CI result rather than silently accepting stale evidence.

## Tablet workflow

`.github/workflows/nightmare-director-android.yml` is manual-only. Supply
the approved full source commit, actual successful Godot and tablet-plugin
run IDs, the existing tablet APK signing certificate SHA-256, and explicit
approval phrase. The export checks the actual checked-out scripts rather
than obsolete Revision 22 digests. The signing key is reused from its prior
cache; failure to restore the exact key is a blocker, not a reason to
generate a replacement. The tablet package ID remains
`org.nightmare.director.rev23`.

## Phone workflow

`.github/workflows/nightmare-director-phone-android.yml` is manual-only.
Supply the approved commit, matching successful backend and engine run IDs,
successful importer and phone bridge run IDs, the installed phone application
ID and version code, a strictly higher new version code and three-part version name,
and the installed phone signing certificate SHA-256. The CI runner needs
the original phone signing key in configured repository secrets:

- `NIGHTMARE_KEYSTORE_BASE64`
- `NIGHTMARE_KEYSTORE_STORE_PASSWORD`
- `NIGHTMARE_KEYSTORE_KEY_ALIAS`
- `NIGHTMARE_KEYSTORE_KEY_PASSWORD`

**Phone application identity blocker:** This Director branch builds the
standard Nightmare Mobile application (`com.abrah.nightmare`). The saved H3
development handoff and the separate `h3-studio-av` branch specify
`com.abrah.nightmare.h3studioav`. They are not interchangeable Android updates;
matching the signer alone cannot preserve the other application's sandbox or
models. Confirm the exact installed phone APK identity and signer from that
APK before packaging. If the phone is on H3 Studio AV, integrate Director
against the actual installed H3 Studio AV source baseline and run all
verification there; merely changing the Gradle application ID would not
establish feature or data compatibility. The manual workflow now blocks an
ID mismatch before downloading runtimes, accessing signing material, or
starting an APK build. Do not uninstall either application to work around it.

Never post private signing material in chat or commit it. If the key or
GitHub workflow dispatch is unavailable, run the equivalent approved
commands in the authorized original signing environment on the development
branch; do not modify main to make a dispatch possible.

The phone workflow downloads the exact paired native runtime artifact from
the successful backend workflow. The staging script validates its manifest,
all hashes, native architecture and internal engine archive, then stages
only the paired native backend into the APK. The ordinary engine's
existing APK DSP assets stay intact until the separately provided verified
ABI 113 runtime is imported and activated. Final verification compares the
APK backend with the paired manifest and verifies the ordinary staged DSP
assets, JNI, NPU canary, package ID, update version and signing certificate.
Only then does it emit an artifact containing the signed phone APK, the
flat Android-importable runtime ZIP, source commit, manifest and SHA256s.

The pair is not automatically active merely because the APK installs.
On the phone, open **Director runtime setup** from the sidebar (separate from the minimal bridge), import the matching runtime ZIP and
activate it with the app's backend stopped. The phone's existing runtime
validation, authenticated capability report and H3 settings must succeed
before the tablet sends an automatic render. Explicit Receive stages the
same journaled media without launching inference when pickup is paused or the
runtime is unavailable. The existing phone heat-pause preference and thresholds
apply before model loading, before each new native render, and during
sampling. Director also honors Android's low-battery signal without a second
percentage setting. Both holds must clear before sampling resumes. The tablet
receives cooling or battery-hold status and can request correction. A
receipt opens a bounded 12-second next-request handoff; initial empty queues
do not hold the generation owner, and the existing capped wake lock renews
only at real shot/assembly boundaries.
No downloaded backend
executable is launched from writable app storage.

## Hardware acceptance (Charles)

Install over the existing apps without uninstalling or removing models.
Confirm both apps start and all approved tablet controls are visible in
portrait and landscape; confirm native gallery/file pickers. Connect Wi-Fi
Direct, choose the H3 node, activate the matching pair, author two or more
shots with identity photos, pose, prop, camera and dialogue; Render once.
Confirm automatic phone rendering, returned end frames, continued next
shot, pause/stop/revise/recovery, battery/thermal safeguards, completed MP4
with original dialogue/sound and selected continuous soundtrack, and
playback on the phone. Passing fixture CI is not a substitute for this.
