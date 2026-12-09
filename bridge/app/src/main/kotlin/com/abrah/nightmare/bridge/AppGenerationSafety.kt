package com.abrah.nightmare.bridge

import android.content.Context
import android.app.ActivityManager
import android.os.Build
import android.os.PowerManager
import com.abrah.nightmare.BackendIdle
import com.abrah.nightmare.BackendProcess
import com.abrah.nightmare.BuildConfig
import com.abrah.nightmare.DeviceProbe
import com.abrah.nightmare.DitEngine
import com.abrah.nightmare.ModelCatalog
import com.abrah.nightmare.RunLock
import java.io.File

/** Conservative first supported configuration: self-contained built-in packages,
 * no shared/donor weights, imports or implicit LoRA. Exact model bytes are required; whole-job execution may use a different
 * supported device runtime. This does not authorize tensor interchange. */
internal class AppGenerationSafety(private val context:Context) {
    fun fingerprintFor(modelId:String):String? = try {
        val spec=ModelCatalog.byId(modelId) ?: error("Unknown model")
        require(!spec.isCustom && !spec.matte && spec.ownLora==null && spec.partsFrom==null)
        require(!spec.isDit || spec.ownDitParts)
        require(spec.installed(context))
        val root=spec.dir(context).canonicalFile
        require(root.isDirectory)
        val active=spec.active
        if(active.isNotEmpty()) {
            for(part in active) {
                val f=File(root,part.name)
                require(f.isFile && f.length()==part.bytes && f.canonicalPath.startsWith(root.path+File.separator))
            }
        } else {
            require(spec.requiredFiles.isNotEmpty() && spec.requiredFiles.all{File(root,it).isFile})
        }
        val entries=BridgeModelManifest.files(root,"model").toMutableList()
        require(!File(root,"custom-dit").exists())
        // Whole jobs exchange media, not device-native tensors. The logical
        // model contract must match; each worker validates its OWN runtime.
        require(BackendProcess.embeddingsDir(context).listFiles().isNullOrEmpty())
        BridgeModelManifest.fingerprint(listOf("duo-whole-job-v2",BuildConfig.VERSION_NAME,
            spec.id,spec.family.name,spec.backendType),entries)
    } catch(e:Exception) { null }

    /** Validate the actual worker's installed executable and device support.
     * This runtime identity is deliberately NOT compared to the controller's
     * chipset-specific binary; it is recorded locally for diagnostics only. */
    fun workerRuntimeFingerprint(modelId:String):String {
        val spec=requireNotNull(ModelCatalog.byId(modelId))
        val caps=DeviceProbe.caps()
        require(!spec.chipBlocked(caps)){"Worker chipset is unsupported for this model"}
        require(spec.installed(context))
        val exe=File(context.applicationInfo.nativeLibraryDir,BackendProcess.EXECUTABLE)
        require(exe.isFile && exe.length()>0)
        val entries=mutableListOf(BridgeModelManifest.Entry("native/backend",exe))
        if(spec.isDit) {
            require(DitEngine.isInstalled(context)){"Compatible worker DiT engine is not installed"}
            entries.add(BridgeModelManifest.Entry("runtime/dit-engine",DitEngine.file(context)))
        }
        return BridgeModelManifest.fingerprint(listOf("duo-worker-runtime-v1",BuildConfig.VERSION_NAME,
            spec.id,spec.backendType,caps.arch.toString(),Build.SUPPORTED_ABIS.joinToString(",")),entries)
    }

    fun offer(q:BridgeGenerationAllocation.Query):BridgeGenerationAllocation.Offer {
        val spec=ModelCatalog.byId(q.model)
        val compatible=spec!=null && fingerprintFor(q.model)==q.fingerprint &&
            (q.kind!=BridgeGenerateJob.Kind.VIDEO ||
                (q.model==ModelCatalog.WAN22.id && q.steps==spec.steps &&
                    q.width>=com.abrah.nightmare.npu.WanVideoNode.MIN_SIDE &&
                    q.height>=com.abrah.nightmare.npu.WanVideoNode.MIN_SIDE))
        val runtime=compatible && runCatching{workerRuntimeFingerprint(q.model)}.isSuccess
        // Conservative estimate, not a measured peak or NPU memory guarantee.
        val loaded=if(spec!=null)runCatching{spec.loadedBytes(context)}.getOrDefault(Long.MAX_VALUE/4) else Long.MAX_VALUE/4
        val need=BridgeGenerationAllocation.requiredMiB(loaded.takeIf{it>0} ?: Long.MAX_VALUE/4)
        // Hashing multi-GB weights takes time; sample resources AFTER that work.
        val am=context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memory=ActivityManager.MemoryInfo().also{am.getMemoryInfo(it)}
        val pm=context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return BridgeGenerationAllocation.Offer(compatible,memory.availMem/1048576L,need,
            !memory.lowMemory && Build.VERSION.SDK_INT>=29 && pm.currentThermalStatus<PowerManager.THERMAL_STATUS_SEVERE,
            RunLock.heldBy==null,runtime,context.cacheDir.usableSpace/1048576L)
    }
    fun preflightAdapter():BridgePeer.Adapter=object:BridgePeer.Adapter {
        override val id=BridgeGenerationAllocation.ADAPTER
        override fun execute(input:ByteArray):ByteArray {
            val q=BridgeGenerationAllocation.decode(input)
            val o=offer(q)
            return BridgeGenerationAllocation.encodeOffer(o.copy(runtimeReady=o.runtimeReady && AndroidGenerationApproval.armed))
        }
    }

    fun assertReadyForModel(modelId:String) {
        val spec=requireNotNull(ModelCatalog.byId(modelId))
        val need=BridgeGenerationAllocation.requiredMiB(spec.loadedBytes(context))
        val am=context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memory=ActivityManager.MemoryInfo().also{am.getMemoryInfo(it)}
        val pm=context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val thermal=!memory.lowMemory && Build.VERSION.SDK_INT>=29 &&
            pm.currentThermalStatus<PowerManager.THERMAL_STATUS_SEVERE
        require(BridgeGenerationAllocation.resourcesReady(memory.availMem/1048576L,need,thermal,
            context.cacheDir.usableSpace/1048576L)) {
            "Device resources changed: require approximately $need MiB available RAM, safe temperature and 1 GiB free working storage"
        }
    }
    fun <T> exclusiveRun(block:()->T):T {
        val owner="duo-remote-generation"
        check(RunLock.tryAcquire(owner)) { "Local backend is busy" }
        var idleHeld=false
        var executing=false
        var success=false
        try {
            BackendIdle.begin();idleHeld=true
            val am=context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val memory=ActivityManager.MemoryInfo().also{am.getMemoryInfo(it)}
            val pm=context.getSystemService(Context.POWER_SERVICE) as PowerManager
            require(!memory.lowMemory && memory.availMem>=2048L*1024*1024)
            require(Build.VERSION.SDK_INT>=29 && pm.currentThermalStatus<PowerManager.THERMAL_STATUS_SEVERE)
            executing=true
            return block().also { success=true }
        } finally {
            // On an interrupted remote render, reclaim its backend before
            // relinquishing ownership. Native stop/cancel still needs device tests.
            try {
                if(executing && (!success || Thread.currentThread().isInterrupted)) {
                    val wasInterrupted=Thread.interrupted()
                    try { BackendProcess.stop() } finally { if(wasInterrupted)Thread.currentThread().interrupt() }
                }
            } finally {
                try { if(idleHeld)BackendIdle.end() } finally { RunLock.release(owner) }
            }
        }
    }
}
