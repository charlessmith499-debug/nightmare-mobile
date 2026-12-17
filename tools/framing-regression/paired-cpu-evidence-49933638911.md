# Paired CPU continuation evidence — run 49933638911

Artifact: https://github.com/charlessmith499-debug/nightmare-mobile/actions/runs/49933638911/artifacts/17065130877

Tested workflow head: a90c012cfa36c050ea58c1f5aad47e48848a6a4a.

Both continuations used the same prior output frame, original reference, seed 1234, 256x256, five frames at 24 fps, four Euler steps and the same fusion LoRA. Only the corrected invocation supplied `--extra-sample-args nm_h3_continuation_anchor=1`.

| Metric | Baseline | Corrected |
|---|---:|---:|
| Exit code | 0 | 0 |
| Anchor updates | not enabled | 4/4 |
| Wall seconds | 803.28 | 822.63 |
| Peak process RSS KiB | 15553684 | 15604504 |
| Opening-frame RGB MAE vs previous endpoint (0–255) | 4.8831 | 3.9164 |
| Final-frame RGB MAE vs previous endpoint | 7.5992 | 7.8186 |

All 15 decoded frames were inspected. The red square remained centered in both continuations, with detected red-pixel centroid approximately (127.5,127.5) throughout. Red mask: R-G > 35, R-B > 35, R > 100, on decoded RGB. Neither continuation demonstrated the requested rightward movement. Opening-frame MAE fell by about 19.8%, but the final frame was slightly farther from the previous endpoint. Pixel similarity is not a framing or motion-quality metric.

## Release decision

Package 699 remains blocked. This run proves native activation and file production on Linux CPU, not human framing, movement compliance, Android HTP parity, or mobile memory safety. The observed 50 MiB RSS difference and 2.4% wall-time difference are single-run CPU observations, not a mobile resource guarantee.

## Next validation gate

Use a non-private, license-cleared human fixture with known subject positions and deliberate motion over more than five frames. Reuse the same continuation input, references, prompt, seed, and sampler for both variants. Include a baseline that exhibits drift; otherwise the comparison is inconclusive for drift correction. Compare subject retention, normalized center drift, edge incursions, endpoint continuity, and action/motion compliance. Include an intended camera movement or close-up case so an anchor cannot pass solely by freezing the image. Verify 4/4 activation again and validate on Android/HTP before release. Keep existing regression fixtures and release gates intact.
