# Open an existing Nightmare Mobile H3 workflow in Director
1. Pair and connect the devices using the normal Bluetooth controls.
2. On the phone, open the desired saved H3 workflow in Flows. Open the
   existing Director Bridge panel; tap Transmit.
3. On the tablet, tap Receive. The received workflow opens as a new
   editable project copy; the previous project stays saved separately.
4. The prompt, numbered shots or native Parts, camera/action/dialogue/sound
   text, music instructions and source generation graph are retained. Add
   the actors and props and capture the pose guides; the phone workflow
   does not contain skeletal joint transforms or 3D scene geometry.
5. Select an actor and tap Character Image to assign a transferred
   workflow photo, or choose Samsung Gallery. Workflow photos are also
   available when choosing a background, and an explicitly wired environment
   photo becomes the starting background automatically. A plain exported WorkflowIo JSON
   may also be opened using the tablet's existing Open action, but its
   phone-local image paths are not available without Bluetooth transfer.

The tablet receives bounded PNG reference copies (up to 1280 px per edge,
eight photos within a 12 MiB combined limit). Unreadable or oversized
photos are reported, not fabricated. The original phone workflow stays
unchanged, including model settings, node wiring and seed/LoRA parameters;
rendering still uses the current live H3 phone settings and Director's
explicit pose guides, not an unsolicited automatic render on import.
Original graph and transferred reference images round-trip through
editable backups. Supported: one H3 sampler wired to a core.prompt node.
No main branch change or new APK is required for source verification.


## Director to phone: validated scene packages

Transmit queues one immutable package per shot revision using the existing
authenticated bridge. Future shots are authored independently; a revision
already queued is not rebuilt from a later edit. The package contains the
original start/end/keyframe scene graph, stable actor order and references,
including alternate photo views, appearance and wardrobe edits, rig and prop
assets, attachments, camera and pose guidance. Its SHA-256 binds the exact
legacy render request and all media aliases. The phone keeps the verified
package in its private project/shot/revision ledger and reuses unchanged media
from the content-addressed cache.

Both media and package bytes resume through the existing bounded chunk
protocol. For new packages the phone validates the manifest and original
scene against the leased request, atomically retains the package, and receives
the tablet's matching package-hash acknowledgment before preparing H3.
Existing in-flight legacy requests still use their existing media-ready
protocol. No new UI controls, mechanical simulation or native H3 changes are
required. The existing 64-asset / 256 MiB transfer limits include the package
(one JSON asset, at most 8 MiB). Missing or oversized assets block dispatch
rather than silently losing scene data.


## Production H3 guidance

The validated shot resolves the current visible cast and object roster, manual
scene positions, camera framing/tracking, and exact remapped local-frame
poses. The signed production ABI114/115 adapter passes independent reference
RGB images before the timed guide RGB images using the existing reference
budget and native frame indices. Primary identity pictures retain their
original S-number binding; compatible photos of held/worn objects, backgrounds,
other visible objects and optional actor views use remaining picture slots.
A continuous shot retains its actual preceding ending frame or verified
ABI115 latent continuation. Its authored opening pose can additionally occupy
a spare independent slot.

H3 has four independent reference slots, including the composition fallback
if there are no identities. Extra photos that cannot fit remain verified in
the scene package and use the authored scene guides and text; the phone logs
the coverage and limitations, rather than silently claiming every imported
photo is an independently consumed native image. Reconstructed GLB geometry,
finger attachments, joint locks, wardrobe and camera changes are visual/text
guidance, not direct 3D geometry or mechanical constraints on the sampler.
Original reconstructed-object photographs (including the four-view set when
available) are retained for new imports alongside the GLB. No native engine changes or new phone controls.
