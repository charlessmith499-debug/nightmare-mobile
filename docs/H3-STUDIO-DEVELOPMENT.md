# H3 Studio AV development checklist

Branch `h3-studio-av` • Android package `com.abrah.nightmare.h3studioav` • staged ABI 113

- [x] Recovered 279a167 and replayed the ordered engine patches from local-dream 18be9aa6, stable-diffusion.cpp 35a3d48b and GGML f8758628. Staged the matching Android core.
- [x] Confirmed the staged ready-time RAM check, lower-of-two budget and completed receipt path into StudioJournal. Added tests for persisted history, duplicate completion, responder interruption, pending calls and fresh connections.
- [x] Verified both checks for 536c40f (49278491540 and 49278491571). 49277814006 was cancelled.
- [x] Diagnosed 279a167 Android run 49279195161. Gradle failed to resolve Roborazzi before testing. Verified the pinned POM, Gradle module and JAR match the Google-hosted Central mirror byte for byte. Scoped that mirror to Roborazzi.
- [ ] Finish native validation for 279a167 and both checks on the updated branch.
- [x] Instrumented successful GGML worker graphs separately from scheduler and transfer time. Added bounded next-render selection and host regression tests. Physical timing is pending.
- [x] Yield the first empty read after each upload and bound idle polling. Measure effective payload rates and mean write call latency. Device throughput and cancellation latency still need physical measurement.
- [ ] Check peak RAM and reloading on each device, including conditioning, diffusion, VAE and encoding.
- [ ] Probe actual SM-X528U hardware and compare supported GGML Vulkan operations with CPU.
- [ ] Verify shared thermal policy, ordinary cooling recovery, low-memory and severe thermal stops.
- [ ] Compare phone alone, media assistance, distributed diffusion and supported accelerated inference on the same tango workflow. Match all inputs, settings, starting temperatures and thermal limits. Record phase times, cooling, per-device peaks, native work, bridge traffic and wait time, identity, framing, movement and audio sync.
- [ ] Verify installed signing identities and versions before any future packaging. No routine APK.

## Reading the split measurements

The worker reports successful GGML graphs, compute time and time waiting at its cooling marker. Missing confirmation cannot train the planner. Phone-side execution includes scheduling, synchronization, possible fallback and transfers. The input and capture timers cover explicit copies only. Payload rates include queueing and handling. These intervals overlap and must not be added to wall time.

A fresh engine reads one local matching profile. Its key includes engine contract, peer, route, thermal options and shared workflow. A per-cut byte fingerprint guards the native layout. After two or more matching passes in a completed render, per-byte wall times estimate the sequential cost of moving the adjacent cut. The planner requires a 15% rate difference and over 0.5% estimated total savings. The current remote memory cap always wins. The profile never changes an existing placement. It is a conservative heuristic for split jobs and retains at least one remote weight-bearing cut. No concurrent diffusion or hardware speedup has been established.
