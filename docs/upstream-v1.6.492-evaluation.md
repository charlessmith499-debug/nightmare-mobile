# Nightmare Mobile 1.6.492 upstream integration review

Baseline: Director development commit 7868020a8cdcc6d78ee9dede09d98df788d9de74.
Official upstream release: AbrahamPaulJ/nightmare-mobile 7738d2ed6743243a353a6aa96f08a3041ebd8518 (v1.6.492).
The production phone is reconstructed by tools/director-h3-studio/compose.py from the pinned signed Studio source; editing the older standalone fork does not necessarily change the next phone package.

## Decisions

- **Adopt:** progress-based wake-lock extension inside a long video request, bounded to one renewal per minute and distinct real progress; preserve existing shot-boundary renewals and one-hour timeout for a hung render. Based on upstream df49494a46b4ee591858ea1320aa585b4a9344d3.
- **Adopt:** native pause cleanup retries on lost acknowledgements, including cancellation while the pause command was in flight; join the safety watcher before releasing, bound attempts, and preserve configured charge, low battery, manual, bridge and thermal holds while a render remains active. Production already retries rejected releases during normal polling. Based on upstream 453923be1e5cf84bed37240f64480de8ab5f25e5.
- **Adopt conditionally:** BiRefNet-lite for tablet object segmentation (upstream 4c9cf517069353e6634c305ef3cb6eead185edb2). Use the exact same pinned CPU export and verified SHA-256 with no new controls. It improves the subject mask, not unseen 3D geometry; existing silhouette/depth-to-mesh pipeline and lower-memory fallback remain. Real-photo CPU inference is added to tablet CI. Physical tablet timing and quality are not established.
- **Already covered:** Studio package700's RenderCheckpoint and RunResume preserve committed H3 parts, including the rolled seed; Director's durable shot lease and output archive separately preserve shot revisions. Do not replace them with upstream's older/general Wan recovery logic.
- **Keep current adapter:** official H3 Reference v1.0 SHA-256 b4da466e43588004097dfbcde245ccc439c34a26bc997cb76a0b53a1d549ea0d is already recognized by the production H3Ref2vTurbo code. Studio explicitly uses the 818,925,468-byte v1.0 Fusion Lite adapter with its own 12/3 video/audio shifts and rejects stacked turbo adapters. Upstream's 1,956,193,000-byte v1.0 adapter requires video shift 6. A replacement is not a safe drop-in or a demonstrated improvement to Fusion Lite. Preserve the signed model recipe.
- **Defer:** the new ordinary H3 turbo DiT is tied to a different model scheduler, update installer and native fused-block patches; the reported fast path explicitly excludes v81 (SM8850), H3 Reference, and old weights. Do not enable NM_H3_FUSED or replace the current model on the assumption that S25 measurements transfer to the target phone. Check model-specific terms before any model download.
- **Defer native audio/video latent continuation and experimental ABI114 engine:** upstream 6d4c9161dd63eb705e72c773e7803827a8881d29 introduces a separate continuation ABI and app contract, spanning the DitEngine struct, endpoint, engine patches and part overlap/audio assembly. Director needs its independently pinned ABI114 guide/identity/media contract and exact shot durations. Upstream ABI numbers alone do not establish binary compatibility. A port needs a new verified paired engine/backend with continuation and guides consumed together, preserved hard cuts, A/V overlap length handling and a physical benchmark, not a replacement ZIP or a new flag against the old engine.

## Verification

The scoped production wake-lock and battery transformations are exercised against the exact historical source anchors. Source-only phone integration CI compiles the real composed H3 Studio and runs the added H3UpstreamReliabilityTest alongside existing H3 tests. Tablet CI compiles the changed plugin and exercises the real pinned models including BiRefNet. Neither packaging workflow is triggered by these changes. A source commit alone is not a successful CI result or a device performance measurement.

## Attribution and model terms

Adaptations of the named upstream Nightmare Mobile changes by AbrahamPaulJ are made for the existing noncommercial fork under the upstream [CC BY-NC 4.0 license](https://github.com/AbrahamPaulJ/nightmare-mobile/blob/v1.6.492/LICENSE), with implementation changes described above.
BiRefNet-lite by Peng Zheng et al., Studio Ludens' MIT-licensed ONNX export: https://huggingface.co/studioludens/birefnet-lite-512/tree/962e67969ec6acec9c19fab76acee4f5e22e990c.
Model-file SHA-256 cross-check: https://huggingface.co/Q-P1NG/birefnet-lite-512 and https://huggingface.co/vlad-grig/birefnet-lite-512/commit/629890560fcdd2a99a3bd9303a2aef775c54e186.
No H3 model or native binary is replaced; existing third-party model licenses and app signing remain unchanged.
