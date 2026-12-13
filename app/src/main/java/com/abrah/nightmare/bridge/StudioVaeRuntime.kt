package com.abrah.nightmare.bridge

import android.app.ActivityManager
import android.content.Context
import android.os.PowerManager
import com.abrah.nightmare.ModelCatalog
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
    private var cached:Pair<List<Stamp>,Installed>?=null
    private var gpuProbe:Pair<Stamp,Boolean>?=null
    private fun stamp(f:File)=Stamp(f.canonicalPath,f.length(),f.lastModified())

    companion object {
        const val WEIGHT_BYTES=2_936_962_688L
        const val MIN_AVAILABLE=4608L*1024*1024
        const val MAX_RAW=512L*1024*1024
        private const val MANIFEST="h3-vae-runtime/manifest.txt"
    }

    fun hasHeadroom():Boolean {
        val info=ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
        return !info.lowMemory && info.availMem>=MIN_AVAILABLE &&
            context.getSystemService(PowerManager::class.java).currentThermalStatus<3
    }

    @Synchronized fun installed(requiredWeights:File?=null):Installed? = runCatching {
        // v1 <shared-source SHA256> <ARM64 executable SHA256>
        val m=context.assets.open(MANIFEST).bufferedReader().use{it.readText()}.trim().split(Regex("\\s+"))
        require(m.size==3 && m[0]=="v1" && m.drop(1).all{it.matches(Regex("[0-9a-f]{64}"))})
        val executable=File(context.applicationInfo.nativeLibraryDir,"libstudio_h3_vae.so")
        require(executable.isFile && executable.canExecute())
        val specs=listOf(ModelCatalog.MINIMAX_H3,ModelCatalog.MINIMAX_H3_REF)
        val weights=requiredWeights ?: specs.flatMap{listOf(File(it.ownDir(context),"vae.gguf"),File(it.dir(context),"vae.gguf"))}
            .firstOrNull{it.isFile && it.length()==WEIGHT_BYTES} ?: error("Matching H3 video VAE not installed")
        require(weights.isFile && weights.length()==WEIGHT_BYTES)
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
        require(!raw.exists() && hasHeadroom() && !cancelled())
        require(20L+shape.width.toLong()*shape.height*3*shape.frames<=MAX_RAW)
        val deadline=System.nanoTime()+15L*60*1_000_000_000
        val gpu=installed.vulkanExecutable
        if(gpu!=null && gpuReady(gpu,requireNotNull(raw.parentFile),cancelled) && hasHeadroom() && !cancelled()) {
            val success=runCatching {
                decodeAttempt(installed,gpu,"Vulkan0",latent,raw,shape,cancelled,
                    minOf(deadline,System.nanoTime()+5L*60*1_000_000_000))
            }.isSuccess
            if(success)return
            synchronized(this){gpuProbe=stamp(gpu) to false}
        }
        check(!cancelled() && hasHeadroom() && System.nanoTime()<deadline)
        decodeAttempt(installed,installed.executable,"CPU",latent,raw,shape,cancelled,deadline)
    }

    private fun decodeAttempt(installed:Installed,binary:File,backend:String,latent:File,raw:File,
                              shape:H3VideoLatent.Shape,cancelled:()->Boolean,deadline:Long) {
        val log=File(raw.parentFile,"decoder.log")
        val process=ProcessBuilder(binary.absolutePath,installed.weights.absolutePath,
            latent.absolutePath,raw.absolutePath,backend,"4","3.0")
            .redirectErrorStream(true).redirectOutput(log).start()
        var ok=false
        try {
            while(!process.waitFor(250,TimeUnit.MILLISECONDS)) {
                check(!cancelled() && System.nanoTime()<deadline){"H3 VAE cancelled or timed out"}
                check(log.length()<4L*1024*1024){"H3 VAE log limit"}
                check(raw.length()<=MAX_RAW){"H3 VAE output limit"}
                // The initial headroom requirement is not reapplied after
                // allocating weights: actual Android low-memory/heat signals
                // determine whether the running stage needs to stop.
                val info=ActivityManager.MemoryInfo()
                context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
                check(!info.lowMemory && info.availMem>384L*1024*1024 &&
                    context.getSystemService(PowerManager::class.java).currentThermalStatus<3){"H3 VAE resource limit"}
            }
            check(process.exitValue()==0 && !cancelled()){"H3 VAE process failed"}
            check(StudioEncodeAssist.inspect(raw)==StudioEncodeAssist.Shape(shape.width,shape.height,shape.frames,shape.fps))
            ok=true
        } finally {
            if(process.isAlive) {
                process.destroy()
                if(!process.waitFor(2,TimeUnit.SECONDS)) {
                    process.destroyForcibly()
                    check(process.waitFor(2,TimeUnit.SECONDS)){"Decoder process did not stop"}
                }
            }
            log.delete()
            if(!ok)raw.delete()
        }
    }
}
