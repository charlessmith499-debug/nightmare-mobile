# H3 Studio AV development checklist

Branch `h3-studio-av` • Android package `com.abrah.nightmare.h3studioav` • staged ABI 113

- [x] Recovered 279a167 and replayed the ordered engine patches from local-dream 18be9aa6, stable-diffusion.cpp 35a3d48b and GGML f8758628. Staged the matching Android core.
- [x] Confirmed the staged ready-time RAM check, lower-of-two budget and completed receipt path into StudioJournal. Added tests for persisted history, duplicate completion, responder interruption, pending calls and fresh connections.
- [x] Verified both checks for 536c40f (49278491540 and 49278491571). 49277814006 was cancelled.
- [x] Diagnosed 279a167 Android run 49279195161. Gradle failed to resolve Roborazzi before testing. Verified the pinned POM, Gradle module and JAR match the Google-hosted Central mirror byte for byte. Scoped that mirror to Roborazzi.
- [x] Confirmed the [279a167 native run](https://github.com/charlessmith499-debug/nightmare-mobile/actions/runs/49279195267) passed.
- [x] Verified source `fe0212ef01b497d3d6c43ba4ea35af85bb44f894` on December 14, 2026. [Android validation](https://github.com/charlessmith499-debug/nightmare-mobile/actions/runs/49283059898) passed the focused tests and staged core compilation. [Native validation](https://github.com/charlessmith499-debug/nightmare-mobile/actions/runs/49283060014) passed ARM64 CPU and Vulkan VAE builds, CPU RPC, the ABI 113 engine, hash checks, worker manifest integration and rejection of missing and corrupt workers. Packaging was skipped.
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

## Host transfer comparison

A temporary Linux harness used the staged Kotlin RPC client, authenticated Duplex frames on loopback and the host CPU worker over private Unix sockets. Two addition graphs changed the input between executions. Each trial sent 4 MiB and returned 2 MiB of tensor data. Every output element matched. Two trials per policy are a transport sanity check only.

| Poll policy | Trial elapsed time | Empty polls | Empty call time |
| --- | --- | --- | --- |
| Adaptive | 212 ms | 37 | 0.16 s |
| Fixed 100 ms | 3260 ms | 27 | 3.13 s |
| Fixed 100 ms | 4133 ms | 30 | 3.84 s |
| Adaptive | 127 ms | 42 | 0.10 s |

The shorter waits increased empty calls in this upload-heavy test. Check latency, poll count and battery cost on each physical transport. No H3 model, Android radios or phone HTP participated in these measurements.

## Host verification and device gates

- [x] Decoded helper references one source bitmap at a time using the original role order, dimensions and RGB packing. No physical peak RAM measurement yet.
- [x] Added Android-reported CPU extensions, SoC, RAM and Vulkan version to the bridge panel. These are capability reports. The existing Vulkan VAE smoke test and measured policy do not qualify Vulkan for diffusion RPC.
- [x] Propagated one executor policy to authenticated helper requests. Tested both hysteresis pairs, stale jobs, policy changes and missing readings. VAE waits at graph boundaries. The reference and MediaCodec paths can decline or stop assistance when hot, allowing the existing local fallback. Existing transfer and VAE deadlines still apply.
- [x] Ran the host CPU RPC test with two changed graph inputs and a cooling marker. Verified both output tensors, separate compute and cooling counters, and termination during cooling. This uses the private Unix socket on Linux, without Android radios or H3 weights.

For a focused host check, stage the pinned native sources exactly as in the latent split workflow. Set SDCPP to the staged stable-diffusion.cpp directory and BUILD to a temporary host build directory. Use CMake 4.1.2 and Ninja.

```sh
cmake -S tools/h3-vae-runtime -B "$BUILD" -G Ninja -DSDCPP_DIR="$SDCPP" -DSTUDIO_H3_RPC=ON -DSTUDIO_H3_VULKAN=OFF
cmake --build "$BUILD" --target studio_h3_rpc test_studio_rpc -j2
python3 tools/h3-vae-runtime/test_rpc_cooling.py "$BUILD"
```

## Bounded native transfers and comparable jobs

- [x] Limited Studio Unix RPC tensor uploads and downloads to 2 MiB of payload per native message. At most two asynchronous tensor packets can wait in the dispatcher queue. This excludes the in-flight packet, producer scratch space and the actual tensor storage. The CPU worker has no disk cache, so the client skips the redundant whole-tensor cache probe. TCP and graph messages keep their own code paths. Paired native RPC now requires protocol 7.0.2 within ABI 113.
- [x] Verified synchronous, asynchronous, nonzero-offset, tail and untouched-byte behavior using the exact pinned host GGML build. After building the host targets above, run `python3 tools/h3-vae-runtime/test_rpc_transfer.py "$BUILD"`.
- [x] Added explicit job modes, recorded in the coordinator's job transaction and retained across takeover. Automatic remains the default. Control and workspace sync remain available on both devices.
- [x] Added per-job native RSS, minimum reported available RAM and start/peak battery measurements. The coordinator discards observations for unrelated jobs. A restart during a job can leave samples unavailable.
- [ ] Verify the following controlled trials on the actual devices with matching builds. Use the same saved workflow, non-random seed, model files, LoRAs, independent character and pose references, soundtrack, sampling, route, temperatures and cooling settings. Review the finished clip for identity, detail, framing, movement and audio synchronization.

In the connected bridge panel, set **Compute for your next run** on the device that will press Start. The initiating device can be either peer. The explicit tests request a fresh H3 context. The elapsed figure spans launch preparation through generation, before archiving the results.

| Test | Requested assistance | Evidence to check in history |
| --- | --- | --- |
| A · Executor only | No helper compute | Check the elected H3 executor and native RSS |
| B · Media help | Reference preparation or encoding | Look for actual helper reference or encode results |
| C · Split diffusion | CPU RPC only, without remote VAE or media | Require split confirmation, both assigned timings and successful worker graphs |

The Android RAM floor is sampled system availability. Native peak RSS is the Linux process high-water mark in the executor through video generation and in the worker through its last successful graph. Neither figure includes all graphics, DSP or UI allocations. Tests with missing worker proof remain unconfirmed. Automatic may decline a split if the faster of two recent confirmed C trials took over 15% longer than the slower of two comparable A trials. The comparison checks the executor, workflow and transport scope, thermal and memory observations, recency and interruptions. An explicit C run can retest that choice.

### Linux host transfer measurements

Each trial moved a synthetic 32 MiB plus 113 byte tensor over a private Unix socket, verified the bytes and computed two small GGML graphs. The test used the same host and client logic before and after the transfer change. These are individual process peak RSS measurements from wait4, in KiB.

| Process | Before, three trials | Bounded, three trials |
| --- | --- | --- |
| Client | 67620, 67440, 67520 | 43012, 44964, 45092 |
| Worker | 68432, 68240, 68368 | 37960, 37872, 37992 |

This small host test isolates temporary transfer allocations. Android H3 memory and speed measurements remain open.

### Trial integrity

- [x] Bypass cached H3 node results during explicit A, B and C tests. Retain upstream inputs and normal caching in Automatic. A and C skip PNG preparation for remote reference assistance. B records remote references only after decoding succeeds.
- [x] Require a measured generation interval and a native executor peak before including A or C in an automatic comparison. History separates generation, encoding with audio, and executor cooling. Cooling can overlap generation. Encoding excludes subsequent film joins. The executor and helper each keep their own thermal state.
- [x] Use the Linux process address space high-water mark from `/proc/self/status` (VmHWM). A worker launched from a large process can inherit its launcher's peak in `getrusage`. The regression test reproduced a 71,808 KiB reading for a tiny worker and passed after switching to VmHWM. A missing reading remains unknown.
- [x] Ran the new native chunk path with the authenticated Kotlin loopback harness and a 128 MiB JVM heap. Both final trials verified 64 MiB in each direction plus two CPU graphs. The worker recorded 38,180 and 38,224 KiB. Elapsed times varied. This test establishes correctness on the host only.

## Read-only installation and hardware checks

- [x] Checked the three available archived Studio APKs with Build Tools 35.0.0. Builds 679, 680 and 681 have three distinct certificates. None matches the permanent signer. This is archive evidence only.
- [ ] Check both installed base APKs on the connected devices. If a signer differs, stop packaging and preserve all data. A higher version alone cannot resolve that conflict.

Use a trusted development host with Android SDK platform tools, Build Tools 35.0.0 and authorized devices. The tool reads hardware reports, copies each installed Studio base APK to a temporary directory for signature and package verification, and cleans up after each check. It does not request project files, sign or install anything. The reported Vulkan feature version is insufficient to enable inference.

```sh
python3 tools/test_h3_device_preflight.py
python3 tools/h3_device_preflight.py --device "$PHONE_SERIAL" --device "$TABLET_SERIAL"
```

The archive-only alternative `--archive /path/to/existing.apk` cannot establish which binary is installed. Use a version code higher than both verified installations for a future update. The existing candidate workflow names version 685, so recheck it before any packaging request.

### Multi-workflow split calibration

- [x] Store up to 16 independent, exact-scope split profiles instead of overwriting a single profile when changing workflows, peer, route or thermal policy. Ignore profiles older than seven days; retain a fresh matching legacy profile. Each native layout fingerprint remains enforced. Added regression coverage; pending CI and physical validation.

## Priority zero: low-memory tablet admission

- [x] Both validations passed at 63fe879 (49292684503, 49292684453). Prior 3 GiB admission and fixed 2 GiB native workspace reservation excluded a tablet with roughly 2 GiB available. Replace with 1792 MiB prelaunch and 1536 MiB postlaunch admission, 512 MiB Android reserve, at most 2048 MiB native allocator cap, rounded down. Reserve max(512 MiB, one third of native cap) inside the native cap for workspace; bound logical weight assignment and retain per-cut allocation checks. Added boundary and whole-cut tests. Actual low-memory H3 cuts, peak memory and performance remain unverified.
- [ ] Before packaging, validate the new gates, inspect measured cut sizes and prove useful remote compute at a roughly 2 GiB starting budget. If no cut fits, reduce cut workspace/weight residency or partition more finely; do not blindly shrink the Android safety reserve. VAE remains a separate path with its own memory constraints. No claim of 2 GiB overall process RSS or physical acceleration until measured.

- [x] Inspected the pinned upstream `layer_split_partition.cpp` at 35a3d48b: it separately deducted 2 GiB from the device's reported free memory. Override that deduction only for the explicitly streamed Studio RPC peer (512 MiB Android reserve); calculate workspace against the lesser of live capacity and native limit. Keep the upstream policy for all other backends. Test falling live capacity and zero-fit cases. This removes a second admission blocker, not a physical-device validation.

- [x] Pinned GGML CPU backend (f8758628) reports total memory as free on non-Windows platforms. The app-owned private worker now reports Linux MemAvailable, with a fresh Android ActivityManager fallback when procfs is unreadable. It rejects new buffer requests that would cross the 512 MiB safety floor. Non-Studio RPC behavior unchanged. Added parser and boundary tests. No physical device measurement yet.

- [x] Enforce a worker-owned cumulative GGML buffer ceiling. Before worker readiness the cap is zero; after readiness, publish the lower fresh admission sample minus Android reserve, rounded down and capped at 2 GiB. Track actual allocation sizes and release accounting on free. Deny requests beyond the remaining allowance even if individual allocations fit system RAM. This covers server-managed buffers, not all process allocations; physical RSS and graph workspace verification remain required. Host boundary tests added.

- [x] Added an automated host integration test using the exact staged GGML CPU worker, with an 8 MiB managed-buffer cap: reject combined 9 MiB, free/reallocate, and verify two correct changed-input graphs afterward. Include it, cooling and bounded transfer checks in native validation before Android cross-compilation. Corrected two escaped patch anchors. Pending CI; this synthetic test is not an H3 graph or physical tablet benchmark.

## Experimental low-memory graph cuts (separate branch)

- Original H3 marks one graph cut per complete transformer block. The isolated experiment adds a uniquely named attention residual and AdaLN modulation pair as one intermediate boundary for Studio RPC launches only. The ordinary block output remains unchanged. This permits smaller attention and feed-forward cuts without changing math, resolution, references or quantization. Exact anchors checked against pinned upstream 35a3d48b. No staged compile, numerical equivalence, memory or performance proof yet. Validate full graph ordering, retained cache lifetime, parameter residency and local-vs-split output before integrating into the main development branch or creating a package.

- Experimental branch: preserve actual peer ActivityManager sample count, starting/minimum/maximum available RAM and worker buffer cap; capture the last bounded native allocation-refusal line before deleting the temporary worker log. Include this summary in the job's existing RPC completion diagnostic. Measurements are system available RAM, not process RSS. Pending staged Android validation after integration.

- Experimental: if the normal contiguous remote suffix cannot fit the bounded weight allowance, try one smaller interior weight-bearing graph cut, only with fresh parameter placement. Keep both end cuts local and reconstruct the same assignment on subsequent graphs; distinguish the timing fingerprint from the suffix policy. All existing per-cut workspace and worker allocation checks remain. Added selection tests; actual H3 cut memory and numerical/performance impact remain unverified. This avoids rejecting a worker just because the final cut is large; it is not a claim of parallel execution or faster inference.

- The host run 49298947762 reached native compilation but failed because the isolated test translation unit lacked `model/common/ggml_block.hpp`. Include the required model definitions explicitly. Build the graph in a no-allocation context and measure the plan before allocating the test's CPU tensors; use the CPU backend to execute the full graph or each cut. This makes the reported largest-workspace value a meaningful planner estimate rather than a measurement of already allocated nodes. Updated test still awaits CI.

- Experimental guard: for explicit streamed Studio RPC execution, reject an invalid marked graph-cut plan or unavailable segmented execution before the runner attempts a monolithic workspace. Preserve normal upstream behavior for unmarked auxiliary graphs and non-Studio launches. This prevents a silent return to a full-graph memory requirement; it does not repair an invalid plan or establish the experimental split's correctness. Native validation required after integration. Existing host comparison run preserved (skip CI for this guard-only commit).

- Experimental capacity guard: the private RPC worker uses zero available bytes to report exhausted or unavailable memory. Treat that result as zero capacity at initial partition selection, not the upstream unlimited-capacity default. Include live capacity, native cap and weight allowance in the no-fitting-cut error. Existing worker allocation checks and system reserve are unchanged. Preserve ongoing host comparison (skip CI); full staged validation still required.

- Experimental per-cut placement: carry the explicit backend of every selected segment from the partitioner into the streamed runner. Shared operations can appear in multiple segments; the previous whole-graph last-writer-wins mapping could incorrectly pin an earlier local cut to the peer. Restore the active cut's node placements before measuring or executing it, and use that segment's selected backend for timing classification. Parameter placements and scheduler support checks remain authoritative. Fail on missing/mismatched segment placement. No physical memory or throughput claim until integrated validation. Preserve current transformer host run (skip CI for this unrelated guard).

- Host run 49300064136 compiled and linked the corrected tiny H3 transformer comparison successfully; its executable was placed in `build/bin/`, but the workflow invoked `build/test_h3_attention_cuts`, so no numerical test ran. Register the executable as a CTest target to avoid depending on the output directory. Run the expanded bounded suffix/interior-cut unit assertions before fetching the upstream engine. The next workflow will test execution, not merely compilation; no numerical equivalence or memory savings claimed yet.

- Run the full existing Android and native staged-validation workflows directly on the isolated low-memory-cut branch. Separate native concurrency by ref and explicitly prevent package-input retention or permanent-candidate APK assembly on the experimental branch. Host comparison uses CTest with a simple unquoted filter and fails if no tests match. No integration into main until actual numerical comparison and staged validations pass. No APK requested.
