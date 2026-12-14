# H3 Studio AV development checklist

Branch `h3-studio-av` • Android package `com.abrah.nightmare.h3studioav` • staged ABI 113

- [x] Recovered 279a167 and replayed the ordered engine patches from local-dream 18be9aa6, stable-diffusion.cpp 35a3d48b and GGML f8758628. Staged the matching Android core.
- [x] Confirmed the staged ready-time RAM check, lower-of-two budget and completed receipt path into StudioJournal. Added tests for persisted history, duplicate completion, responder interruption, pending calls and fresh connections.
- [x] Verified both checks for 536c40f (49278491540 and 49278491571). 49277814006 was cancelled.
- [ ] Finish Android and native validation for 279a167 and the updated branch.
- [ ] Measure native execution and use compatible completed runs to bound future sequential splits.
- [x] Yield the first empty read after each upload and bound idle polling. Measure effective payload rates and mean write call latency. Device throughput and cancellation latency still need physical measurement.
- [ ] Check peak RAM and reloading on each device, including conditioning, diffusion, VAE and encoding.
- [ ] Probe actual SM-X528U hardware and compare supported GGML Vulkan operations with CPU.
- [ ] Verify shared thermal policy, ordinary cooling recovery, low-memory and severe thermal stops.
- [ ] Compare phone alone, media assistance, distributed diffusion and supported accelerated inference on the same tango workflow. Match all inputs, settings, starting temperatures and thermal limits. Record phase times, cooling, per-device peaks, native work, bridge traffic and wait time, identity, framing, movement and audio sync.
- [ ] Verify installed signing identities and versions before any future packaging. No routine APK.
