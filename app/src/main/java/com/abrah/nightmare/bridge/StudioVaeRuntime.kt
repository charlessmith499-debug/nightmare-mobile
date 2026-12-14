package com.abrah.nightmare.bridge

import android.app.ActivityManager
import android.content.Context
import android.os.PowerManager
import java.io.File
import java.util.concurrent.TimeUnit

/** Experimental binary must be installed by a signed APK, never by a peer.
 * A manifest is deliberately absent from ordinary Studio builds.
 * Contract ID fingerprints the shared native source/latent semantics, not the
 * different CPU and Qualcomm executable binaries.
 */
internal class StudioVaeRuntime(private val context:Context) {
    data class Installed(val executable:File,val weights:File,val contract:H3VideoLatent.Contract,
                         val vulkanExecutable:File?=null)
    private data class Stamp(val path:String,val bytes:Long,val modified:Long)
    private val history=StudioVaeHistory(context)
    private val memoryProfile=context.getSharedPreferences("studio_vae_memory_profile",Context.MODE_PRIVATE)
    fun trialEnabled()=memoryProfile.getBoolean("trial_enabled",false)
    fun setTrialEnabled(enabled:Boolean){memoryProfile.edit().putBoolean("trial_enabled",enabled).apply()}
    private fun requiredMiB()=if(trialEnabled())StudioVaePolicy.TRIAL_RAM_MIB else StudioVaePolicy.STANDARD_RAM_MIB
    private fun plan(shape:H3VideoLatent.Shape):StudioVaePolicy.MemoryPlan? {
        val info=ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
        return StudioVaePolicy.memoryPlan(info.availMem/1048576,
            context.getSystemService(PowerManager::class.java).currentThermalStatus,info.lowMemory,trialEnabled(),shape)
    }
    fun accepts(shape:H3VideoLatent.Shape)=plan(shape)!=null
    private fun profileSuffix():String=memoryProfile.getString("last",null)?.let { "\nLast decoder profile: $it" }.orEmpty()
    @Volatile var lastMeasurement:StudioVaePolicy.Sample?=null
        private set
    @Volatile var lastBackend=""
        private set
    private var cached:Pair<List<Stamp>,Installed>?=null
    private var gpuProbe:Pair<Stamp,Boolean>?=null
    private fun stamp(f:File)=Stamp(f.canonicalPath,f.length(),f.lastModified())

    companion object {
        const val WEIGHT_BYTES=2_936_962_688L
        const val MIN_AVAILABLE=4608L*1024*1024
        const val MAX_RAW=512L*1024*1024
        private const val MANIFEST="h3-vae-runtime/manifest.txt"
    }

    /** Cheap readiness for the local setup panel; the bridge still verifies
     * full executable and weight hashes before advertising capability. */
    fun setupState():String {
        val m=runCatching {
            context.assets.open(MANIFEST).bufferedReader().use{it.readText()}.trim().split(Regex("\\s+"))
        }.getOrNull()
        if(m==null || m.size!=3 || m[0]!="v1" || !File(context.applicationInfo.nativeLibraryDir,"libstudio_h3_vae.so").canExecute())
            return "Decoder runtime not included in this build"
        if(StudioVaeWeights.existing(context)==null)return "H3 video VAE weights missing"
        val info=ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
        val thermal=context.getSystemService(PowerManager::class.java).currentThermalStatus
        if(info.lowMemory || info.availMem/1048576<requiredMiB() || thermal>=3) {
            val ram="${info.availMem/(1024*1024)} / ${requiredMiB()} MiB free"
            val reason=if(thermal>=3) "cooling required (thermal $thermal)" else if(info.lowMemory) "Android reports low memory" else "not enough free RAM"
            return "Weights installed; $ram; $reason"+profileSuffix()
        }
        return (if(trialEnabled())"Weights installed; experimental CPU trial ready (up to 640x384 pixels, 56 frames)" else "Weights installed; bridge will verify model and decoder hashes")+profileSuffix()
    }

    fun hasHeadroom():Boolean {
        val info=ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
        return !info.lowMemory && info.availMem/1048576>=requiredMiB() &&
            context.getSystemService(PowerManager::class.java).currentThermalStatus<3
    }

    @Synchronized fun installed(requiredWeights:File?=null):Installed? = runCatching {
        // v1 <shared-source SHA256> <ARM64 executable SHA256>
        val m=context.assets.open(MANIFEST).bufferedReader().use{it.readText()}.trim().split(Regex("\\s+"))
        require(m.size==3 && m[0]=="v1" && m.drop(1).all{it.matches(Regex("[0-9a-f]{64}"))})
        val executable=File(context.applicationInfo.nativeLibraryDir,"libstudio_h3_vae.so")
        require(executable.isFile && executable.canExecute())
        val weights=requiredWeights ?: StudioVaeWeights.existing(context) ?: error("Matching H3 video VAE not installed")
        require(StudioVaeWeights.valid(weights))
        // Optional GPU binary must have its own signed manifest with the same source contract.
        val vk=runCatching {
            val words=context.assets.open("h3-vae-runtime/vulkan-manifest.txt").bufferedReader().use{it.readText()}.trim().split(Regex("\\s+"))
            require(words.size==3 && words[0]=="v1" && words[1]==m[1] && words[2].matches(Regex("[0-9a-f]{64}")))
            val binary=File(context.applicationInfo.nativeLibraryDir,"libstudio_h3_vae_vk.so")
            require(binary.isFile && binary.canExecute())
            binary to words[2]
        }.getOrNull()
        val key=listOf(stamp(executable),stamp(weights))+listOfNotNull(vk?.first?.let(::stamp))
        cached?.takeIf{it.first==key}?.let{return it.second}
        require(fingerprint(executable.inputStream()).first==m[2])
        val weightHash=fingerprint(weights.inputStream()).first
        val gpu=vk?.let{(binary,hash)->binary.takeIf{fingerprint(it.inputStream()).first==hash}}
        require(key==listOf(stamp(executable),stamp(weights))+listOfNotNull(vk?.first?.let(::stamp))){"Decoder files changed during verification"}
        Installed(executable,weights,H3VideoLatent.Contract(m[1],weightHash),gpu).also{cached=key to it}
    }.getOrNull()

    /** GPU support is established by an isolated compute probe, not a SoC name.
     * The CPU binary remains independent of the Vulkan loader and driver.
     */
    @Synchronized private fun gpuReady(binary:File,dir:File,cancelled:()->Boolean):Boolean {
        val key=stamp(binary)
        gpuProbe?.takeIf{it.first==key}?.let{return it.second}
        val log=File(dir,"vulkan-probe.log")
        val ready=runCatching {
            val p=ProcessBuilder(binary.absolutePath,"--probe-vulkan").redirectErrorStream(true).redirectOutput(log).start()
            try {
                val deadline=System.nanoTime()+30_000_000_000L
                while(!p.waitFor(200,TimeUnit.MILLISECONDS)) {
                    check(!cancelled() && System.nanoTime()<deadline && log.length()<1024L*1024)
                }
                p.exitValue()==0 && log.length()<=1024L*1024 && log.readText().contains("STUDIO_VULKAN_SMOKE_OK")
            } finally {
                if(p.isAlive){p.destroyForcibly();p.waitFor(2,TimeUnit.SECONDS)}
                log.delete()
            }
        }.getOrDefault(false)
        if(!cancelled())gpuProbe=key to ready
        return ready
    }

    /** Isolated GPU attempt, then CPU on the same latent if resources permit. */
    fun decode(installed:Installed,latent:File,raw:File,shape:H3VideoLatent.Shape,cancelled:()->Boolean) {
        val memory=requireNotNull(plan(shape)){"Decoder memory or shape limit"}
        require(!raw.exists() && !cancelled())
        require(20L+shape.width.toLong()*shape.height*3*shape.frames<=MAX_RAW)
        val deadline=System.nanoTime()+15L*60*1_000_000_000
        lastMeasurement=null
        lastBackend=""
        fun cpuHistoryKey(plan:StudioVaePolicy.MemoryPlan)=history.key("worker",installed.contract,shape,
            if(plan.experimental)"CPU-trial-tile-${plan.tile}" else "CPU")
        val cpuKey=cpuHistoryKey(memory)
        val gpuKey=history.key("worker",installed.contract,shape,"Vulkan0")
        val gpu=installed.vulkanExecutable
        val info=ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
        val thermal=context.getSystemService(PowerManager::class.java).currentThermalStatus
        val gpuReady=!memory.experimental && gpu!=null && gpuReady(gpu,requireNotNull(raw.parentFile),cancelled)
        val choice=StudioVaePolicy.backend(history.get(cpuKey),history.get(gpuKey),gpuReady,
            info.availMem/1048576,thermal)
        if(gpu!=null && choice==StudioVaePolicy.Backend.VULKAN && hasHeadroom() && !cancelled()) {
            val result=runCatching {
                decodeAttempt(installed,gpu,"Vulkan0",latent,raw,shape,cancelled,memory,
                    minOf(deadline,System.nanoTime()+5L*60*1_000_000_000))
            }
            val measurement=result.getOrNull()
            if(measurement!=null) {
                history.record(gpuKey,measurement)
                lastMeasurement=measurement
                lastBackend="Vulkan"
                return
            }
            if(result.exceptionOrNull() is DecoderStillRunning)throw result.exceptionOrNull()!!
            if(!cancelled())history.fail(gpuKey)
        }
        check(!cancelled() && System.nanoTime()<deadline)
        val cpuMemory=requireNotNull(plan(shape)){"Decoder memory or shape limit"}
        val result=decodeAttempt(installed,installed.executable,"CPU",latent,raw,shape,cancelled,cpuMemory,deadline)
        history.record(cpuHistoryKey(cpuMemory),result)
        lastMeasurement=result
        lastBackend="CPU"
    }

    private class DecoderStillRunning:IllegalStateException("Decoder process did not stop")
    private fun decodeAttempt(installed:Installed,binary:File,backend:String,latent:File,raw:File,
                              shape:H3VideoLatent.Shape,cancelled:()->Boolean,memory:StudioVaePolicy.MemoryPlan,deadline:Long):StudioVaePolicy.Sample {
        val start=System.nanoTime()
        var minimumRam=Long.MAX_VALUE
        var peakHeat=0
        var outcome="decoder did not complete"
        fun resources():Boolean {
            val info=ActivityManager.MemoryInfo()
            context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
            val heat=context.getSystemService(PowerManager::class.java).currentThermalStatus
            minimumRam=minOf(minimumRam,info.availMem/1048576)
            peakHeat=maxOf(peakHeat,heat)
            val reserve=if(memory.experimental)StudioVaePolicy.TRIAL_RESERVE_MIB else 384L
            val reason=when {
                heat>=3 -> "thermal limit ($heat)"
                info.lowMemory -> "Android low-memory signal"
                info.availMem<=reserve*1024*1024 -> "system reserve reached (${info.availMem/1048576} MiB)"
                else -> null
            }
            if(reason!=null)outcome=reason
            return reason==null
        }
        check(resources())
        val writing=File(raw.path+".writing")
        require(!writing.exists())
        val log=File(raw.parentFile,"decoder.log")
        val builder=ProcessBuilder(binary.absolutePath,installed.weights.absolutePath,
            latent.absolutePath,raw.absolutePath,backend,"4",(memory.graphMiB/1024.0).toString())
            .redirectErrorStream(true).redirectOutput(log)
        builder.environment()["STUDIO_H3_SPATIAL_TILE"]=memory.tile.toString()
        val process=builder.start()
        var ok=false
        try {
            while(!process.waitFor(250,TimeUnit.MILLISECONDS)) {
                if(cancelled()){outcome="cancelled";error(outcome)}
                if(System.nanoTime()>=deadline){outcome="decode timeout";error(outcome)}
                if(log.length()>=4L*1024*1024){outcome="decoder log limit";error(outcome)}
                if(raw.length()>MAX_RAW || writing.length()>MAX_RAW){outcome="output size limit";error(outcome)}
                // The initial headroom requirement is not reapplied after
                // allocating weights: actual Android low-memory/heat signals
                // determine whether the running stage needs to stop.
                check(resources()){"H3 VAE resource limit"}
            }
            if(cancelled()){outcome="cancelled";error(outcome)}
            val exit=process.exitValue()
            if(exit!=0){outcome="native decoder exit $exit";error(outcome)}
            outcome="output verification failed"
            check(StudioEncodeAssist.inspect(raw)==StudioEncodeAssist.Shape(shape.width,shape.height,shape.frames,shape.fps))
            check(resources())
            ok=true
            outcome="completed"
            return StudioVaePolicy.Sample(((System.nanoTime()-start)/1_000_000).coerceAtLeast(1),minimumRam,peakHeat)
        } finally {
            if(process.isAlive) {
                process.destroy()
                if(!process.waitFor(2,TimeUnit.SECONDS)) {
                    process.destroyForcibly()
                    if(!process.waitFor(2,TimeUnit.SECONDS))throw DecoderStillRunning()
                }
            }
            // Retain only our numeric profiling markers, never arbitrary native logs.
            runCatching {
                val marker=Regex("^STUDIO_VAE_MEMORY stage=(before_weights|after_weights|after_decode) peak_rss_kib=([0-9]+)$")
                val stages=if(log.isFile && log.length()<=4L*1024*1024) log.bufferedReader().use { reader ->
                    reader.lineSequence().mapNotNull { marker.matchEntire(it) }.take(3).map { match ->
                        "${match.groupValues[1]}=${match.groupValues[2].toLong()/1024} MiB"
                    }.toList()
                } else emptyList()
                val summary="$backend tile=${memory.tile} graph=${memory.graphMiB}MiB ${shape.width}x${shape.height}/${shape.frames}f ${if(ok) "completed" else "failed: $outcome"}; "+
                    (stages+"minimum system free=${if(minimumRam==Long.MAX_VALUE) 0 else minimumRam} MiB"+"thermal=$peakHeat").joinToString("; ")
                memoryProfile.edit().putString("last",summary).apply()
                android.util.Log.i("StudioVaeMemory",summary)
            }
            log.delete()
            writing.delete()
            if(!ok)raw.delete()
        }
    }
}
