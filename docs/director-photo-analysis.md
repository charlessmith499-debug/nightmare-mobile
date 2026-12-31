# Director photo-driven appearance and object reconstruction

Use the tablet's existing Gallery picker. These features are editor-side;
phone rendering and the Bluetooth protocol are unchanged.

- Select an actor, then **Character photo**, and select four photographs of
  the same person: **front / full body, left side, right side and back**.
  Use the same clothes, hairstyle, level camera, neutral A-pose (arms
  diagonally out and feet slightly apart), and include the head and feet
  in every view. Optionally select a fifth close-up of the face. Assign
  each view in the thumbnail dialog, then tap **Build character**. The
  tablet segments the person in all four pictures and intersects their
  silhouettes into a bounded 112-cell-axis 3D visual hull. Actual color
  from the four angles supplies the surface texture. Independent face
  landmarks register the close-up; relative inverse-depth can add bounded
  facial relief. The reconstructed surface replaces the mannequin's
  visible meshes, including its hair and clothing geometry. It transfers
  normalized skin weights and five face-expression channels from the
  selected neutral actor rig, retaining the existing named joints,
  poses, and locks. Pose the character with the normal touchscreen tools.
  The assigned front photo remains the original H3 identity reference.
  The rigged GLB is verified before installation, saved with the project,
  included in editable backup ZIPs, and reused in every editable shot.
  A new scan invalidates superseded pose guides. No mesh download is added
  to the phone's native H3 render path.
  With fewer than four views, the app retains the older reference/
  texture preview; it explicitly does not call it a reconstructed
  character. An incompatible A-pose, cropped or unaligned photographs
  produces a rejection instead of a misleading complete scan.
  Existing explicit wardrobe overrides use the original pose-specific
  garment system; clearing the override restores the scanned outfit.
  The scanned closed face supports facial expressions but does not
  reconstruct internal mouth/tongue geometry.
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
or a calibrated scan. In the four-view character path, body, hair and
clothing *outer geometry* is photo-derived, but invisible concavities are
not observed. The existing rig supplies weights/rest transforms, so extreme
proportions or incompatible poses are rejected; scale is normalized to the
selected rig and can be adjusted in the editor. The one-photo preview still
uses the existing rigged templates. Neither path guarantees photorealistic
identity or exact duplication of a real person.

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

