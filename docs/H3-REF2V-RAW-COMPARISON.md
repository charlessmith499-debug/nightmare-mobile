# Raw two-shot Ref2VA comparison (phone only)

Do not begin device testing until the cumulative Android candidate passes and an explicitly requested update is installed. This protocol is not an assertion that v1.0 fixes drift.

## Controls

- MiniMax H3 Reference; same two character images and pose reference, same independent reference mapping, same soundtrack file.
- 640 x 384, 56 frames per shot (2.33 s at 24 fps), exactly two numbered shots; shot seed strategy Fixed, base seed 1234. Four Euler evaluations, CFG 1.
- Follow the person OFF in both arms. Source inspection confirms this gates prompt injection, detector, per-shot guard/retry, and final framing crop. This is a diagnostic isolation, not a permanent removal of camera functionality.
- Smooth motion OFF; colour lock OFF in both arms so the continuation uses the generated terminal image without colour processing. Keep all other settings equal. Use the phone's established thermal protection. No longer than two shots per arm.
- A: no manually selected turbo adapter (installed v0.1 remains the model's own adapter); native shift 12/3.
- B: select exact verified v1.0 ComfyUI BF16 candidate at strength 1.0; legacy adapter excluded, request shift 6/3.
- No other LoRAs in either arm; no diagnostic sigma override. Changing adapters changes the clip/cache identity. Confirm both arms actually render rather than use previously completed cached output; do not delete completed user videos.
- Log adapter path/version, applied tensor counts or loader warnings if available, per-shot seeds, sampler settings, per-shot elapsed times and peak temperatures. Preserve both generated videos.

## Test master prompt

subject_definitions:
S1 is the man from Picture 1, in a dark hoodie and blue jeans. S2 is the woman from Picture 2, in a plain white hoodie and blue jeans. Picture 3 is a pose guide only. Preserve identities and clothing; exactly two people.

detailed_description:
A snowy park at night, warm Victorian gas streetlamps, falling snow. Both people stay in the same full-body composition with comfortable margins.
[Shot 1] The couple faces each other and closes the distance. S1 gently removes S2's hat and tosses it down. The camera keeps both dancers together in view.
[Shot 2] Without changing identities or perspective, the couple moves into an Argentine tango embrace and begins a controlled turn. The camera follows their combined centre, not the hat or scenery.

overall_soundscape:
Quiet snowy park ambience.

non_diegetic_music:
Use the supplied continuous Argentine tango soundtrack.

retention_analysis:
Retain S1 and S2 throughout. Use Picture 3 only for body pose.

## Evaluate

Compare the first, middle and last frames of each shot and the actual motion across frames. Use fixed environmental landmarks to distinguish unexpected camera panning from legitimate subject motion. Record whether the final frame is usable for continuation, whether both dancers remain visible, and whether motion, faces, hands, clothes and audio stay coherent. No automatic rejection, retry, or recentering may count as a model-level improvement.

If B succeeds and A drifts, it supports the v1.0 adapter/schedule pair as a candidate correction, not proof that adapter weights alone caused the defect. If A and B both drift, examine continuation conditioning and sampling rather than reinstalling/retraining blindly. If neither drifts, the short test is inconclusive; use the original reproducible failing shot next. If B degrades identity, movement or audio, keep legacy available. Only after a short comparison merits it, test a separate deliberately framed zoom to both faces during the final kiss and then a longer multi-shot sequence.

Do not promote to the tablet or remove the existing camera safeguards permanently until the device evidence supports that decision.
