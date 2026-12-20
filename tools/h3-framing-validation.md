# H3 framing validation — release blocked

Base 706, 1.6.397-h3studioav.29, feature/h3-guides-706, a0541baf03dcc52036cd1a65f04d26afe41912ec. No package was built, signed or published.

## Source and model

The model came from [OpenCV Zoo](https://media.githubusercontent.com/media/opencv/opencv_zoo/main/models/face_detection_yunet/face_detection_yunet_2026may.onnx). The [upstream documentation](https://github.com/opencv/opencv_zoo/tree/main/models/face_detection_yunet) identifies the May 2026 dynamic input version and the directory's MIT license. The original Shiqi Yu license accompanies the model in assets/yunet. Verified 229738 bytes and SHA-256 ebafce4e3c118d6554634be5c27ab333b4c047a9a8c3faf1d7cf93101c22f0f0. The lazy session also checks both at runtime.

H3YuNet uses raw planar BGR and black right/bottom padding. It decodes the box and score heads at strides 8, 16 and 32 according to OpenCV FaceDetectorYN. Facial landmarks are unused. Integer box NMS uses IoU 0.3 and top 5000. Ordinary matching uses 0.65 and 0.70. The experimental merged-pose path considers 1× proposals down to 0.35 only when two 2× detections meet 0.70 and at least one matched original meets 0.65. A smaller detection near a confident wrist may be excluded as a hand. Coarse centers can be half a face width apart only when their 2× partners are at least a full face width apart. These choices were developed using the supplied sheets and require independent testing. Numeric equivalence across all OpenCV implementations has not been established.

## Decision boundaries

MoveNet remains primary. Two cross-scale faces can support directed close-ups. Full-body corroboration can use two compatible pose slots or a single merged envelope. The latter requires a strong interior pose, four torso landmarks, a matching head, two confident separated ankles near the bottom of the body, and compatible face positions and sizes. This is evidence of retention only. It cannot prove which person owns each ankle, and a hidden or cropped second body remains a risk. Only verified MoveNet groups can drive encoder crops.

Repeated misses retain the conservative retry boundary but are logged separately from sustained geometric loss. An unavailable check or unresolved endpoint blocks acceptance in the guarded part path. Diagnostics retain 706's attempt sheets and evidence logs. Raw temporary parts are still cleaned up. The actual restored join is rechecked before continuation without changing the checkpoint format, key or committed frames. The aggregate multipart encoder pass skips supplementary inference.

## Local evidence

* Applied the eight ABI 112 and audio patches and the H3 handoff, camera, reference, schedule, fusion, fidelity, package700 and guides scripts followed by h3_android706.patch in a separate checkout. Inspected resulting WanVideoNode before approval, append and journal commit. The original 706 release workflow pins older revisions and must remain closed. A future authorized release must use the validated source revision and verify the model and license in its assets.
* Compiled the staged detector, PoseModel, OpenPoseRender, framing validator, camera policy and Android instrumentation test using Kotlin 2.2.21, Android 14 classes and classes.jar from onnxruntime-android 1.29.0. Used a stand-in for PoseDetector's installation lookup in the isolated JVM harness. No complete Gradle application build or Android native execution.
* Passed 27 framing JUnit tests and 12 camera policy tests. Excluded the widget-order test that requires the complete application. Covered synthetic body envelopes, occlusion, misses, duplicate/extra slots, margins, drift, directed zoom, cancellation propagation and estimated memory admission. Passed 10 Power700Test cases including checkpoint rollback and 4 device preflight Python tests.
* Linux CPU, AMD EPYC 9V74, ONNX Runtime 1.29.0, one intra-op thread. Two tiles of scikit-image's NASA astronaut sample produced two spatially distinct face boxes at both scales. This checks decoding and matching only. Median wall time in ms for the Kotlin engine on black RGB buffers, seven calls after one warmup per size, excluding session creation and MoveNet.

| Input | Original | 2× |
|---|---:|---:|
| 240×135 | 2.9 | 10.9 |
| 640×384 | 8.4 | 41.6 |
| 960×544 | 22.1 | 104.0 |

Peak sampled process RSS was 349592 KiB across the combined host benchmark including JVM, photo, session and multiple buffer sizes. This does not isolate incremental memory. One scan reserves 12 bytes per padded 2× pixel for the direct buffer, 11.25 MiB at 640×384. The provisional guard skips low-memory devices and inputs exceeding 4194304 padded pixels, and requires 64 MiB plus 96 bytes per padded pixel above Android's low-memory threshold. These limits require measurement. No battery or thermal controls changed.

## Private 706 contact-sheet replay

The ZIP contained both requested 720×852 JPEGs. Decoded each as 3 columns by 4 rows, 240×180 pixels per tile, skipping 44 header rows and 22 label rows per band. Frames 0 through 55 in steps of 5 differ from the original 11 validation samples. JPEGs, derived RGB and crops stayed outside the repository.

The first two-slot implementation retained only 11/24, produced zero supplementary passes and left both endpoints unresolved. The revised Linux replay ran production Kotlin scan and candidate decoding, Xenova MoveNet MultiPose Lightning (19049169 bytes), and YuNet with ORT 1.29.0. A host adapter used Java ImageIO and bilinear Java2D letterboxing in place of Android graphics, supplied installed model paths, and simulated adequate RAM. This cannot validate native Android behavior.

| Attempt | Strong pairs | Additional corroborated | Unsupported | Actual frame 55 | Sustained loss | Unresolved run |
|---|---:|---:|---:|---|---|---|
| 1 | 5 | 7 | 0 | Corroborated | No | No |
| 2 | 6 | 4 | 2 | Corroborated | No | No |

Attempt 2 frames 5 and 45 lacked two confident ankles. Neither attempt enabled an encoder crop. The all-frame diagnostic matched 24 of 24 pairs with YuNet and MoveNet wrist positions from up to two slots above 0.01. The conditional scan uses the production 0.12 pose floor. Production runs it conditionally and skips already verified pairs. The face count is distinct spatial evidence, not identity recognition.

Negative controls used the first ten thumbnails per sheet twice, removing 48 rows at the top or bottom. Additional controls used all 24 thumbnails with the last 29 rows removed, first 35 rows removed, leftmost 112 columns retained or rightmost 130 columns retained. None of the 40 primary or 96 additional crops passed. These are new derivatives of the same two sheets. A withheld control includes uncertainty as well as positive clipping evidence.

## Tango Spin Out Back V2

The supplied fixture is deterministic synthetic motion with a stationary camera, 640×360, 24 fps, 230 decoded frames. The supplied angle runs from 0 to 1080 degrees and returns to 0. All 6440 projected joint points were in bounds. That establishes the expected framing of the rig joints only. The test does not establish motion realism, mesh visibility, accuracy on H3 renders or Android resource use.

The original patch failed this previously unseen clip. It supported 30/40 scheduled samples and 172/230 frames in a separate dense replay. Its final frame was uncertain. The independent baseline prompted a change, so the subsequent results on this same clip are development results.

When exactly one strong interior pose has head and torso evidence but is ineligible for the YuNet path, the new check reflects scratch pixels horizontally and reuses the existing MoveNet session once. It requires two interior poses with separate heads, torsos and ankle centers, four torso joints and positive ankles per pose, and alignment with the original pose. Only the resulting envelope is mapped back. No pixels are written to the source, no earlier frame is substituted and no crop is authorized by that evidence. This adds compute on eligible misses. No additional model is loaded by the reflected pass.

| Replay | Direct | YuNet + pose | Reflected MoveNet | Uncertain | Supported |
|---|---:|---:|---:|---:|---:|
| Normal schedule | 29 | 1 | 10 | 0 | 40/40 |
| Every frame | 167 | 5 | 56 | 2 | 228/230 |

Normal sampling selected frames 0 through 228 at stride 6 plus 229. The extra dense diagnostic set only the temporary NMV header rate to 4 so the same validator selected every frame. Unresolved zero-based frames were 95, 196. Both runs corroborated the actual last frame, reported no sustained loss or unresolved run and returned no crop or recovery plan. The original and revised figures use Linux CPU and the graphics adapter described above. Timings from concurrent host tests are unsuitable for Android estimates.

For each of the 40 scheduled frames the controls removed the top 110 rows, removed the bottom 120 rows, or blacked out everything right of the midpoint between projected head centers. All 120 controls were withheld. The head and foot series showed sustained loss. The partial-scene mask was unresolved and blocked. The mask approximates disappearance and cannot replace a real subject exit test.

## Device evidence and endpoint revision

Framing Lab 1.0 used the previous endpoint order on Android API 37 arm64 with ORT 1.29.0 CPU. The spin supported 29/40 baseline and 40/40 combined, and both sheets cleared with 22/24 total. All 16 cropped samples were blocked. Combined spin took 868 ms versus 663 ms. A 61-second loop cleared all 64 passes with 281 MiB sampled peak process PSS, thermal status 0 and battery temperature rising from 26.7 to 31.4 °C. This is a standalone diagnostic, not full H3 resource evidence.

The new candidate tries the reflected view first on eligible first and last frames. If inconclusive it may also evaluate YuNet on the original RGB. This extra boundary cost and the new order have not been tested on Android. The 39 focused Kotlin tests passed after staging. The revised Linux replay retained both original endpoints and 22/24 sheet samples, all 40 scheduled spin frames, and withheld all 136 sheet controls and 120 spin controls.

## New motion validation

Blender 4.3.2 rendered the two Grab3D CC0 rigs with approximate joint rotations and synthetic hand contact. Each case used 17 RGB samples, 640 × 360 at 4 Hz. Projected mesh bounds establish frame inclusion, not visibility through occlusion or anatomical correctness. Tests called the staged framing code on Linux with the Android graphics adapter. They did not run the full app.

| Case | Result |
|---|---|
| Deep dip | Initially 15/17 with uncertain end. Revised 17/17 including both boundaries. |
| Rotating lift | 8/17 supported. Nine uncertain samples including a five-sample run. End clear. Shot withheld even though both meshes stayed inside. |
| Directed zoom | All 6 opening samples and 11 tight samples supported. No crop. |
| Same zoom under full-body policy | Sustained unsafe framing and risky end. Blocked. |
| Follower walks out | Two unsafe samples followed by seven unresolved. Actual endpoint withheld. |

## Tracking prototype rejected

A separate Linux experiment used ONNX Runtime 1.23.2, MoveNet and OpenCV CPU pyramidal Lucas-Kanade flow on 97 Blender frames at 24 Hz. Every sixth frame matched the corresponding existing lift sample pixel for pixel. The tracker used head, shoulder, hip, knee and ankle predictions. Forward and backward tracking from adjacent pose anchors was limited to 12 frames per direction. Labels were reserved for evaluation. Neither the tracker nor OpenCV was added to the app.

The upright pass found 24 potential two-body anchors and bridged zero missing poses. Adding sideways views yielded 57 potential anchors. Only samples 4 and 12 of the nine missed samples also showed agreement from both temporal directions. Maximum ankle error was 114.5 px even using the nearer foot of the assigned rig. The rotated variant incorrectly agreed on dense frame 50 with the bottom 120 rows removed. Head removal, blank frames and blank final frame did not yield false temporal agreement. These are tracker component checks, not app acceptance results.

## Release blocked

The safe rotating lift is still rejected. Preserve the exact endpoint and evidence thresholds. Independent lift validation, revised Android boundary testing, and integrated resource, cancellation, checkpoint and audio checks remain outstanding. No package generated.

## Diagnostic frame selection and density check

The staged rejection sheet prioritizes LOSS and UNCERTAIN frames and always includes the true first and final frames. Remaining slots show context. Labels reflect the latest scan of the current attempt, including any recovery rescan. The 12-frame limit remains. No added model calls. On the lift, indices 0, 1, 3, 4, 6–10, 12, 13 and 16 included every uncertain sample. Stage scripts including h3_android706.patch succeeded. Android rendering remains untested.

29 framing tests passed. Linux JVM replay with graphics substitutes supported 22/24 private tiles with both endpoints clear and withheld all 136 crop controls. Spin supported 40/40, with no supported samples among 120 absence and clipping controls. Dip and directed zoom supported 17/17 each. The same zoom under full-body policy failed. Exit was withheld. Lift remained unresolved with 8/17 supported and a clear final frame.

Test-only dense replay tried reflection first on eligible frames and evaluated all 97 frames. 56 remained uncertain including frames 44 through 60 inclusive. The additional computation did not resolve occlusion. Keep production sampling and guardrails unchanged. No Package 707.

## Restored frame cancellation checks

The scan polls before opening MoveNet and after sampling. Staged source and Android instrumentation tests compiled against Android 14 and ORT Android classes with a substitute MoveNet file locator. Linux ORT CPU with simulated Android context and bitmap classes passed all 29 framing tests. For each private 706 sheet, resumeEndpoint accepted the true final tile, withheld a blank replacement, propagated cancellation after creating its temporary file, and left no temporary join or changed input bytes. A separate harness cancelled on the final poll of both scans and both threw cancellation. This exercises restored frame validation only. Full Android checkpoint, thermal and audio validation remains outstanding.

## Interrupted shot audio regression

Seven Linux JVM tests passed using staged AudioMux, H3Soundtrack and H3SoundtrackInput with the checkpoint class. H3FramingResumeTest interrupted synthetic shot two during RGB writes and again after generated PCM append before journal commit. Both restores returned the exact first-shot RGB, PCM, format and journal. Retrying with one frame of overlap yielded five RGB frames and 1,600 contiguous mono samples at 8 kHz, 25 fps. Six WAV tests included a thirteen-shot stereo timeline. Staging preserved the new test. These checks do not exercise Android codecs, full rendering, process termination or actual playback. No audio or checkpoint production source changed.

## Single-shot output protection

Inspection of the staged encoder found that direct two-person H3 shots with Follow enabled could log a warning and still export LAST_FRAME. Require a completed scan, a clear final frame, no sustained loss and no unresolved run before encoding this path. Reuse the multipart rejection sheet writer. Sequence and multipart checks remain before shot commit. Camera planning, generation, audio and checkpoint formats are unchanged.

The 706 patch sequence applied. Compiled the extracted staged guard and shared sheet writer with Android classes, stub node and clip dependencies, and the validator. All 30 framing tests passed on Linux JVM. This is not a complete app build or an on-device test of the new output gate. The 1.1 device report covers the underlying scan and resume checks. Rotating lift and full Android generation remain open.
# Standalone Framing Lab 1.1 on Android API 37, arm64, ORT CPU 1.29.0

Spin supported 29/40 baseline in 577 ms, 40/40 combined in 785 ms (29 verified, 11 corroborated, 1 YuNet). Both 8-frame crop sets blocked. Sheet 1 went from 5 to 12 supported in 448 ms combined. Sheet 2 went from 6 to 10 supported in 410 ms combined with 2 uncertain. All three actual endpoints clear, blank replacements uncertain, cancellation and integrity checks passed.

43/43 repeated 40-frame scans clear in 60 seconds. Sampled peak app PSS 266 MiB. Battery 36.5 to 38.1 °C. Android thermal status rose from 0 to 1 (light). First and last five median scan times 920 and 1523 ms. Earlier 1.0 started at 26.7 °C, so throughput is not a controlled version comparison. No full render, Android process recovery or rotating lift exercised. Release remains blocked.

## Encoding-only resume

The assembled durable restore can return done == n. Previously the check inside the next-shot loop was unreachable then. Revalidate the last committed RGB before entering that loop, using the final committed shot's framing intent. Keep the checkpoint format and stored bytes unchanged. Source inspection confirms doubled output ends at the final original index. Color matching can change RGB before commit. No on-device encoder or color fidelity comparison was performed.

Staging passed. 38 JVM tests passed together (30 framing, two recovery and six soundtrack tests). The new regression tests both partial and completed boundaries, trailing bytes, missing RGB and all endpoint states. The full app and rotating lift remain release blockers.
