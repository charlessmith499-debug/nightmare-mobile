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

The prior H3 AV production packaging records provide a recovery map, not an
authorization to build:

| Candidate | Successful signing/assembly run | Workflow commit | Pinned source checkout |
| --- | --- | --- | --- |
| 709 / 1.6.400-h3studioav.32 | 50826514163 | ae32f02d3973cf163b3ce6cc5924aa5ac155d93f | 06272924439ad04f517268fa6ec44822b5ec639f |
| 710 / 1.6.401-h3studioav.33 | 50874772438 | 8f711ff11481d9c2a6e36ea55ccdd4a28c0aaa86 | 61ed272afbfc25e8e55ad8d0c1bded090a97a3d4 |

Both signed-package job logs report the H3 Studio AV application ID and
public certificate SHA-256
`fe6acee88575b4a41a9d2eb2d5d7651eeb0a9e7d15140794657fb5c9d2348c0f`.
The original workflows explicitly apply staged H3 changes using the pinned
source and the workflow commit's diagnostic/camera integration files; the
710 log verifies its ABI114 native input embed. A plain checkout of these
branches (whose unmodified Gradle version is 678) is **not** the actual
packaged 709/710 source tree. The Director ABI113 artifact must not silently
replace those ABI114 runtime components. First reconstruct the correct
installed H3 production baseline using the verified staged integration, port
the Director bridge and runtime contract while preserving H3 functionality
and user data, and compile/test that combination without assembling an APK.
Then verify the actual combined engine/backend and original signing identity,
with a version code above the installed version and H3-compatible version
name. The current standard Nightmare phone build cannot satisfy that gate.

The above establishes historical build identity; it does not identify
which version Charles currently has installed.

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
portrait and landscape; confirm native gallery/file pickers. Pair the devices once in Android Bluetooth Settings and grant Nearby
devices permissions. Open both apps and tap Connect on either one, selecting
the other device once; the receiving app accepts automatically. On the phone
use Nightmare Director, not the separate legacy Studio Bridge. For Studio AV
the matching native pair is bundled; no ABI113 ZIP activation is needed.
Choose the H3 node, author two or more shots with identity photos, pose, prop,
camera and dialogue, then transmit the prepared shots for automatic rendering.
Confirm automatic phone rendering, returned end frames, continued next
shot, pause/stop/revise/recovery, battery/thermal safeguards, completed MP4
with original dialogue/sound and selected continuous soundtrack, and
playback on the phone. Passing fixture CI is not a substitute for this.

### H3 Studio AV ABI114 integration path (source-only)

`.github/workflows/director-h3-studio-integration.yml` reconstructs the
verified H3 Studio 710 source at its pinned native checkout and original
package workflow commit, then composes Director's Android code into that
tree. No APK assembly, signing, or release operation exists in the workflow.
It keeps the H3 Studio Android application identity, production native/core
and model source, pre-existing Studio features and power controls. The
Director queue uses that same generation owner and the native ABI114
`av_references` transport: untimed, ordered identity photos are separate
from local-frame timed guides. When no identity photo is supplied, the
ABI114-required untimed reference is explicitly a composition-only opening
image; its mannequin appearance is not an identity instruction. The
existing ABI114 pixel budget is enforced before starting inference.

The H3 Studio runtime is sourced from the exact previously verified engine,
DSP and core artifacts. A generated manifest binds the APK's future bundled
assets to their hashes; the runtime import/activation UI for ABI113 is not
carried into the H3 variant. The historical native source is left unchanged.
The ordinary Director app remains intact for its existing regression suite.
Passing this source workflow is required before preparing a separate,
explicitly authorized H3 Studio-compatible phone packaging gate. It is not
authorization to assemble an APK, and it is not proof of device inference.

### ABI115 production packaging approval (source-only preparation)

The ABI115 phone and tablet package recipes require green Studio ABI114 **and**
ABI115 compilation/regression jobs, H3 importer, phone bridge, Godot and
tablet-plugin (including photo inference) jobs. They also verify the three
jobs of the pinned native pair run 52783084688. Each result must cover identical
tracked inputs, not just be green on an unrelated commit.

Both packaging recipes now trigger on an explicitly authorized
`.github/director-package-approval.json` change on the development branch,
not on source/workflow changes. This branch-local trigger is needed because
the Director workflows do not exist on main. Do not create the record until
the owner specifically approves APK assembly after source verification. Its
schema is 1, with `approved_source_sha` equal to the parent commit,
`approval` equal to `ALL APPROVED FEATURES VERIFIED`, and successful
`preflight_run`, `production_run`, `importer_run`, `bridge_run`, `godot_run` and
`tablet_plugin_run` IDs. The approval commit may alter only that file.
Neither this document nor the preflight can authorize assembly.

The phone recipe stages the exact ABI115 pair and verifies the baked runtime
manifest plus native bytes after signing. The existing Studio AV application
ID and permanent signing identity are unchanged. Signed phone run 53015682921
delivered code 714 (1.6.405-h3studioav.37); the next package is code 715
(1.6.406-h3studioav.38). The tablet recipe obtains the version and signing
identity from the latest signed tablet artifact, run 53022282834 (code 5),
and increments it to code 6 with a visible version name of 1.0.6. It verifies
that the photo inference plugin and ONNX runtime are included. Both recipes
retain exact application IDs and require their existing signing keys.
Neither recipe starts without a fresh, separately authorized approval record.

A successful source-only preflight or compile is not on-device rendering
verification. The existing physical acceptance test remains the owner's
final device test, not a prerequisite for the source-only workflow.
