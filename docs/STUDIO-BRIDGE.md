# Studio bridge for H3 Studio AV

The bridge lives inside the existing `com.abrah.nightmare.h3studioav` app. Follow the branch's AV build workflow, including all seven staged patches. The bridge uses the installed H3 engine, reference processing, shot planner, soundtrack conditioning and MP4 export. It does not build an engine or change signing.

## Pairing and use

1. Open an H3 workflow and tap **Connect Studio devices** on both devices. Choose the same mode. No router or internet is needed. Compare the entire code on both screens and confirm on both. Only pair devices you control. Each can edit the canvas, request its referenced media and launch renders.
   - **Wi-Fi Direct** requires Wi-Fi enabled. Allow Nearby devices, and turn on Location if Android requires it for discovery. Tap the peer on one device and accept Android’s invitation on the other.
   - **Bluetooth** uses secure Classic Bluetooth. Pair in Android settings first. Tap Wait on one screen and tap its name on the other. Large media will take longer.
   - **USB-C cable** uses Android Open Accessory and a data-capable cable. Unlock both devices. Select the connected Android on the USB host, then approve the Android USB prompts on both ends. Switching the USB role can interrupt other USB transfers. USB debugging is unnecessary.
   - **USB networking or LAN** is an alternative when USB accessory mode is unavailable. Enable USB tethering on a device that supports it and listen on its USB network address. Enter that address on the other device. This requires compatible Ethernet support and local routing. Android tethering can also share cellular data.
2. Choose which canvas to use if the copies differ. Studio keeps a private JSON backup before replacing the open workflow. The shared project represents the current canvas. Starting a different workflow while sharing can publish it to the peer.
3. Edit either canvas. The workspace includes graph connections, positions, prompt and negative prompt, seeds, segment instructions, reference and audio identifiers and LoRA selections. Wait for a ready device and press Run. Install the matching models and LoRAs on at least one device. The bridge does not install weights.
4. Tap the bridge status on either screen for progress, thermal levels (Android status codes), preview, takeover, pause, resume, cancel and video export. Pause takes effect before the next graph node or H3 part. A native inference call already in flight can finish first. Save a result to a document location to obtain a local copy.
5. Disconnect after the job finishes to return to the normal standalone Run and batch controls. Forget peer removes the pin. Pair-specific private history and media remain on disk.

## Execution and recovery

The lower certificate fingerprint coordinates the pair. Either device can control the job; only an eligible device can run the entire graph. Every command compares a revision at the sole writer. Taking control changes the owner and revision without redispatching work. A durable receipt precedes inference. Repeated completion messages do not duplicate history.

The executor must have a supported H3 graph, model, engine, chipset, available memory, thermal headroom, battery and space. The scheduler compares local measurements for the H3 shape and estimated transfer time. Before measurements exist, CPU cores, accelerator support, memory and a conservative transfer estimate provide a heuristic. This does not split a denoising pass across devices.

The two devices share a bidirectional stream. Wi-Fi Direct uses the negotiated group owner address on TCP 41372. Bluetooth and USB carry the same encrypted protocol. Before sharing, Studio exchanges public key fingerprints, displays a comparison code and waits for confirmation. Every workspace request requires mutual TLS and pinned certificates. File requests use hashes and offsets. Input and output bytes stay on their source until requested, with SHA-256 validation before the receiver publishes a completed transfer. An interrupted export can resume by selecting Save again.

Keep both processes alive during testing. A connection outage never promotes a second coordinator. A running executor can finish independently, with completion reconciled when the link returns. The current app process owns the session. If Android kills it, reconnect explicitly. A receipt without a completion record is reported as interrupted and cannot trigger automatic re-execution. An IP address change may require reconnecting. The bridge has no mid-step native checkpoint, automatic model migration, general plugin execution or historical import of offline gallery items.

## Heterogeneous phone + tablet assistance (experimental)

A non-Snapdragon device can open the two H3 recipes as a controller before pairing. It is never considered eligible for full H3 inference. With an active paired job and adequate available RAM and thermal headroom, it can offer the following Android-side stages:

- Independent H3 references: the helper scales each reference and packs RGB pixels under the same grid-aligned spatial budget as the ABI112 local path. The sender checks the response dimensions, ordering and byte count. Requests are bounded to four references, 4 MiB compressed data and 8 megapixels decoded. The phone falls back to local preparation if the helper is unavailable or rejects the request.
- H.264 video encoding: a helper receives a hash-verified NMV1 frame file, uses Android's existing MediaCodec encoder path, and returns a verified silent MP4. The phone checks dimensions, frame count and timestamps, then retains the existing soundtrack and final assembly path. This does not claim hardware codec acceleration until the codec is measured on the tablet. Motion interpolation stays local.
- Intermediate previews: when the link and storage meet the bounds, an immutable snapshot of the accumulated frames is sent to the helper while the phone continues the next generation part. Only one preview is in flight; the next preview is skipped if the previous one is busy. Final generation cancels any remaining preview before encoding.
- Raw media transfer is capped at 512 MiB per stage; more than 64 MiB requires a measured link of at least 8 MiB/s, and Bluetooth is excluded. If the transfer or encoding fails, final encoding remains on the phone.

The bridge UI reports the actual SoC, the Android media helper role, and the current helper stage. The run log identifies successful remote operations. These are code-level capabilities, not benchmark results. Pairing, output integrity, memory and thermals must be tested on both physical devices. The H3 denoiser and video/audio VAE still execute through the original complete native generation call on the Snapdragon device. The older experimental Wan TI2V-only sample/decode split cannot be used as an H3 decoder; no H3 latent offload, Exynos NPU backend or shared-memory pooling is claimed.

## Experimental H3 VAE-only runtime (not shipped)

The isolated native build now stages `tools/h3_native_split.py` followed by `tools/h3_vae_only.py`. The latter exposes a dedicated opaque decoder handle instead of a general generation context. Its constructor supplies only the local VAE path, registers only VAE tensors, validates required weights, and rejects any initialized diffusion/conditioner parameters. The CLI uses a one-shot decoder process; its initial CPU build does not require Qualcomm hardware. A Vulkan build option exists but is not a verified tablet backend.

The local CLI (`tools/h3-vae-runtime`) accepts an H3VLAT01 file and emits an NMV1 frame file with exact frame count and dimensions. It checks latent geometry, file length and bounded output size before model initialization. The phone's audio path is unchanged. No user media, model files or APKs are uploaded by the experiment.

Acceptance gates before connecting this decoder to Studio:
1. Compile the isolated native split and standalone Android ARM64 CPU executable against the pinned source.
2. Confirm the standalone process actually initializes with only the exact H3 video VAE weights and reports its memory use; reject a wrong VAE file. Test Vulkan separately, only if supported.
3. Decode the same real latent on the phone and tablet. Compare frame count, RGB differences, temporal continuity, time, memory and heat. Keep all generated audio on the original path.
4. Integrate the validated stage with the authenticated bridge, using local model fingerprints, bounded streaming, cancellation and a tested local decode fallback from the same latent. Do not resample on routine peer failure.
5. Only after these pass, build a signed in-place Studio update. The experiment is excluded from the production patch series and package.

## ABI113 experimental end-to-end generation interface

The development validation checkout now applies `tools/h3_handoff_abi113.py` after the ABI112 patches, and the matching native build stages the H3 split, VAE-only runtime and same-latent rendezvous before compiling ABI113. Ordinary ABI112 packages are unchanged. The ABI bump prevents a core/engine mismatch from reading a new field beyond an older struct.

The app records the exact VAE file from the H3 launch (including the ordered donor directories). The signed APK must provide the verified ABI113 engine and decoder manifests, and the peer must advertise matching VAE and shared-source fingerprints. The authenticated loopback /video request then includes only an app-generated rendezvous basename, constrained to the private output directory. The native engine publishes a completed latent and retains the original tensor and audio while the bridge obtains and checks the remote NMV1 output. If the peer fails, times out or returns invalid data, the same invocation continues with its original local video VAE, without repeating sampling.

This path is experimental, with an initial CPU decoder. It does not claim an Exynos NPU or Vulkan acceleration, improved render time, shared RAM, or a successfully installed package. The decoder and sampling engine must still be packaged together with a matching shared-source manifest, then validated using real H3 weights on the two devices. The tablet must have sufficient available RAM, storage and thermal headroom; otherwise the existing local generation remains the default.

## Release-candidate acceptance gates

Do not publish an APK simply because an earlier native compile passed. The exact candidate must pass the staged ABI113 core and focused Android tests, the CPU and Vulkan cross-builds, the native frame-reader test, and the full Qualcomm engine compile. Stage the matching native binaries through the explicit native-input workflow, then dispatch packaging for that same source revision. Verify the application ID, version, embedded engine/decoder hashes and certificate fingerprint against the actual installed app. A newly generated runner debug key is not a substitute for the existing signing key.

For a physical smoke test, pair the existing H3 Studio workspace, install only the tablet VAE if needed, confirm matching model fingerprints and adequate free RAM. Start with a short real clip using existing reference images and soundtrack. Verify local calibration, tablet CPU/Vulkan execution, frame dimensions/count, soundtrack alignment, cancellation, disconnection fallback and subsequent segment recovery. Compare timings and peak memory; compilation alone proves neither quality equivalence nor performance on Exynos. Confirm no temporary stage files remain after acknowledgement. Completed user videos and workspace history are durable; intermediate encoder and decoder outputs are transient.

## Two-device acceptance checks

- Exercise each connection without a router. Test a mismatched pairing code, denial of USB and radio permissions, unplugging a cable and reconnecting.
- Run a character and pose workflow with separate reference images, two shot instructions and a picked soundtrack. Verify the duration, audio sync and final video on each device. Repeat with the other device initiating.
- Change both prompts offline, reconnect and verify that choosing a version is required. Try two simultaneous starts, then take over and cancel from the new owner.
- Break the connection during an input transfer, a multi-part render and result export. Verify resumed offsets and one completion. Restart the executor process and confirm an uncertain job does not restart.
- Compare phone and tablet controls in portrait and landscape, check thermal and low battery exclusions, and verify standalone rendering after disconnect. Compare the separately reported battery temperatures (°C), not just Android thermal status codes. An unavailable reading is not 0 °C. With a shared 40 °C or 45 °C job limit, verify the tablet pauses at the selected limit and resumes 5 °C below it without losing its RPC worker. Capture device logs and check that Android severe thermal status still prevents unsafe worker operation.
