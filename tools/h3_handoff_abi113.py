#!/usr/bin/env python3
"""Apply only in isolated validation checkouts, after all ABI112 patches.
Bump the plugin and core together, so older binaries cannot misread the new
parameter. No production ABI112 packages are modified.
Usage: h3_handoff_abi113.py engine <local-dream/app/src/main/cpp>
       h3_handoff_abi113.py app <nightmare-mobile root>
"""
from pathlib import Path
import sys
mode, directory = sys.argv[1:]
root=Path(directory)
pending={}
def edit(file, old, new):
    p=root/file
    text=pending.get(p,p.read_text())
    if text.count(old)!=1:
        raise RuntimeError(f"{file}: expected one anchor, found {text.count(old)}")
    pending[p]=text.replace(old,new)

def abi_header(file):
    edit(file,"#define DIT_ENGINE_ABI_VERSION 112","#define DIT_ENGINE_ABI_VERSION 113")
    edit(file,"  uint32_t reference_audio_rate;\n} dit_video_params;",
         """  uint32_t reference_audio_rate;
  // Experimental ABI 113: app-owned private rendezvous directory or NULL.
  const char *studio_handoff_dir;
} dit_video_params;""")

if mode=="engine":
    abi_header("include/DitEngine.h")
    # A forked JVM can inflate ru_maxrss even after exec. The kernel's VmHWM
    # tracks the current address space. Omit an unreadable measurement.
    peak_reader = """
#include <cstdio>
static long long studio_peak_kib() {
    auto input=std::fopen("/proc/self/status","r");
    if (!input) return 0;
    char line[256];
    long long peak=0;
    while (std::fgets(line,sizeof(line),input)) {
        if (std::sscanf(line,"VmHWM: %lld kB",&peak)==1) break;
    }
    std::fclose(input);
    return peak>0 ? peak : 0;
}
"""
    edit("dit/DitEngine.cpp", "#include <cstdlib>",
         "#include <cstdlib>\n"+peak_reader)
    edit("dit/DitEngine.cpp",
         "  const bool ok = generate_video(ctx->sd, &gen, &frames, &frame_count, &audio);",
         """  const bool ok = params->studio_handoff_dir && params->studio_handoff_dir[0]
      ? studio_h3_generate_with_handoff(ctx->sd, &gen, params->studio_handoff_dir,
                                       &frames, &frame_count, &audio)
      : generate_video(ctx->sd, &gen, &frames, &frame_count, &audio);
  // Only open the job owner's existing
  // scratch file. A reused backend must never recreate a finished job file.
  const char* peak_path=std::getenv("NM_STUDIO_H3_PEAK");
  const auto peak=peak_path && *peak_path ? studio_peak_kib() : 0;
  if (peak>0) {
    if (auto f=std::fopen(peak_path,"r+")) {
      if (std::fseek(f,0,SEEK_END)==0 && std::ftell(f)<8192)
        std::fprintf(f,"%lld\\n",peak);
      std::fclose(f);
    }
  }""")
    # Only the app-owned RPC worker sets this environment variable. Pause
    # before a compute graph, not by suspending an active CPU instruction.
    rpc="3rdparty/stable-diffusion.cpp/ggml/src/ggml-rpc/ggml-rpc.cpp"
    rpc_memory=root/rpc
    pending[rpc_memory.parent/"studio_rpc_memory.hpp"]=(Path(__file__).parent/"h3-vae-runtime/studio_rpc_memory.hpp").read_text()
    edit(rpc,"#include <thread>","#include <thread>\n#include <chrono>\n#include <cstdlib>\n#include <fstream>\n#include <ctime>\n#include <sys/stat.h>\n#include \"studio_rpc_memory.hpp\"\n"+peak_reader)
    # The pinned GGML CPU backend reports total physical RAM as free on
    # non-Windows hosts. Only the app-owned Studio worker uses live readings.
    edit(rpc,"namespace fs = std::filesystem;",
         """static size_t studio_rpc_available(const char* marker) {
    std::ifstream mem("/proc/meminfo");
    const auto live=studio_h3::available_from_meminfo(mem);
    if (live) return live;
    // Android's ActivityManager sample is a fallback if procfs is restricted.
    // Never use a stale value or substitute the device's total memory.
    const std::string path=std::string(marker)+".memory";
    struct stat st{};
    const auto now=std::time(nullptr);
    if (now<0 || stat(path.c_str(),&st)!=0 || st.st_mtime>now || now-st.st_mtime>5 ||
        st.st_size<1 || st.st_size>24) return 0;
    std::ifstream sample(path);
    size_t bytes=0; char extra;
    if (!(sample>>bytes) || sample>>extra) return 0;
    return bytes;
}
namespace fs = std::filesystem;""")
    edit(rpc,"    std::unordered_set<ggml_backend_buffer_t> buffers;",
         """    std::unordered_set<ggml_backend_buffer_t> buffers;
    // All allocation/free requests are dispatched serially by this server.
    size_t studio_resident_bytes=0;""")
    edit(rpc,
         """    ggml_backend_buffer_type_t buft = ggml_backend_get_default_buffer_type(backends[dev_id]);
    ggml_backend_buffer_t buffer = ggml_backend_buft_alloc_buffer(buft, request.size);
    response.remote_ptr = 0;
    response.remote_size = 0;""",
         """    response.remote_ptr = 0;
    response.remote_size = 0;
    const char* marker=std::getenv("NM_STUDIO_RPC_COOLING_FILE");
    size_t cap=std::numeric_limits<size_t>::max();
    const char* cap_path=std::getenv("NM_STUDIO_RPC_BUFFER_CAP_FILE");
    if (cap_path && *cap_path) {
        std::ifstream input(cap_path);
        char extra;
        if (!(input>>cap) || input>>extra || cap>2048ull*1024*1024 || cap==0) cap=0;
    }
    if (!studio_h3::fits_buffer_budget(request.size,studio_resident_bytes,cap)) {
        std::fprintf(stderr,"Studio RPC buffer ceiling reached: request %llu, resident %llu, cap %llu bytes\\n",
            (unsigned long long)request.size,(unsigned long long)studio_resident_bytes,(unsigned long long)cap);
        return true;
    }
    if (marker && *marker) {
        const auto available=studio_rpc_available(marker);
        if (!studio_h3::fits_live_allocation(request.size,available)) {
            std::fprintf(stderr,"Studio RPC allocation refused: requested %llu bytes, available %llu bytes\\n",
                (unsigned long long)request.size,(unsigned long long)available);
            return true;
        }
    }
    ggml_backend_buffer_type_t buft = ggml_backend_get_default_buffer_type(backends[dev_id]);
    ggml_backend_buffer_t buffer = ggml_backend_buft_alloc_buffer(buft, request.size);""")
    edit(rpc,"    if (buffer != nullptr) {\n        response.remote_ptr = reinterpret_cast<uint64_t>(buffer);",
         """    if (buffer != nullptr && !studio_h3::fits_buffer_budget(buffer->size,studio_resident_bytes,cap)) {
        ggml_backend_buffer_free(buffer);
        return true;
    }
    if (buffer != nullptr) {
        studio_resident_bytes+=buffer->size;
        response.remote_ptr = reinterpret_cast<uint64_t>(buffer);""")
    edit(rpc,"    ggml_backend_buffer_free(buffer);\n    buffers.erase(buffer);",
         """    GGML_ASSERT(studio_resident_bytes>=buffer->size);
    studio_resident_bytes-=buffer->size;
    ggml_backend_buffer_free(buffer);
    buffers.erase(buffer);""")
    edit(rpc,
         """    response.free_mem = free;
    response.total_mem = total;""",
         """    const char* marker=std::getenv("NM_STUDIO_RPC_COOLING_FILE");
    if (marker && *marker) free=studio_rpc_available(marker);
    response.free_mem = free;
    response.total_mem = total;""")
    edit(rpc,"namespace fs = std::filesystem;",
         """namespace fs = std::filesystem;
static ggml_status studio_rpc_compute(ggml_backend_t backend, ggml_cgraph* graph) {
    const char* marker=std::getenv("NM_STUDIO_RPC_COOLING_FILE");
    if (!marker || !*marker) return ggml_backend_graph_compute(backend,graph);
    // One app-owned worker, one serial server loop. Never count cooling,
    // deserialization or socket time as successful GGML execution.
    using clock=std::chrono::steady_clock;
    static long long graphs=0, compute_us=0, cooling_us=0;
    const auto waiting=clock::now();
    while (fs::exists(marker)) {
        std::this_thread::sleep_for(std::chrono::milliseconds(200));
    }
    const auto start=clock::now();
    const auto status=ggml_backend_graph_compute(backend,graph);
    const auto end=clock::now();
    if (status==GGML_STATUS_SUCCESS) {
        ++graphs;
        compute_us+=std::chrono::duration_cast<std::chrono::microseconds>(end-start).count();
        cooling_us+=std::chrono::duration_cast<std::chrono::microseconds>(start-waiting).count();
        const std::string path=std::string(marker)+".times", tmp=path+".new";
        if (auto file=std::fopen(tmp.c_str(),"w")) {
            const long long peak=studio_peak_kib();
            const bool ok=std::fprintf(file,"%lld %lld %lld %lld",graphs,compute_us,cooling_us,peak)>0;
            if (std::fclose(file)==0 && ok) std::rename(tmp.c_str(),path.c_str());
        }
    }
    return status;
}""")
    edit(rpc,
         """    ggml_status status = ggml_backend_graph_compute(backends[device], graph);
    GGML_ASSERT(status == GGML_STATUS_SUCCESS && "Unsuccessful graph computations are not supported with RPC");
    stored_graphs[device].graph = graph;""",
         """    ggml_status status = studio_rpc_compute(backends[device], graph);
    GGML_ASSERT(status == GGML_STATUS_SUCCESS && "Unsuccessful graph computations are not supported with RPC");
    stored_graphs[device].graph = graph;""")
    edit(rpc,
         """    LOG_DBG("[%s] device: %u\\n", __func__, device);
    ggml_status status = ggml_backend_graph_compute(backends[device], graph);""",
         """    LOG_DBG("[%s] device: %u\\n", __func__, device);
    ggml_status status = studio_rpc_compute(backends[device], graph);""")
elif mode=="app":
    abi_header("backend/src/DitEngine.h")
    edit("backend/src/PipelineDit.hpp","  std::vector<AvReference> av_references;",
         "  std::string studio_handoff_dir;\n  std::vector<AvReference> av_references;")
    edit("backend/src/PipelineDit.hpp","    params.on_audio = &PipelineDit::forwardVideoAudio;  // engine ABI 110",
         """    params.studio_handoff_dir = req.studio_handoff_dir.empty() ? nullptr : req.studio_handoff_dir.c_str();
    params.on_audio = &PipelineDit::forwardVideoAudio;  // engine ABI 110""")
    edit("backend/src/VideoEndpoint.hpp","#include <random>","#include <random>\n#include <regex>\n#include <sys/stat.h>")
    edit("backend/src/VideoEndpoint.hpp",'      if (out.empty()) throw std::invalid_argument("\'out\' is required");',
         """      if (out.empty()) throw std::invalid_argument("'out' is required");
      if (json.contains("studio_handoff")) {
        // Accept only a generated basename under the local output's parent.
        // The loopback API already requires the per-launch authentication token.
        const auto name = json.at("studio_handoff").get<std::string>();
        static const std::regex pattern("h3-handoff-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
        const auto slash = out.find_last_of('/');
        if (!pipeline->isH3() || slash == std::string::npos ||
            !std::regex_match(name, pattern))
          throw std::invalid_argument("invalid H3 handoff");
        req->studio_handoff_dir = out.substr(0,slash+1) + name;
        struct stat info{};
        if (::lstat(req->studio_handoff_dir.c_str(), &info) ||
            !S_ISDIR(info.st_mode) || info.st_uid != ::getuid())
          throw std::invalid_argument("H3 handoff must be an owned directory");
      }""")
    # Record the exact VAE file resolved by the native launch, including borrowed parts.
    edit("app/src/main/java/com/abrah/nightmare/BackendProcess.kt",
         "    private var appContext: Context? = null",
         """    private var appContext: Context? = null
    @Volatile private var studioVaeLaunch: com.abrah.nightmare.bridge.StudioHandoffEntry.Launch? = null
    internal fun studioVaeLaunch(): com.abrah.nightmare.bridge.StudioHandoffEntry.Launch? =
        studioVaeLaunch.takeIf { launchedKey != null && process?.isAlive == true }""")
    edit("app/src/main/java/com/abrah/nightmare/BackendProcess.kt",
         "                val cmd = buildList {\n                    add(exe.absolutePath)",
         """                val studioParts = if (!upscalerOnly) spec?.partsDirs(context, model).orEmpty() else emptyList()
                val cmd = buildList {
                    add(exe.absolutePath)""")
    edit("app/src/main/java/com/abrah/nightmare/BackendProcess.kt",
         '                    if (!upscalerOnly) spec?.partsDirs(context, model)?.takeIf { it.isNotEmpty() }?.let { d -> add("--wan_parts"); add(d.joinToString(":") { it.absolutePath }) }',
         '                    studioParts.takeIf { it.isNotEmpty() }?.let { d -> add("--wan_parts"); add(d.joinToString(":") { it.absolutePath }) }')
    edit("app/src/main/java/com/abrah/nightmare/BackendProcess.kt",
         "                appContext = context.applicationContext",
         """                appContext = context.applicationContext
                studioVaeLaunch = if (!upscalerOnly && (modelId == ModelCatalog.MINIMAX_H3.id || modelId == ModelCatalog.MINIMAX_H3_REF.id)) {
                    val own = spec?.launchDir(model) ?: model
                    val chosen = (listOf(own) + studioParts).map { File(it, "vae.gguf") }
                        .firstOrNull { it.exists() }
                    chosen?.takeIf { it.isFile }?.let {
                        com.abrah.nightmare.bridge.StudioHandoffEntry.Launch(context.applicationContext,it,DitEngine.file(context))
                    }
                } else null""")
    edit("app/src/main/java/com/abrah/nightmare/H3BundledEngine.kt",
         'words[0] == "112"', 'words[0] == "113"')
    # Wrap the existing SSE call, not the whole graph or sampling loop.
    edit("app/src/main/java/com/abrah/nightmare/Backend.kt",
         '        val r = Backend.postSse("/video", body, readTimeoutMs = Backend.DIT_SSE_READ_TIMEOUT_MS) { ev ->',
         """        suspend fun renderWithHandoff(handoff: String?): Backend.Response {
            val request = if (handoff == null) body else JSONObject(body)
                .put("studio_handoff", java.io.File(handoff).name).toString()
            return Backend.postSse("/video", request, readTimeoutMs = Backend.DIT_SSE_READ_TIMEOUT_MS) { ev ->""")
    edit("app/src/main/java/com/abrah/nightmare/Backend.kt",
         """        if (r.code != 200) return Result.Err(r.code, r.body)
        streamError?.let { return Result.Err(200, it) }
        val j = complete ?: return Result.Err(200, "stream ended with no complete event")
        return Result.Ok(
            Clip(""",
         """        }
        val r = com.abrah.nightmare.bridge.StudioHandoffEntry.run(width,height,frames,fps,out,BackendProcess.studioVaeLaunch(),::renderWithHandoff)
        if (r.code != 200) return Result.Err(r.code, r.body)
        streamError?.let { return Result.Err(200, it) }
        val j = complete ?: return Result.Err(200, "stream ended with no complete event")
        return Result.Ok(
            Clip(""")
    # Advertise only a verified, idle worker; never infer capability from
    # an encoding or VAE capability. Verify immutable installed APK files
    # once per app process, not at every periodic bridge poll.
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioRpcAssist.kt",
         "    private fun resources(start:Boolean):Boolean {",
         """    private val verifiedCapability by lazy {
        runCatching { installed() }.getOrNull()
    }
    fun contract():String? = verifiedCapability?.contract
    fun probe(job:String):JSONObject? = if(job.isNotEmpty() && job==authorizedJob())capability() else null
    fun capability():JSONObject? {
        if(active || !canStart() || !resources(true) || !cool())return null
        val runtime=verifiedCapability ?: return null
        val info=ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
        return JSONObject().put("contract",runtime.contract)
            .put("backend","CPU").put("availableBytes",info.availMem)
    }
    private fun resources(start:Boolean):Boolean {""")
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioLink.kt",
         """    // RPC remains opt-in at the native integration point, not auto-advertised
    // as a production inference capability yet.""",
         """    // Capability means an installed verified worker, not a proven speedup.
    fun rpcCapability():JSONObject? =
        if(live && !vae.active && !encoder.active)rpc.capability() else null""")
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioBridge.kt",
         '                .put("ram",memory.availMem/1048576)',
         '                .put("rpcCapability",if(!vm.busy && !conflict && !vaeInstalling) s.rpcCapability() else null)\n                .put("ram",memory.availMem/1048576)')
    # A fresh, job-authorized probe avoids using stale journal memory
    # snapshots to start a worker. The start handler still rechecks resources.
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioLink.kt",
         '                "assist_rpc_start" -> {',
         """                "assist_rpc_probe" -> {
                    val cap=if(compute.diffusion && !vae.active && !encoder.active)rpc.probe(request.getString("job")) else null
                    JSONObject().put("capability",cap ?: JSONObject.NULL).toString().toByteArray()
                }
                "assist_rpc_start" -> {""")
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioLink.kt",
         "    fun openRpc(job:String,contract:String):StudioRpcClient {",
         """    data class RpcOffer(val contract:String,val availableBytes:Long)
    fun probeRpc(job:String):RpcOffer? {
        val contract=rpc.contract() ?: return null
        val reply=JSONObject(remote(JSONObject().put("op","assist_rpc_probe").put("job",job)).decodeToString())
        val cap=reply.optJSONObject("capability") ?: return null
        if(cap.optString("contract")!=contract || cap.optString("backend")!="CPU")return null
        val available=cap.optLong("availableBytes",0L)
        // Admission is not a promise that a graph cut fits. The native
        // planner and live per-cut measurements enforce the smaller budget.
        if(available<3L*1024*1024*1024)return null
        return RpcOffer(contract,available)
    }
    fun openRpc(job:String,contract:String):StudioRpcClient {""")
    # A shared render owns its relay. Never attach one to an existing
    # resident backend: the RPC environment is consumed at process launch.
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioBridge.kt",
         "    val referenceImages: (suspend (Int, Int, Map<String, ByteArray>) -> ByteArray?)? = null,",
         """    val openRpc: (() -> Pair<StudioRpcRelay,Long>?)? = null,
    val rpcProfile:StudioRpcProfile? = null,
    val nativePeak:StudioNativePeak? = null,
    val referenceImages: (suspend (Int, Int, Map<String, ByteArray>) -> ByteArray?)? = null,""")
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioBridge.kt",
         "    @Volatile var paused=false",
         """    private var rpcRelay:StudioRpcRelay?=null
    @Volatile var usedRpc=false
        private set
    @Synchronized fun rpcEnvironment(phoneGiB:Double):Map<String,String> {
        closeRpc()
        if(!phoneGiB.isFinite() || phoneGiB<=0.0)return emptyMap()
        val pair=openRpc?.invoke() ?: return emptyMap()
        rpcRelay=pair.first
        usedRpc=true
        val peerGiB=(pair.second/(256L*1024*1024))/4.0
        return mapOf("NM_STUDIO_H3_RPC" to pair.first.endpoint,
            "NM_STUDIO_H3_RPC_BUDGET" to "HTP0=$phoneGiB,RPC0=$peerGiB") + rpcProfile?.environment().orEmpty() +
            (if(pair.first.localWeights)mapOf("NM_STUDIO_RPC_LOCAL_LOOKUP" to "1") else emptyMap())
    }
    @Synchronized fun closeRpc() {
        rpcRelay?.close()
        rpcRelay=null
    }
    @Volatile var paused=false""")
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioBridge.kt",
         "        gate=StudioGate(mode=mode,referenceImages=if(mode.media) ({width,height,images ->",
         """        val compatiblePair=s.live && direct.route!=Route.BT &&
            state.optJSONArray("devices")?.optJSONObject(1-actor)?.optJSONObject("rpcCapability")!=null &&
            w.graph.nodes.count{it.type==H3Node.name}==1
        val rpcContract=state.optJSONArray("devices")?.optJSONObject(1-actor)
            ?.optJSONObject("rpcCapability")?.optString("contract")
        val profile=if(compatiblePair)StudioRpcProfile(app.cacheDir,
            "${s.peer}|${direct.route}|$rpcContract|${jobHeat.enabled}|${jobHeat.limit}|${snapshot.getJSONObject("workflow")}") else null
        val avoided=mode==StudioCompute.AUTO && profile!=null && StudioSplitChoice.avoidSlowSplit(
            snapshot.optJSONArray("history"),profile.key,actor,snapshot.optJSONArray("devices"),System.currentTimeMillis())
        val remoteCandidate=mode.diffusion && compatiblePair && !avoided
        val nativePeak=if(mode!=StudioCompute.AUTO || remoteCandidate)
            StudioNativePeak(app.cacheDir) else null
        gate=StudioGate(mode=mode,rpcProfile=profile,nativePeak=nativePeak,openRpc=if(remoteCandidate) ({
            try {
                val offer=s.probeRpc(id)?.takeIf{it.contract==rpcContract}
                if(offer==null)null else
                    s.openRpcRelay(id,offer.contract){!s.live || runningId!=id} to offer.availableBytes
            } catch(e:Exception){
                android.util.Log.w("StudioRPC","RPC probe or relay startup failed",e)
                null
            }
        }) else null,referenceImages=if(mode.media) ({width,height,images ->""")
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioBridge.kt",
         """                check(!vm.busy && vm.canvas.workflow==w)
                check(vm.runCanvas()==null)""",
         """                check(!vm.busy && vm.canvas.workflow==w)
                check(mode!=StudioCompute.SPLIT || compatiblePair) {
                    "Split diffusion unavailable: connect a compatible RPC worker over Wi-Fi or USB and use one H3 node"
                }
                // A fresh H3 context is necessary even when the canvas key matches.
                if(remoteCandidate || mode!=StudioCompute.AUTO)withContext(Dispatchers.IO){BackendProcess.stop()}
                check(!vm.busy && vm.canvas.workflow==w)
                check(vm.runCanvas()==null)""")
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioBridge.kt",
         """                    .put("helperVae",gate?.helperVae==true)
                gate=null
                render=null""",
         """                    .put("helperVae",gate?.helperVae==true)
                val finishedGate=gate
                if(jobHeat.wasCooling || state.optBoolean("wasPaused"))profile?.interrupted=true
                if(finishedGate?.usedRpc==true)withContext(NonCancellable+Dispatchers.IO) {
                    // Stop native callers before disconnecting the relay.
                    try { BackendProcess.stop() } finally { finishedGate.finishRpc(end.optString("status")=="Completed") }
                }
                gate=null
                render=null""")
    edit("app/src/main/java/com/abrah/nightmare/BackendProcess.kt",
         "                val p = ProcessBuilder(cmd).apply {",
         """                val studioGate=coroutineContext[com.abrah.nightmare.bridge.StudioGate]
                // Preserve the existing HTP memory cap; never enlarge it
                // to accommodate remote weights. Streamed H3 only.
                val phoneBudget=env["DIT_MAX_VRAM"]?.toDoubleOrNull()
                val rpcEnv=if(!upscalerOnly && !ditOnCpu(DeviceProbe.caps()) && memPlan?.allDisk==true &&
                    env["NM_DIT_BACKEND"]?.let { "diffusion=HTP0" in it }!=false &&
                    (modelId==ModelCatalog.MINIMAX_H3.id || modelId==ModelCatalog.MINIMAX_H3_REF.id) &&
                    phoneBudget!=null) studioGate?.rpcEnvironment(phoneBudget).orEmpty() else emptyMap()
                val h3Launch=!upscalerOnly && (modelId==ModelCatalog.MINIMAX_H3.id || modelId==ModelCatalog.MINIMAX_H3_REF.id)
                if(h3Launch && studioGate?.mode==com.abrah.nightmare.bridge.StudioCompute.SPLIT && rpcEnv.isEmpty()) {
                    error("Split diffusion unavailable: streamed HTP execution and a ready tablet are required (1792 MiB before launch, 1536 MiB after launch)")
                }
                if(rpcEnv.isNotEmpty())say("Studio H3 experimental remote diffusion launch: "+rpcEnv["NM_STUDIO_H3_RPC_BUDGET"])
                val p = ProcessBuilder(cmd).apply {""")
    edit("app/src/main/java/com/abrah/nightmare/BackendProcess.kt",
         "                    environment().putAll(env)",
         """                    environment().putAll(env)
                    environment().remove("NM_STUDIO_H3_RPC")
                    environment().remove("NM_STUDIO_H3_RPC_BUDGET")
                    environment().remove("NM_STUDIO_RPC_LOCAL_LOOKUP")
                    environment().remove("NM_STUDIO_H3_PROFILE")
                    environment().remove("NM_STUDIO_H3_TIMINGS")
                    environment().remove("NM_STUDIO_H3_PEAK")
                    if(!upscalerOnly)studioGate?.nativePeak?.path()?.let{environment()["NM_STUDIO_H3_PEAK"]=it}
                    environment().putAll(rpcEnv)""")
    # Reuse the tablet's scratch buffer; only queue the bytes actually read.
    # Write received payloads directly to the phone's native socket, without
    # a second payload-sized Java array. Keep the existing authenticated wire.
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioRpcAssist.kt",
         """                    while(!s.closed) {
                        val bytes=ByteArray(256*1024+1)
                        val count=input.read(bytes,1,bytes.size-1)""",
         """                    val bytes=ByteArray(StudioRpcWire.CHUNK+1)
                    bytes[0]=StudioRpcWire.DATA.toByte()
                    while(!s.closed) {
                        val count=input.read(bytes,1,bytes.size-1)""")
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioRpcAssist.kt",
         """                        bytes[0]=StudioRpcWire.DATA.toByte()
                        val packet=if(count+1==bytes.size)bytes else bytes.copyOf(count+1)""",
         """                        // The queue owns each packet; never share the reused scratch array.
                        val packet=bytes.copyOf(count+1)""")
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioRpcWire.kt",
         "    const val LIMIT=4*1024*1024",
         """    const val LIMIT=4*1024*1024
    const val CHUNK=512*1024""")
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioRpcWire.kt",
         "    override fun close() {if(closed.compareAndSet(false,true))stop()}",
         """    /** Stream directly to the native socket. -1 means EOF, 0 means wait. */
    fun readInto(output:java.io.OutputStream):Int {
        check(!closed.get())
        val result=call(StudioRpcWire.request(StudioRpcWire.READ,id))
        require(result.size in 1..StudioRpcWire.LIMIT+1)
        return when(result[0].toInt()) {
            StudioRpcWire.WAIT -> {require(result.size==1);0}
            StudioRpcWire.EOF -> {require(result.size==1);-1}
            StudioRpcWire.DATA -> {
                require(result.size>1)
                output.write(result,1,result.size-1)
                result.size-1
            }
            else -> throw IOException("Invalid RPC reply")
        }
    }
    override fun close() {if(closed.compareAndSet(false,true))stop()}""")
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioRpcRelay.kt",
         """                            val data=client.read() ?: break
                            if(data.isNotEmpty()) {
                                output.write(data)
                                output.flush()
                            }""",
         """                            val count=client.readInto(output)
                            if(count<0)break
                            if(count>0)output.flush()""")
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioRpcRelay.kt",
         "                    val buffer=ByteArray(256*1024)",
         "                    val buffer=ByteArray(StudioRpcWire.CHUNK)")
    edit("app/src/test/java/com/abrah/nightmare/bridge/StudioBridgeTest.kt",
         "    @Test fun retryRetainsOnlyExplicitApprovalForTheSamePeer() {",
         """    @Test fun rpcDirectOutputPreservesPayloadAndWaitEof() {
        val id=java.util.UUID.randomUUID()
        val bytes=ByteArray(StudioRpcWire.CHUNK){(it%251).toByte()}
        val replies=java.util.ArrayDeque<ByteArray>()
        replies.add(byteArrayOf(StudioRpcWire.WAIT.toByte()))
        replies.add(byteArrayOf(StudioRpcWire.DATA.toByte())+bytes)
        replies.add(byteArrayOf(StudioRpcWire.DATA.toByte(),17,23))
        replies.add(byteArrayOf(StudioRpcWire.EOF.toByte()))
        replies.add(byteArrayOf(StudioRpcWire.DATA.toByte()))
        val out=java.io.ByteArrayOutputStream()
        StudioRpcClient(id,{request->
            assertEquals(StudioRpcWire.READ,StudioRpcWire.parse(request).op)
            replies.removeFirst()
        },{}).use { client ->
            assertEquals(0,client.readInto(out))
            assertEquals(bytes.size,client.readInto(out))
            assertEquals(2,client.readInto(out))
            assertEquals(-1,client.readInto(out))
            assertArrayEquals(bytes+byteArrayOf(17,23),out.toByteArray())
            assertThrows(IllegalArgumentException::class.java){client.readInto(out)}
        }
    }

    @Test fun retryRetainsOnlyExplicitApprovalForTheSamePeer() {""")
    # The executor owns the job's temperature policy. The tablet receives
    # the same selected limit, never a hard-coded substitute or peer path.
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioLink.kt",
         "    @Volatile var assistJob: String = \"\"",
         '    @Volatile var assistJob: String = ""\n    @Volatile var rpcJob: String = ""')
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioLink.kt",
         'private val rpc=StudioRpcAssist(context,{if(live)assistJob else ""}){!encoder.active && live}',
         'private val rpc=StudioRpcAssist(context,{if(live)rpcJob else ""}){!encoder.active && live}')
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioLink.kt",
         '                    check(!vae.active && !encoder.active)\n                    rpc.start(request,acceptHeat(request))',
         '                    check(!vae.active && !encoder.active && assistJob==request.getString("job"))\n                    rpc.start(request,acceptHeat(request))')
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioLink.kt",
         '        assistJob=""\n        rpc.close()',
         '        assistJob=""\n        rpcJob=""\n        rpc.close()')
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioBridge.kt",
         '    private var runningId=""',
         '    @Volatile private var runningId=""')
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioBridge.kt",
         """            fresh.optString("phase")=="Running" && !vm.busy && !conflict)fresh.optString("job") else ""
        val rev=fresh.getString("rev")""",
         """            fresh.optString("phase")=="Running" && !vm.busy && !conflict)fresh.optString("job") else ""
        s.rpcJob=if(s.compute.diffusion && fresh.active() && fresh.optInt("executor",-1)==1-actor &&
            fresh.optString("phase") in setOf("Running","Paused") && !vm.busy && !conflict)
            fresh.optString("job") else ""
        val rev=fresh.getString("rev")""")
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioRpcAssist.kt",
         """            val process=ProcessBuilder(runtime.binary.absolutePath,socketPath,"CPU")
                .redirectErrorStream(true).redirectOutput(File(dir,"worker.log")).start()""",
         """            val marker=File(dir,"cooling")
            var cooling=false
            fun updateCooling() {
                val next=heat.cooling(context)
                if(next==cooling)return
                if(next)require(marker.createNewFile() || marker.isFile)
                else require(marker.delete() || !marker.exists())
                cooling=next
                android.util.Log.i("StudioRPC","Helper cooling=$cooling, shared limit=${heat.limit} C")
            }
            fun updateMemory():Long {
                val info=ActivityManager.MemoryInfo()
                context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
                val sample=File(dir,"cooling.memory")
                val tmp=File(dir,"cooling.memory.new")
                tmp.writeText(if(info.lowMemory)"0" else info.availMem.toString())
                check(tmp.renameTo(sample))
                return info.availMem
            }
            val launchMemory=ActivityManager.MemoryInfo()
            context.getSystemService(ActivityManager::class.java).getMemoryInfo(launchMemory)
            check(!launchMemory.lowMemory && StudioRpcBudget.canProbe(launchMemory.availMem))
            val capFile=File(dir,"buffer.cap")
            fun writeCap(bytes:Long) {
                val tmp=File(dir,"buffer.cap.new")
                tmp.writeText(bytes.toString())
                check(tmp.renameTo(capFile))
            }
            // No native allocation is authorized until the ready sample.
            writeCap(0)
            updateCooling()
            updateMemory()
            val localWeights=StudioDiffusionWeights.existing(context)
            val process=ProcessBuilder(runtime.binary.absolutePath,socketPath,"CPU")
                .apply{
                    environment()["NM_STUDIO_RPC_COOLING_FILE"]=marker.absolutePath
                    environment()["NM_STUDIO_RPC_BUFFER_CAP_FILE"]=capFile.absolutePath
                    localWeights?.let { environment()["NM_STUDIO_RPC_WEIGHTS"]=it.absolutePath }
                }
                .redirectErrorStream(true).redirectOutput(File(dir,"worker.log")).start()""")
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioRpcAssist.kt",
         """                    val until=System.nanoTime()+30L*60*1_000_000_000L
                    while(!s.closed && !s.ended && job==authorizedJob() && resources(false) && cool() &&
                        process.isAlive && File(dir,"worker.log").length()<4L*1024*1024 && System.nanoTime()<until) {
                        Thread.sleep(250)
                    }""",
         """                    while(!s.closed && !s.ended && job==authorizedJob() && resources(false) && cool() &&
                        process.isAlive && File(dir,"worker.log").length()<4L*1024*1024) {
                        updateCooling()
                        s.observe(updateMemory())
                        Thread.sleep(1000)
                    }""")
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioRpcRelay.kt",
         """            val deadline=System.nanoTime()+30L*60*1_000_000_000L
            while(!closed.get() && !cancelled() && System.nanoTime()<deadline)Thread.sleep(200)""",
         """            while(!closed.get() && !cancelled())Thread.sleep(200)""")
    # Use the same immutable executor settings across all H3 parts. Await
    # cooling before starting a hot clip, then retain the existing step watcher.
    wan="app/src/main/java/com/abrah/nightmare/npu/WanVideoNode.kt"
    edit(wan, "        val avReferences = if (studio) {",
         """        val studioControl=kotlin.coroutines.coroutineContext[com.abrah.nightmare.bridge.StudioGate]
        studioControl?.checkpoint()
        val referencePrepStart=System.nanoTime()
        val avReferences = if (studio) {""")
    edit(wan, '            if (remote != null) ctx.say("  Studio bridge: paired device prepared independent H3 references")',
         """            if (remote != null) {
                studioControl?.helperRefs=true
                ctx.say("  Studio bridge: paired device prepared independent H3 references")
            }""")
    # Report the exact reference footprint without logging any image pixels.
    edit(wan, "            remote ?: H3ReferenceSheet.encodeIndependent(w, h, studioRoles, ::referenceBitmap)",
         """            val prepared = remote ?: H3ReferenceSheet.encodeIndependent(w, h, studioRoles, ::referenceBitmap)
            val referenceRoles = H3ReferenceSheet.ports.filter { it in studioRoles }
            check(prepared.size == referenceRoles.size)
            val dimensions = referenceRoles.zip(prepared).joinToString("; ") { (role, ref) ->
                // Diagnostics must not retrieve or decode the source bitmap again.
                val source = inputs[role] as? Value.Image
                val declared = source?.let { "${it.width}x${it.height}" } ?: "unknown"
                "$role: declared $declared -> ${ref.width}x${ref.height}"
            }
            val actualPixels = prepared.sumOf { it.width.toLong() * it.height }
            ctx.say("  H3 reference fidelity: $dimensions; pixels=$actualPixels/${H3ReferenceBudget.totalPixels(w, h)}; helper=${remote != null}; preparationMs=${(System.nanoTime()-referencePrepStart)/1_000_000}; rgbBytes=${actualPixels*3}")
            prepared""")
    edit(wan, "        val preparedSoundtrack = soundtrackSource?.let { source ->",
         """        studioControl?.checkpoint()
        val preparedSoundtrack = soundtrackSource?.let { source ->""")
    edit(wan,
         "        val clip = com.abrah.nightmare.BatteryHeat.watch(android, com.abrah.nightmare.Prefs.heatPause, ctx, { Ops.pauseVideo(it) }) {",
         """        studioControl?.checkpoint()
        val policy=studioControl?.heat
        val generationStart=System.nanoTime()
        val clip = com.abrah.nightmare.BatteryHeat.watch(android,
            policy?.enabled ?: com.abrah.nightmare.Prefs.heatPause, ctx,
            { if(it)studioControl?.rpcProfile?.interrupted=true; Ops.pauseVideo(it) },
            (policy?.limit ?: com.abrah.nightmare.Prefs.heatPauseAt).toDouble(),
            sharedPolicy=policy?.let { heat -> { c:Double -> heat.sample(c) } }) {""")
    edit(wan, "        } finally { soundtrack?.close() }\n        }",
         """        } finally { soundtrack?.close() }
        }
        studioControl?.let { it.generationMs+=(System.nanoTime()-generationStart)/1_000_000 }""")
    edit(wan, "            bridgeGate?.finishPreview()",
         """            bridgeGate?.finishPreview()
            bridgeGate?.checkpoint()
            val encodingStart=System.nanoTime()""")
    edit(wan, "            val posterId = ctx.images.put(poster, id = VideoWriter.posterIdFor(out))",
         """            bridgeGate?.let { it.encodeMs+=(System.nanoTime()-encodingStart)/1_000_000 }
            val posterId = ctx.images.put(poster, id = VideoWriter.posterIdFor(out))""")
    # A probe precedes process creation; the worker itself and concurrent
    # Android activity may consume RAM before the relay becomes ready.
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioRpcAssist.kt",
         '            return JSONObject().put("ready",true).put("id",id.toString())',
         """            val readyMemory=ActivityManager.MemoryInfo()
            context.getSystemService(ActivityManager::class.java).getMemoryInfo(readyMemory)
            check(!readyMemory.lowMemory && StudioRpcBudget.canReady(readyMemory.availMem))
            val nativeCap=requireNotNull(StudioRpcBudget.conservativeBytes(launchMemory.availMem,readyMemory.availMem))
            s.budgetBytes=(StudioRpcBudget.gibFloor(nativeCap)*1024*1024*1024).toLong()
            writeCap(s.budgetBytes)
            s.observe(readyMemory.availMem)
            return JSONObject().put("ready",true).put("id",id.toString())
                .put("availableBytes",readyMemory.availMem).put("nativeCapBytes",s.budgetBytes)
                .put("localWeights",localWeights!=null)""")
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioRpcWire.kt",
         'private val stop:()->Unit):Closeable {',
         'private val stop:()->Unit,val availableBytes:Long=0L,val nativeCapBytes:Long=0L,val localWeights:Boolean=false):Closeable {')
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioLink.kt",
         "        })\n        return client",
         '        },reply.optLong("availableBytes",0L),reply.optLong("nativeCapBytes",0L),reply.optBoolean("localWeights"))\n        return client')
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioRpcRelay.kt",
         '    val endpoint="unix:"+name',
         '    val endpoint="unix:"+name\n    val availableBytes get()=client.availableBytes\n    val nativeCapBytes get()=client.nativeCapBytes\n    val localWeights get()=client.localWeights')
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioBridge.kt",
         """                if(offer==null)null else
                    s.openRpcRelay(id,offer.contract){!s.live || runningId!=id} to offer.availableBytes""",
         """                if(offer==null)null else {
                    val relay=s.openRpcRelay(id,offer.contract){!s.live || runningId!=id}
                    val budget=StudioRpcBudget.agreedBytes(offer.availableBytes,relay.availableBytes,relay.nativeCapBytes)
                    if(budget==null) {
                        relay.close()
                        null
                    } else relay to budget
                }""")
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioLink.kt",
         '        if(available<3L*1024*1024*1024)return null',
         '        if(!StudioRpcBudget.canProbe(available))return null')
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioBridge.kt",
         '        val peerGiB=(pair.second/(256L*1024*1024))/4.0',
         '        val peerGiB=StudioRpcBudget.gibFloor(pair.second)')
    # Measure the actual RPC payload path, separately from empty read polls.
    # Timings include fair-lock queueing, transport and peer handling; they
    # are not pure network bandwidth or tablet compute measurements.
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioRpcWire.kt",
         '    private val closed=java.util.concurrent.atomic.AtomicBoolean()\n    fun write',
         """    private val closed=java.util.concurrent.atomic.AtomicBoolean()
    val metrics=StudioRpcMetrics()
    private fun measuredCall(op:Int,request:ByteArray):ByteArray {
        val start=System.nanoTime()
        val result=call(request)
        metrics.record(op,request.size-StudioRpcWire.HEADER,result,System.nanoTime()-start)
        return result
    }
    fun write""")
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioRpcWire.kt",
         '        val result=call(StudioRpcWire.request(StudioRpcWire.WRITE,id,data,offset,count))',
         '        val result=measuredCall(StudioRpcWire.WRITE,StudioRpcWire.request(StudioRpcWire.WRITE,id,data,offset,count))')
    # Both the compatibility reader and the zero-copy reader use this path.
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioRpcWire.kt",
         """    fun read():ByteArray? {
        check(!closed.get())
        val result=call(StudioRpcWire.request(StudioRpcWire.READ,id))""",
         """    fun read():ByteArray? {
        check(!closed.get())
        val result=measuredCall(StudioRpcWire.READ,StudioRpcWire.request(StudioRpcWire.READ,id))""")
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioRpcWire.kt",
         """    fun readInto(output:java.io.OutputStream):Int {
        check(!closed.get())
        val result=call(StudioRpcWire.request(StudioRpcWire.READ,id))""",
         """    fun readInto(output:java.io.OutputStream):Int {
        check(!closed.get())
        val result=measuredCall(StudioRpcWire.READ,StudioRpcWire.request(StudioRpcWire.READ,id))""")
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioRpcRelay.kt",
         '    val availableBytes get()=client.availableBytes',
         '    val availableBytes get()=client.availableBytes\n    fun metricsSummary()=client.metrics.summary()')
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioBridge.kt",
         '    private var rpcRelay:StudioRpcRelay?=null',
         """    @Volatile private var rpcRelay:StudioRpcRelay?=null
    @Volatile private var lastRpcSummary=""
    private var workerTimes:StudioWorkerTimes?=null
    fun workerPeakKiB()=workerTimes?.peakKiB?.takeIf{it>0}
    fun workerEvidence()=workerTimes
    @Synchronized fun finishRpc(completed:Boolean) {
        closeRpc()
        rpcProfile?.let{lastRpcSummary+=". "+it.finish(completed,workerTimes)}
    }
    fun rpcSummary()=rpcRelay?.metricsSummary() ?: lastRpcSummary""")
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioBridge.kt",
         '        rpcRelay?.close()\n        rpcRelay=null',
         """        rpcRelay?.let {
            it.close()
            lastRpcSummary=listOf(it.metricsSummary(),it.workerMemory).filter{it.isNotBlank()}.joinToString(". ")
            workerTimes=it.workerTimes
        }
        rpcRelay=null""")
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioBridge.kt",
         '            .put("percent",percent).put("elapsed",elapsed).put("preview",preview)',
         '            .put("rpcSummary",gate?.rpcSummary().orEmpty())\n            .put("percent",percent).put("elapsed",elapsed).put("preview",preview)')
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioBridge.kt",
         """                gate=null
                render=null
                finished=end""",
         """                val peak=withContext(NonCancellable+Dispatchers.IO){nativePeak?.finish()}
                end.put("executorPeakKiB",peak).put("workerPeakKiB",finishedGate?.workerPeakKiB())
                finishedGate?.workerEvidence()?.let {
                    end.put("workerGraphs",it.graphs).put("workerComputeUs",it.computeUs).put("workerCoolingUs",it.coolingUs)
                }
                end.put("splitConfirmed",profile?.splitConfirmed==true)
                    .put("scope",profile?.key.orEmpty()).put("avoidedSplit",avoided)
                    .put("interrupted",profile?.interrupted==true || jobHeat.wasCooling)
                finishedGate?.rpcSummary()?.takeIf{it.isNotBlank()}?.let{end.put("rpcSummary",it)}
                gate=null
                render=null
                finished=end""")
    # The first reported memory sample must precede worker startup.
    edit("app/src/main/java/com/abrah/nightmare/bridge/StudioRpcAssist.kt",
         '            val s=Session(id,job,dir,process)',
         '            val s=Session(id,job,dir,process)\n            s.observe(launchMemory.availMem)')
    # Keep user-defined identity, costume and scene retention on every shot.
    # The ABI112 patch already provides separate reference pixels and continuation.
    edit("app/src/main/java/com/abrah/nightmare/npu/H3ReferenceSheet.kt",
         '        val guide = if (independent) independentGuidance(active) else guidance(active)',
         """        if (independent) return H3Retention.merge(prompt, independentGuidance(active),
            CHARACTER_1 in active && CHARACTER_2 in active)
        val guide = guidance(active)""")
else:
    raise SystemExit("mode must be engine or app")
for p,s in pending.items():
    # Keep the core header's existing CRLF convention.
    if mode=="app" and p.name=="DitEngine.h":
        p.write_bytes(s.replace("\n","\r\n").encode())
    else:
        p.write_text(s)
print(f"Staged experimental ABI113 {mode} handoff")
