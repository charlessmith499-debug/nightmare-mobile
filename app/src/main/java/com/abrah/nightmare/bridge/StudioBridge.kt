package com.abrah.nightmare.bridge

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.BatteryManager
import android.os.PowerManager
import androidx.compose.runtime.*
import com.abrah.nightmare.*
import com.abrah.nightmare.canvas.Workflow
import com.abrah.nightmare.canvas.toJson
import com.abrah.nightmare.canvas.workflowFromJson
import com.abrah.nightmare.npu.H3Node
import com.abrah.nightmare.npu.WanVideoNode
import java.io.File
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.json.JSONArray
import org.json.JSONObject

internal class StudioGate(
    val mode:StudioCompute=StudioCompute.AUTO,
    val heat:StudioHeat?=null,
    val cooling:()->Boolean={false},
    val referenceImages: (suspend (Int, Int, Map<String, ByteArray>) -> ByteArray?)? = null,
    val videoEncoder: (suspend (File, File, () -> Boolean) -> Boolean)? = null,
    val canEncode: ((Long) -> Boolean)? = null,
    val peerVaeContract: (() -> H3VideoLatent.Contract?)? = null,
    val chooseVae: ((H3VideoLatent.Shape,H3VideoLatent.Contract)->Boolean)? = null,
    val recordVae: ((H3VideoLatent.Shape,H3VideoLatent.Contract,String,Long,Boolean)->Unit)? = null,
    val decodeVae: (suspend (File,File,H3VideoLatent.Shape,H3VideoLatent.Contract,()->Boolean)->Boolean)? = null,
):AbstractCoroutineContextElement(Key) {
    companion object Key:CoroutineContext.Key<StudioGate>
    @Volatile var helperRefs=false
    @Volatile var helperEncode=false
    @Volatile var helperVae=false
    var generationMs=0L
    var encodeMs=0L
    @Volatile var paused=false
    var previewJob:Job?=null
    suspend fun finishPreview() { previewJob?.cancelAndJoin();previewJob=null }
    suspend fun checkpoint() { while(paused || cooling())delay(200) }
}

/** Bound to the existing canvas ViewModel. UI rotation never owns the job. */
internal class StudioBridge(private val vm:HarnessViewModel,private val scope:CoroutineScope) {
    private val app=vm.getApplication<android.app.Application>()
    private val identity=AndroidBridgeIdentity(app)
    private val hardware by lazy { StudioHardware.describe(app) }
    private val vaeHistory=StudioVaeHistory(app)
    private val vaeSetup=StudioVaeRuntime(app)
    var vaeSetupStatus by mutableStateOf("")
        private set
    var vaeInstallProgress by mutableStateOf(0f)
        private set
    var vaeInstalling by mutableStateOf(false)
        private set
    var vaeCanInstall by mutableStateOf(false)
        private set
    private var vaeInstallJob:Job?=null
    @Volatile private var vaeInstallCancelled=false
    val vaeLicence get()=ModelCatalog.MINIMAX_H3.licence
    fun vaeLicenceAccepted()=StudioVaeWeights.accepted(app)
    fun refreshVaeSetup() {
        if(vaeInstalling)return
        scope.launch {
            val (label,available)=withContext(Dispatchers.IO){
                val label=vaeSetup.setupState()
                label to (label=="H3 video VAE weights missing")
            }
            if(!vaeInstalling) {
                vaeSetupStatus=label
                vaeCanInstall=available && !DeviceProbe.caps().qualcomm
            }
        }
    }
    fun installVae(acceptLicence:Boolean=false) {
        if(vaeInstalling || diffusionWeightsInstalling || active || vm.busy || !vaeCanInstall)return
        if(acceptLicence)StudioVaeWeights.accept(app)
        if(!StudioVaeWeights.accepted(app))return
        vaeInstalling=true
        vaeInstallCancelled=false
        vaeInstallProgress=0f
        vaeSetupStatus="Downloading H3 video VAE only"
        vaeInstallJob=scope.launch {
            try {
                val parentJob=coroutineContext[Job]
                withContext(Dispatchers.IO) {
                    StudioVaeWeights.install(app,{p->
                        scope.launch {
                            if(vaeInstalling)vaeInstallProgress=p.fraction
                        }
                    },{vaeInstallCancelled || parentJob?.isActive!=true})
                }
                vaeInstallProgress=1f
                vaeSetupStatus="H3 video VAE installed"
            } catch(e:CancellationException){throw e}
            catch(e:Exception){vaeSetupStatus=if(vaeInstallCancelled)"Download paused; partial file retained" else "VAE setup: "+(e.message ?: "download failed").take(150)}
            finally {
                vaeInstalling=false
                vaeInstallJob=null
                if(vaeInstallProgress==1f)refreshVaeSetup()
            }
        }
    }
    fun pauseVaeInstall(){vaeInstallCancelled=true}

    var diffusionWeightStatus by mutableStateOf("")
        private set
    var diffusionWeightProgress by mutableStateOf(0f)
        private set
    var diffusionWeightsReady by mutableStateOf(false)
        private set
    var diffusionWeightsInstalling by mutableStateOf(false)
        private set
    private var diffusionWeightJob:Job?=null
    @Volatile private var diffusionWeightCancelled=false
    fun refreshDiffusionWeights() {
        if(diffusionWeightsInstalling)return
        scope.launch {
            val ready=withContext(Dispatchers.IO){StudioDiffusionWeights.existing(app)!=null}
            if(!diffusionWeightsInstalling) {
                diffusionWeightsReady=ready
                diffusionWeightStatus=if(ready)"H3 Reference weights stored; native reuse requires validation"
                    else "H3 Reference diffusion weights not stored"
            }
        }
    }
    fun installDiffusionWeights(acceptLicence:Boolean=false) {
        if(diffusionWeightsInstalling || vaeInstalling || active || vm.busy)return
        if(acceptLicence)StudioVaeWeights.accept(app)
        if(!StudioVaeWeights.accepted(app))return
        diffusionWeightsInstalling=true
        diffusionWeightCancelled=false
        diffusionWeightProgress=0f
        diffusionWeightStatus="Downloading H3 Reference diffusion weights"
        diffusionWeightJob=scope.launch {
            try {
                val parentJob=coroutineContext[Job]
                withContext(Dispatchers.IO) {
                    StudioDiffusionWeights.install(app,{p->
                        scope.launch { if(diffusionWeightsInstalling)diffusionWeightProgress=p.fraction }
                    },{diffusionWeightCancelled || parentJob?.isActive!=true})
                }
                diffusionWeightProgress=1f
                diffusionWeightsReady=true
                diffusionWeightStatus="H3 Reference weights stored; native reuse requires validation"
            } catch(e:CancellationException){throw e}
            catch(e:Exception){diffusionWeightStatus=if(diffusionWeightCancelled)"Download paused; partial file retained"
                else "H3 weights: "+(e.message ?: "download failed").take(150)}
            finally {
                diffusionWeightsInstalling=false
                diffusionWeightJob=null
            }
        }
    }
    fun pauseDiffusionWeights(){diffusionWeightCancelled=true}
    var status by mutableStateOf("Standalone")
        private set
    val direct=DirectConnections(app,scope,identity,::startSession)
    var connected by mutableStateOf(false)
        private set
    var conflict by mutableStateOf(false)
        private set
    var state by mutableStateOf(JSONObject())
        private set
    var actor by mutableStateOf(0)
        private set
    val active get()=state.active()
    private var loop:Job?=null
    private var link:StudioLink?=null
    var nextCompute by mutableStateOf(StudioCompute.AUTO)
    private data class Command(val op:String,val revision:String,val canvas:Workflow,
                               val compute:StudioCompute,val at:Long=System.nanoTime())
    private var queue=Channel<Command>(8)
    private var render:Job?=null
    var gate:StudioGate?=null
        private set
    private var runningId=""
    private var finished:JSONObject?=null
    private var baseline:Workflow? by mutableStateOf(null)
    val canvasMatchesShared get()=baseline==vm.canvas.workflow && accepted==state.optString("rev")
    private var accepted=""
    private var pending=""
    private var lastLocal:Workflow?=null
    private var prepared=""
    private var preparing:Job?=null
    private var inputsReady=""
    private var startAfterSync:Command?=null
    private var transfer:Job?=null
    var outputs=listOf<File>()
    private var preview=""
    private var lastPreview=""
    private val times=app.getSharedPreferences("studio-times",Context.MODE_PRIVATE)

    private fun startSession(session:StudioLink) {
        if(localStarting || (vm.busy && gate==null)) {
            session.close()
            return
        }
        check(loop==null)
        loop=scope.launch {
            try {
                status="Connecting"
                link=session
                actor=session.actor
                state=JSONObject()
                conflict=false
                accepted=""
                baseline=null
                pending=""
                prepared=""
                inputsReady=""
                startAfterSync=null
                lastLocal=null
                runningId=""
                finished=null
                connected=true
                queue=Channel(8)
                while(isActive) {
                    try { tick(session) }
                    catch(e:CancellationException){throw e}
                    catch(e:Exception){status="Waiting to reconcile · "+(e.message ?: e.javaClass.simpleName).take(110)}
                    delay(1100)
                }
            } catch(e:Exception) {
                status=e.message ?: "Bridge disconnected"
            } finally {
                link?.close()
                link=null
                connected=false
                loop=null
            }
        }
    }
    fun forget() {
        if(loop==null) {
            identity.forgetPeer()
            direct.message=""
            status="Pairing removed"
        }
    }
    fun disconnect() {
        if(active || render!=null)return
        preparing?.cancel()
        transfer?.cancel()
        direct.stop()
        loop?.cancel()
        status="Standalone"
    }
    fun close() { vaeInstallCancelled=true;vaeInstallJob?.cancel();diffusionWeightCancelled=true;diffusionWeightJob?.cancel();direct.stop() }
    fun command(op:String) {
        if(!connected)return
        if(op in setOf("publish","accept") && active) { vm.toast("Wait until the current generation ends before sharing a canvas");return }
        if(!queue.trySend(Command(op,state.optString("rev"),vm.canvas.workflow,nextCompute)).isSuccess)status="Command queue busy"
    }
    val canRunLocal get()=!vm.busy && render==null && !localStarting &&
        (DeviceProbe.caps().qualcomm || vm.canvas.workflow.graph.nodes.none{it.type==H3Node.name})
    private var localStarting by mutableStateOf(false)

    fun runLocal() {
        if(!canRunLocal) {
            vm.toast("Local generation requires an idle compatible device")
            return
        }
        // An explicitly local run is independent of the shared journal. Stop
        // reconciliation first so a reconnect cannot import a different canvas
        // or start a stale shared command while the local job is being launched.
        localStarting=true
        scope.launch {
            try {
                startAfterSync=null
                queue.cancel()
                direct.stop()
                loop?.cancelAndJoin()
                preparing?.cancelAndJoin()
                transfer?.cancelAndJoin()
                state=JSONObject()
                conflict=false
                status="Standalone"
                if(!vm.busy && render==null)vm.runCanvasOrBatch()
            } finally { localStarting=false }
        }
    }
    fun run() {
        if(localStarting)return
        when(StudioRunRoute.select(connected,direct.live,state.optBoolean("online"),nextCompute)) {
            StudioRunRoute.LOCAL -> runLocal()
            StudioRunRoute.CHOOSE_LOCAL -> {
                // Automatic compute may fall back before a shared job begins.
                // Never silently downgrade an explicitly requested split job.
                if (nextCompute == StudioCompute.AUTO && !active && canRunLocal) runLocal()
                else vm.toast("Tablet offline. Choose Run on this device for local generation.")
            }
            StudioRunRoute.SHARED -> command("start")
        }
    }
    fun cancel() {
        if(vm.busy && gate==null)vm.requestCancelRun()
        else if(connected && active)command("cancel") else vm.requestCancelRun()
    }
    private fun eligible(w:Workflow,ram:Long):Boolean {
        val caps=DeviceProbe.caps()
        // This bridge currently executes the entire H3 graph on one device.
        // Do not advertise a non-Qualcomm controller as a full-graph worker.
        if(!caps.qualcomm)return false
        val nodes=w.graph.nodes.filter{it.type==H3Node.name}
        if(nodes.isEmpty())return false
        val installed=BackendProcess.lorasDir(app).list()?.toList().orEmpty()
        for(prompt in w.graph.nodes.filter{it.type=="core.prompt"}) {
            for(key in listOf("prompt","negative")) {
                if(PromptLoras.extract(prompt.params[key].orEmpty()).tags.any{PromptLoras.resolve(it.name,installed)==null})return false
            }
        }
        return nodes.all { n ->
            val model=H3Node.specFor(n)
            val (width,height)=H3Node.framesTo(n)
            val loras=LoraSpec.parse(n.params["loras"])
            val dir=BackendProcess.lorasDir(app)
            model.installed(app) && !model.chipBlocked(caps) && DitEngine.isInstalled(app) &&
                loras.all{File(dir,it.name).isFile && File(it.name).name==it.name} &&
                WanVideoNode.fitsPhone(width,height,H3Node.framesOf(n.params),loras.size,ram,caps.arch,WanVideoNode.H3)
        }
    }
    private fun shape(w:Workflow)=w.graph.nodes.filter{it.type==H3Node.name}.joinToString {
        H3Node.specFor(it).id+"-"+H3Node.framesTo(it)+"-"+H3Node.framesOf(it.params)
    }
    private suspend fun report(s:StudioLink,w:Workflow):JSONObject {
        val log=vm.runLog
        val elapsed=vm.runElapsedMs()
        val percent=if(log.running)(log.fraction(elapsed)*100).toInt().coerceIn(0,100) else 0
        val idle=!vm.busy && !conflict && baseline==w && accepted==state.optString("rev") && !active
        val msg=JSONObject().put("rev",accepted).put("canvasReady",baseline==w && !conflict && accepted==state.optString("rev")).put("phase",log.phase ?: log.now ?: "")
            .put("sampleJob",state.optString("job"))
            .put("log",if(gate!=null)log.lines.takeLast(4).joinToString("\n"){it.text.take(128)} else "")
            .put("percent",percent).put("elapsed",elapsed).put("preview",preview)
            .put("eta",if(percent in 1..99)elapsed*(100-percent)/percent else 0L)
        return withContext(Dispatchers.IO) {
            val memory=ActivityManager.MemoryInfo()
            app.getSystemService(ActivityManager::class.java).getMemoryInfo(memory)
            val battery=app.getSystemService(BatteryManager::class.java)
            val power=app.getSystemService(PowerManager::class.java)
            var missing=0L
            if(idle)state.optJSONObject("workflow")?.let { flow ->
                s.media.map(flow,false){ref->
                    if(!s.media.available(ref))missing+=ref.substringAfterLast(':').toLong()
                }
            }
            val cap=DeviceProbe.caps()
            val gpu=if(w.graph.nodes.any{it.type==H3Node.name && DitGpu.runs(H3Node.specFor(it),cap)})1 else 0
            msg.put("eligible",idle && !memory.lowMemory && memory.availMem>1024L*1024*1024 &&
                missing<s.root.usableSpace && eligible(w,memory.totalMem))
                .put("assist",if(StudioAssist.ready(app))StudioAssist.VERSION else 0)
                .put("soc",cap.soc).put("hardware",hardware)
                .put("totalRam",memory.totalMem/1048576).put("rpcActive",s.rpcActive)
                .put("assistStage",s.assistStatus)
                .put("vaeContract",if(!DeviceProbe.caps().qualcomm && !vm.busy && !vaeInstalling) s.vaeCapability() else null)
                .put("ram",memory.availMem/1048576).put("cpu",java.lang.Runtime.getRuntime().availableProcessors())
                .put("gpu",gpu).put("arch",cap.arch).put("heat",power.currentThermalStatus)
                .put("batteryC",com.abrah.nightmare.BatteryHeat.celsius(app) ?: JSONObject.NULL)
                .put("battery",if(battery.isCharging)100 else battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY))
                .put("missing",missing).put("rate",s.bytesPerSecond).put("millis",times.getLong(shape(w),0))
        }
    }
    private suspend fun call(s:StudioLink,msg:JSONObject):JSONObject =
        withContext(Dispatchers.IO){s.exchange(msg)}
    private fun validate(w:Workflow) {
        val allowed=setOf("core.prompt","core.image","core.video","h3.sample","core.output","video.output","image.output")
        require(w.graph.nodes.all{it.type in allowed}){"Shared mode supports Studio H3 graphs only"}
        for(node in w.graph.nodes) {
            require(LoraSpec.parse(node.params["loras"]).all{File(it.name).name==it.name && it.name !in listOf(".","..")})
        }
    }
    private suspend fun tick(s:StudioLink) {
        val w=vm.canvas.workflow
        val previous=state
        val revision=previous.optString("rev")
        val poll=JSONObject().put("op","poll").put("known",revision).put("report",report(s,w))
        val fresh=call(s,poll)
        if(fresh.getString("rev")==revision)for(k in listOf("workflow","history"))
            if(!fresh.has(k))fresh.put(k,previous.opt(k))
        state=fresh
        s.compute=StudioCompute.read(fresh)
        s.assistJob=if(fresh.active() && fresh.optInt("executor",-1)==1-actor &&
            fresh.optString("phase")=="Running" && !vm.busy && !conflict)fresh.optString("job") else ""
        val rev=fresh.getString("rev")
        val flow=fresh.optJSONObject("workflow")
        val incoming=flow?.toString().orEmpty()
        status=if(fresh.optBoolean("online"))"Connected" else "Waiting for peer"
        val action=queue.tryReceive().getOrNull()
        val op=action?.op
        if(action!=null && (action.revision!=rev || System.nanoTime()-action.at>30_000_000_000L)) {
            status="Project changed · review before retrying"
            return
        }
        if(op=="start" && !active)startAfterSync=action
        startAfterSync?.let {
            if(it.canvas!=vm.canvas.workflow || System.nanoTime()-it.at>30_000_000_000L) {
                startAfterSync=null
                vm.toast("Run request expired or canvas changed. Review and start again.")
            }
        }
        if(active || conflict)startAfterSync=null
        if(w!=vm.canvas.workflow)return
        if(op=="publish" && action?.canvas!=w) { vm.toast("Canvas changed before sharing. Share again to publish the latest edit.");return }
        if(op=="take" || op=="pause" || op=="resume" || op=="cancel") {
            call(s,JSONObject().put("op",op).put("rev",rev))
            return
        }
        if(active && fresh.getInt("executor")==actor && runningId==fresh.getString("job")) {
            gate?.paused=fresh.getString("phase")=="Paused"
            if(fresh.getString("phase")=="Cancelling" && render?.isActive==true)vm.cancelRun()
            finished?.let { call(s,it) }
            return
        }
        if(vm.busy)return
        val remoteChanged=incoming!=prepared
        if(remoteChanged && flow!=null)startAfterSync=null
        if(incoming.isNotEmpty() && remoteChanged && op!="publish") {
            if(baseline!=w && op!="accept" && pending!=incoming) {
                startAfterSync=null
                conflict=true
                status="Choose a canvas to share"
                return
            }
            val imported=withContext(Dispatchers.IO) {
                val loaded=workflowFromJson(s.media.map(requireNotNull(flow),false).toString())
                require(loaded.requires.isEmpty() && loaded.notes.isEmpty())
                loaded.workflow.also(::validate)
            }
            if(w!=vm.canvas.workflow || vm.busy)return
            if(w!=imported) {
                val original=w.toJson(vm.nodeTypes)
                withContext(Dispatchers.IO){atomicWrite(File(s.root,"backup-"+System.currentTimeMillis()+".json"),original)}
                if(w!=vm.canvas.workflow || vm.busy)return
                vm.openWorkflow(imported)
            }
            baseline=imported
            prepared=incoming
            pending=""
            conflict=false
        }
        if(!active && (op=="publish" || (!conflict && (flow==null || baseline!=vm.canvas.workflow)))) {
            val current=vm.canvas.workflow
            if(op!="publish" && lastLocal!=current) { lastLocal=current; return }
            validate(current)
            val json=current.toJson(vm.nodeTypes)
            val exported=withContext(Dispatchers.IO){s.media.map(JSONObject(json),true)}
            if(vm.canvas.workflow!=current || vm.busy)return
            pending=exported.toString()
            call(s,JSONObject().put("op","edit").put("rev",rev).put("workflow",exported))
            baseline=current
            prepared=pending
            conflict=false
            status="Synchronizing edits"
            return
        }
        accepted=rev
        if(active && fresh.getInt("executor")==actor && runningId!=fresh.getString("job")) {
            begin(s,fresh)
        } else if(startAfterSync?.canvas==vm.canvas.workflow && !active && !conflict && baseline==vm.canvas.workflow && revision==accepted &&
            poll.getJSONObject("report").optString("rev")==rev) {
            if(!bothCanvasesReady(fresh))return
            val requested=requireNotNull(startAfterSync).compute
            startAfterSync=null
            if(!fresh.getBoolean("online")) { vm.toast("Connect both devices to start"); return }
            val devices=fresh.getJSONArray("devices")
            if((0..1).none{devices.getJSONObject(it).optBoolean("eligible")}) {
                vm.toast("No H3 device ready. Check models, LoRAs, memory and workspace sync.")
                return
            }
            if(requested==StudioCompute.SPLIT && (direct.route==Route.BT ||
                (0..1).none{devices.getJSONObject(it).optJSONObject("rpcCapability")!=null &&
                    devices.getJSONObject(1-it).optBoolean("eligible")})) {
                vm.toast("Split needs an available CPU helper and a non-Bluetooth connection")
                return
            }
            call(s,JSONObject().put("op","start").put("rev",rev).put("compute",requested.name))
        }
    }
    private suspend fun begin(s:StudioLink,snapshot:JSONObject) {
        val id=snapshot.getString("job")
        val receipt=File(s.root,"receipt.json")
        val old=withContext(Dispatchers.IO){if(receipt.exists())JSONObject(receipt.readText()) else JSONObject()}
        val end=JSONObject().put("op","finish").put("job",id)
        if(old.optString("job")==id) {
            finished=if(old.has("status"))old else end.put("status","Interrupted")
            runningId=id
            return
        }
        if(snapshot.getString("phase")=="Cancelling") {
            preparing?.cancel()
            finished=end.put("status","Cancelled")
            runningId=id
            return
        }
        if(snapshot.getString("phase")=="Paused" || conflict || vm.canvas.workflow!=baseline)return
        val w=vm.canvas.workflow
        if(inputsReady!=id) {
            status="Checking shared inputs"
            if(preparing?.isActive!=true)preparing=scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        s.media.map(snapshot.getJSONObject("workflow"),false){ref->
                            s.media.resolve(ref){hash,offset->
                                ensureActive()
                                s.fetch(hash,offset)
                            }
                        }
                    }
                    inputsReady=id
                } catch(e:java.io.IOException) {
                    status="Waiting to resume media transfer"
                } catch(e:CancellationException) { throw e } catch(e:Exception) {
                    status=e.message ?: "Input verification failed"
                    runningId=id
                    finished=end.put("status","Failed")
                }
            }
            return
        }
        val checkState=call(s,JSONObject().put("op","poll").put("known",accepted).put("report",report(s,w)))
        if(checkState.getString("rev")!=accepted || vm.busy || vm.canvas.workflow!=w)return
        // A durable fence precedes the only invocation of Studio's existing run pipeline.
        withContext(Dispatchers.IO){atomicWrite(receipt,end.toString())}
        runningId=id
        val jobHeat=s.selectHeat(id)
        val mode=StudioCompute.read(snapshot)
        finished=null
        outputs=emptyList()
        preview=""
        lastPreview=""
        fun suitableEncode(size:Long):Boolean {
            val peerReport=state.optJSONArray("devices")?.optJSONObject(1-actor)
            val rate=s.bytesPerSecond
            return mode.media && s.live && peerReport?.optInt("assist")==StudioAssist.VERSION &&
                direct.route!=Route.BT && size in 21..StudioEncodeAssist.MAX_RAW &&
                (rate>=8L*1024*1024 || size<=64L*1024*1024)
        }
        // Keep local and remote histories separate. Remote cost depends on
        // peer and link type; exact geometry avoids optimistic extrapolation.
        fun localKey(shape:H3VideoLatent.Shape,c:H3VideoLatent.Contract)=vaeHistory.key("phone",c,shape,"local")
        fun remoteKey(shape:H3VideoLatent.Shape,c:H3VideoLatent.Contract)=
            vaeHistory.key("peer-"+s.peer+"-"+direct.route,c,shape,"remote")
        gate=StudioGate(mode=mode,referenceImages=if(mode.media) ({width,height,images ->
            val peerReport=state.optJSONArray("devices")?.optJSONObject(1-actor)
            if(!s.live || peerReport?.optInt("assist")!=StudioAssist.VERSION) null
            else try {
                withContext(Dispatchers.IO){s.referenceImages(id,width,height,images)}
            } catch(e:CancellationException){throw e} catch(_:Exception){null}
        }) else null, videoEncoder={raw,out,cancelled ->
            // Raw frames are large: avoid Bluetooth and unmeasured slow links.
            if(!suitableEncode(raw.length()))false
            else try {
                withContext(Dispatchers.IO){s.encodeRemote(id,raw,out,cancelled)}
                    .also{if(it)gate?.helperEncode=true}
            } catch(e:CancellationException){throw e} catch(_:Exception){false}
        },heat=jobHeat,cooling={jobHeat.cooling(app)},canEncode=::suitableEncode,peerVaeContract={
            val peerReport=state.optJSONArray("devices")?.optJSONObject(1-actor)
            if(mode!=StudioCompute.AUTO || !s.live || direct.route==Route.BT) null else runCatching {
                StudioVaeAssist.parseContract(requireNotNull(peerReport?.optJSONObject("vaeContract")))
            }.getOrNull()
        },chooseVae={shape,contract ->
            val peerReport=state.optJSONArray("devices")?.optJSONObject(1-actor)
            val rate=s.bytesPerSecond.takeIf{it>0} ?: peerReport?.optLong("rate") ?: 0L
            val bytes=shape.bytes+20L+shape.width.toLong()*shape.height*3*shape.frames
            val remote=vaeHistory.get(remoteKey(shape,contract))
            mode==StudioCompute.AUTO && s.live && direct.route!=Route.BT && StudioVaePolicy.remote(
                vaeHistory.get(localKey(shape,contract)),remote,bytes,rate,
                peerReport?.optInt("heat",6) ?: 6,peerReport?.optLong("ram") ?: 0L)
        },recordVae={shape,contract,mode,ms,attempted ->
            val peerReport=state.optJSONArray("devices")?.optJSONObject(1-actor)
            if(mode=="local") {
                vaeHistory.record(localKey(shape,contract),StudioVaePolicy.Sample(ms))
                if(attempted)vaeHistory.fail(remoteKey(shape,contract))
            } else if(mode=="remote") {
                gate?.helperVae=true
                val measured=s.lastVaeMeasurement
                if(measured!=null)vaeHistory.record(remoteKey(shape,contract),measured.copy(millis=ms))
                else vaeHistory.record(remoteKey(shape,contract),StudioVaePolicy.Sample(ms,
                    peerReport?.optLong("ram") ?: 0L,
                    (peerReport?.optInt("heat") ?: 0).coerceIn(0,6),rate=s.bytesPerSecond))
            }
        },decodeVae={latent,out,shape,contract,cancelled ->
            val peerReport=state.optJSONArray("devices")?.optJSONObject(1-actor)
            val peerContract=runCatching {
                StudioVaeAssist.parseContract(requireNotNull(peerReport?.optJSONObject("vaeContract")))
            }.getOrNull()
            if(mode!=StudioCompute.AUTO || !s.live || direct.route==Route.BT || peerContract!=contract || cancelled())false
            else try {
                withContext(Dispatchers.IO){s.decodeRemote(id,latent,out,shape,contract,cancelled)}
            } catch(e:CancellationException){throw e} catch(_:Exception){false}
        })
        render=scope.launch {
            val start=android.os.SystemClock.elapsedRealtime()
            try {
                check(!vm.busy && vm.canvas.workflow==w)
                check(vm.runCanvas()==null)
                val job=vm.runJobNow()
                job?.join()
                check(job?.isCancelled!=true && vm.runError==null && outputs.isNotEmpty()) {
                    vm.runError?.toString()?.take(240) ?: "Render did not produce an output"
                }
                end.put("renderMs",android.os.SystemClock.elapsedRealtime()-start)
                val files=outputs
                val media=withContext(Dispatchers.IO) {
                    JSONArray().apply { for(file in files.distinct())put(s.media.keep(file)) }
                }
                times.edit().putLong(shape(w),android.os.SystemClock.elapsedRealtime()-start).apply()
                end.put("status","Completed").put("media",media)
            } catch(e:Exception) {
                end.put("status","Failed").put("failure",e.message?.take(240) ?: e.javaClass.simpleName)
            } finally {
                end.put("generationMs",gate?.generationMs).put("encodeMs",gate?.encodeMs)
                    .put("coolingMs",jobHeat.coolingMs())
                end.put("helperRefs",gate?.helperRefs==true)
                    .put("helperEncode",gate?.helperEncode==true)
                    .put("helperVae",gate?.helperVae==true)
                gate=null
                render=null
                finished=end
                withContext(NonCancellable+Dispatchers.IO){atomicWrite(receipt,end.toString())}
            }
        }
    }
    fun poster(id:String,png:()->ByteArray?) {
        if(gate==null || lastPreview==id)return
        lastPreview=id
        val stamp=runningId
        scope.launch {
            val encoded=withContext(Dispatchers.Default) {
                runCatching {
                    val data=requireNotNull(png())
                    val image=android.graphics.BitmapFactory.decodeByteArray(data,0,data.size)
                    val scale=256.0/maxOf(image.width,image.height)
                    val thumb=android.graphics.Bitmap.createScaledBitmap(image,(image.width*scale).toInt().coerceAtLeast(1),
                        (image.height*scale).toInt().coerceAtLeast(1),true)
                    val buf=java.io.ByteArrayOutputStream()
                    thumb.compress(android.graphics.Bitmap.CompressFormat.JPEG,75,buf)
                    android.util.Base64.encodeToString(buf.toByteArray(),android.util.Base64.NO_WRAP)
                }.getOrNull()
            }
            if(stamp==runningId && encoded!=null)preview=encoded
        }
    }
    fun export(ref:String,destination:Uri) {
        val s=link ?: return
        if(transfer?.isActive==true)return
        transfer=scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val path=s.media.resolve(ref,s::fetch)
                    requireNotNull(app.contentResolver.openOutputStream(destination)).use { out->
                        File(path).inputStream().use{it.copyTo(out)}
                    }
                }
            }.onSuccess{vm.toast("Studio video saved")}
                .onFailure{vm.toast("Transfer interrupted. Save again to resume.")}
        }
    }
}
