# Director photo-driven appearance and object reconstruction

Use the tablet's existing Gallery picker. These features are editor-side;
phone rendering and the Bluetooth protocol are unchanged.

- Select an actor, then **Character photo**, and choose a clear photo of
  one person. The original photo remains the H3 identity reference.
  The local landmark detector fits a face to the existing facial rig
  and human parsing extracts visible fabric textures for top, lower
  garments and footwear. Explicit per-shot wardrobe edits still override
  the relevant slot. If face detection fails, use **Fit face**.
- Open **Props → Import Object** and choose one photograph or four
  photographs of the same isolated object. Four photographs should show
  front, left, right and back with the object upright, fully visible
  and a level camera. Assign directions in the thumbnail dialog.
  The four-view path segments each view, aligns their silhouette bounds,
  intersects the four silhouettes in a shared voxel volume, extracts a
  closed triangulated surface, projects textures from the actual views,
  and automatically places the resulting GLB on the floor. It does not
  require four depth-model runs. The editor stays responsive during the
  bounded mesh-build worker. Unsupported/misaligned silhouettes are
  rejected instead of silently falling back to a flat image.
  With one photograph, the tablet segments its silhouette (BiRefNet-lite when memory and disk permit, otherwise the existing lightweight U²-Net), estimates relative depth, generates
  a closed triangle mesh, embeds the texture in GLB and adds the GLB as
  an ordinary editable object. Rotate, move and scale it; for furniture,
  choose a seated/lying support surface on the reconstructed mesh.
  Single-photo reconstruction starts automatically after choosing the photograph.
  Use the always-visible Size slider, tap its numeric field, or pinch/twist
  the selected prop. The scale can reach 0.5% of the initial mesh size;
  current provisional dimensions are displayed in centimeters. Place on
  floor aligns the lowest geometry point to the studio floor. Existing
  flat photo props in saved projects remain editable, but new object photos
  are never imported as flat proxies. **Import GLB** still accepts existing
  3D model files.
- The first use downloads local model weights. Character/prop photos are
  never uploaded. If a model cannot be retrieved or a photo has no
  reliable mask/depth, the import reports failure rather than substituting
  a rectangular photo prop.

## Accuracy limits

Four-view reconstruction is a silhouette visual hull, not a calibrated
photogrammetric scan. Concave details not visible in any silhouette remain
inferred; photographs from arbitrary elevations or different poses are not
supported. Absolute physical scale needs manual adjustment.

Single-view reconstruction cannot observe the exact rear, hidden sides,
absolute dimensions, or interior. This is a depth-derived closed mesh with
estimated rear geometry; it is not full generative multi-view reconstruction.
For a complex or occluded chair, the inferred shape may need correction
or a true multi-view GLB. The body and garment cuts remain the existing
rigged templates; the textures and face landmarks personalize them without
rebuilding an exact body/clothing mesh or changing the rig. A full frontal
single-person photograph gives better results than a group or reference sheet.

## Runtime and model provenance

- Depth Anything V2 Small (Apache-2.0), ONNX Community revision
  709283e53fbd1183571e606f5cb37beae681336d, FP32, pinned SHA-256.
- BiRefNet-lite FP32 512² (Peng Zheng et al., MIT; Studio Ludens ONNX re-export, revision
  962e67969ec6acec9c19fab76acee4f5e22e990c, 191,877,254 bytes,
  SHA-256 1cb0fb360dadd15af77c639085d77a9df67db0c64315560c3de005f676345ac2).
  Automatically preferred for opaque object photos with at least 3.6 GB free memory,
  sufficient storage and no Android low-memory warning. First eligible import
  downloads about 192 MB; lower-memory or failed analysis falls back to U²-Net.
  A transparent source retains its alpha and skips both models. Model sessions
  remain sequential and local; BiRefNet uses a disabled CPU arena and its final
  sigmoid matte. No additional button or remote photo upload.
- U²-Net small (Apache-2.0), rembg upstream release ONNX, pinned SHA-256.
- SegFormer B2 Clothes, Xenova quantized ONNX, revision
  b8b2954822bb860d731403ef2c0ccfdda45ec7b1, pinned SHA-256.
- Google ML Kit bundled face landmarks 16.1.7 and ONNX Runtime Android
  1.29.0. All work runs locally; network I/O is limited to model download.
  The original Gallery permissions and existing Android signing are retained.

Verification: source-only CI compiles the native plugin and runs the Godot
4.4.1 regression including the real editor/mannequin, GLB roundtrip,
closed geometry, and preservation of skin weights. Physical tablet
inference timing and real-photo reconstruction quality still need verification.

