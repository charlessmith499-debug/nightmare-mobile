# Contact-sheet regression evidence — actual image comparison

Eight supplied images were deduplicated by SHA-256 of decoded RGB pixels, resulting in three unique contact sheets. Each was split into 12 scene frames (0, 5, ..., 55), 36 frames total. Private images are excluded from this public repository. The private artifact is named h3_regression_fixtures.zip and includes lossless extracted PNGs, a frame-label manifest, diagnostic code and measured results.

| Case | Expected subject retention | Decoded sheet SHA-256 | Measured absolute horizontal background displacement, final frame |
|---|---|---|---:|
| retained_1 | accept | 2ef9224734d469321330ea7e85e5b7daed6677bc2d997228c96bbe3ea55e41f5 | 2.15% |
| retained_2 | accept | b1706703e9e314de1a2a4260a5c3edc2b524f14a8d928ce3bc86b5068cb2a042 | 3.12% |
| drift_1 | reject | 35cd8754eb6ea1b8fd564319666b4d90e844c71c9c59d3f4907771a4f296ee09 | 47.85% |

The supplied 697 and 698 sheets match exactly at decoded pixel level for the two retained sequences. This does not establish that every original video frame or generation input matches. The blue-hat sequence shows real sideways drift and clipping at frames 40–55; both retained sequences show two people throughout, including natural embrace occlusion, with minimal footroom. The labels concern subject retention, not wardrobe correctness or ideal composition.

Executed offline image diagnostic: OpenCV normalized template correlation using the opening right-background patch (scene-specific, not a production classifier). All 36 crops were processed. Final horizontal shifts were -11, -16, and -245 pixels respectively on 512-pixel-wide crops. The fixture separation assertion (drift displacement > 10 times the maximum retained displacement) passed. This demonstrates substantially different scene motion despite matching aggregate failure metrics, but does not validate pose detection, establish a general camera threshold, or justify rejecting intentional camera moves.

Production detector identified: float MoveNet MultiPose Lightning, expected file size 19,049,169 bytes, 256-square letterbox, int32 NHWC input, six 56-value output slots, ONNX Runtime. Model download failed in the local execution environment; ONNX Runtime was also unavailable. Actual detector replay and any candidate comparison remain blocked. Contact sheet crops are resized/lossy and use a different sampling schedule from the original validator, so use full-resolution originals where available and mark crop replay accordingly.

No camera or acceptance-policy change has been made. Keep package 699 blocked. Next: run identical retained and drift crops through the production MoveNet model; capture all six slots and the staged Kotlin framing decisions; isolate whether missing candidates, padded bottom boxes, or overlap rules cause the failures. Add real close-up cases and do not approve a correction until the relevant real evidence and additional safety regressions pass.
