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

The lower certificate fingerprint coordinates the pair. Either device can control the job or run the entire graph. Every command compares a revision at the sole writer. Taking control changes the owner and revision without redispatching work. A durable receipt precedes inference. Repeated completion messages do not duplicate history.

The executor must have a supported H3 graph, model, engine, chipset, available memory, thermal headroom, battery and space. The scheduler compares local measurements for the H3 shape and estimated transfer time. Before measurements exist, CPU cores, accelerator support, memory and a conservative transfer estimate provide a heuristic. This does not split a denoising pass across devices.

The two devices share a bidirectional stream. Wi-Fi Direct uses the negotiated group owner address on TCP 41372. Bluetooth and USB carry the same encrypted protocol. Before sharing, Studio exchanges public key fingerprints, displays a comparison code and waits for confirmation. Every workspace request requires mutual TLS and pinned certificates. File requests use hashes and offsets. Input and output bytes stay on their source until requested, with SHA-256 validation before the receiver publishes a completed transfer. An interrupted export can resume by selecting Save again.

Keep both processes alive during testing. A connection outage never promotes a second coordinator. A running executor can finish independently, with completion reconciled when the link returns. The current app process owns the session. If Android kills it, reconnect explicitly. A receipt without a completion record is reported as interrupted and cannot trigger automatic re-execution. An IP address change may require reconnecting. The bridge has no mid-step native checkpoint, automatic model migration, general plugin execution or historical import of offline gallery items.

## Two-device acceptance checks

- Exercise each connection without a router. Test a mismatched pairing code, denial of USB and radio permissions, unplugging a cable and reconnecting.
- Run a character and pose workflow with separate reference images, two shot instructions and a picked soundtrack. Verify the duration, audio sync and final video on each device. Repeat with the other device initiating.
- Change both prompts offline, reconnect and verify that choosing a version is required. Try two simultaneous starts, then take over and cancel from the new owner.
- Break the connection during an input transfer, a multi-part render and result export. Verify resumed offsets and one completion. Restart the executor process and confirm an uncertain job does not restart.
- Compare phone and tablet controls in portrait and landscape, check thermal and low battery exclusions, and verify standalone rendering after disconnect.
