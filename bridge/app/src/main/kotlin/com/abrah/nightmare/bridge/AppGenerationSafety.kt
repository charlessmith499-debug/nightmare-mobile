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
 * no shared/donor weights, imports or implicit LoRA. Exact device runtime match
 * is intentionally restrictive until cross-backend equivalence is measured. */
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
        val runtime=BackendProcess.runtimeDir(context)
        entries.addAll(BridgeModelManifest.files(runtime,"runtime"))
        val exe=File(context.applicationInfo.nativeLibraryDir,BackendProcess.EXECUTABLE)
        entries.add(BridgeModelManifest.Entry("native/backend",exe))
        if(spec.isDit)require(DitEngine.file(context).isFile)
        // Exclude user embeddings and other external runtime inputs rather than
        // silently allow a worker's independent personalization.
        require(BackendProcess.embeddingsDir(context).listFiles().isNullOrEmpty())
        val caps=DeviceProbe.caps()
        BridgeModelManifest.fingerprint(listOf(BuildConfig.VERSION_NAME,spec.id,spec.backendType,
            caps.arch.toString(),Build.SUPPORTED_ABIS.joinToString(",")),entries)
    } catch(e:Exception) { null }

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
