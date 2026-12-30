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
