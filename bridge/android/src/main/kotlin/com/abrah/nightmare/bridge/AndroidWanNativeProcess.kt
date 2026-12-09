package com.abrah.nightmare.bridge

import android.content.Context
import java.io.DataOutputStream
import java.io.File
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit

/** Experimental isolated process; not registered with the worker service.
 * No downloaded or peer-specified executable paths. Cancellation terminates the
 * child, not the app's production backend. Caller must acquire app run ownership,
 * authorize remote stages and enforce actual available RAM/thermal/storage gates. */
internal class AndroidWanNativeProcess(context:Context,private val weights:Weights,private val backend:Backend=Backend.CPU) {
    enum class Backend(val arg:String) { CPU("cpu"), VULKAN("vulkan") }
    data class Weights(val diffusion:File,val textEncoder:File,val vae:File)
    private val app=context.applicationContext
    private val executable=File(app.applicationInfo.nativeLibraryDir,"libduo_wan_stage.so")
    private val root=File(app.cacheDir,"duo-wan-native")
    fun contract():WanDecodeStage.Contract {
        require(executable.isFile && executable.canExecute())
        val entries=listOf(BridgeModelManifest.Entry("engine",executable),
            BridgeModelManifest.Entry("diffusion",weights.diffusion),
            BridgeModelManifest.Entry("text",weights.textEncoder),
            BridgeModelManifest.Entry("vae",weights.vae))
        require(entries.all{it.file.isFile && it.file.length()>0})
        return WanDecodeStage.Contract(BridgeModelManifest.fingerprint(
            listOf("duo-wan-stage-cpu-v1","35a3d48b23581d2be7c3ad95e92f34662bb5f305","wan22-ti2v-f32-ggml"),entries),16)
    }
    fun estimatedRequiredMiB(r:WanDecodeStage.Request):Long {
        val modelBytes=listOf(weights.diffusion,weights.textEncoder,weights.vae).sumOf{it.length()}
        require(modelBytes>0)
        val raw=r.width.toLong()*r.height*r.frames*3
        return BridgeGenerationAllocation.requiredMiB(Math.addExact(modelBytes,raw))
    }
    private fun run(mode:String,r:WanDecodeStage.Request,source:File?,seed:Long,prompt:String,negative:String,
        progress:(String)->Unit):File {
        require(mode=="sample" || mode=="decode")
        require(seed>0 && r.fingerprint==contract().fingerprint)
        require(!Thread.currentThread().isInterrupted)
        val p=prompt.toByteArray(Charsets.UTF_8);val n=negative.toByteArray(Charsets.UTF_8)
        require(p.size<=16384 && n.size<=16384 && !prompt.contains('\u0000') && !negative.contains('\u0000'))
        require(mode!="sample" || prompt.isNotBlank())
        require(root.isDirectory || root.mkdirs())
        val dir=File(root,java.util.UUID.randomUUID().toString()).apply{check(mkdir())}
        val output=File(dir,if(mode=="sample")"latent.bin" else "rgb.bin")
        var process:Process?=null
        var keep=false
        try {
            val args=listOf(executable.absolutePath,mode,weights.diffusion.absolutePath,weights.textEncoder.absolutePath,
                weights.vae.absolutePath,source?.absolutePath ?: "-",output.absolutePath,r.width.toString(),r.height.toString(),
                r.frames.toString(),r.fps.toString(),seed.toString(),backend.arg)
            progress("Native "+backend.name+if(mode=="sample")" sampling" else " VAE decoding")
            val child=ProcessBuilder(args).directory(dir).redirectErrorStream(true)
                .redirectOutput(File("/dev/null")).start()
            process=child
            DataOutputStream(child.outputStream).use{out->
                if(mode=="sample"){out.writeInt(p.size);out.write(p);out.writeInt(n.size);out.write(n)}
            }
            val started=System.nanoTime()
            while(!child.waitFor(250,TimeUnit.MILLISECONDS)) {
                if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Native stage cancelled")
                check(System.nanoTime()-started<TimeUnit.MINUTES.toNanos(30)){"Native stage timeout"}
            }
            check(child.exitValue()==0){"Native stage exit "+child.exitValue()}
            check(output.isFile && output.length()>0)
            keep=true
            return output
        } finally {
            process?.let{if(it.isAlive)it.destroyForcibly()}
            if(!keep)dir.deleteRecursively()
        }
    }
    /** Text-to-video proof path only: production I2V/LoRA/audio options are not routed here. */
    fun sample(request:WanDecodeStage.Request,seed:Long,prompt:String,negative:String,
        progress:(String)->Unit):Pair<File,WanDecodeStage.Request> {
        val file=run("sample",request,null,seed,prompt,negative,progress)
        try {
            val c=contract()
            val v=WanLatentArtifact.verify(file,WanDecodeStage.shape(request,c),WanDecodeStage.size(request,c))
            return file to request.copy(latentHash=v.sha256)
        } catch(e:Throwable){dispose(file);throw e}
    }
    fun decodeRaw(request:WanDecodeStage.Request,latent:File,progress:(String)->Unit):File {
        val c=contract()
        require(WanLatentArtifact.verify(latent,WanDecodeStage.shape(request,c),WanDecodeStage.size(request,c)).sha256==request.latentHash)
        val output=run("decode",request,latent,1,"","",progress)
        try {
            require(output.length()==request.width.toLong()*request.height*request.frames*3)
            return output
        } catch(e:Throwable){dispose(output);throw e}
    }
    fun dispose(file:File) {
        val parent=requireNotNull(file.parentFile)
        require(parent.parentFile?.canonicalFile==root.canonicalFile)
        parent.deleteRecursively()
    }
}
