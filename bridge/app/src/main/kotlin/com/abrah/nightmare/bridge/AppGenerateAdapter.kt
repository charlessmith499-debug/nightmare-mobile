package com.abrah.nightmare.bridge

import android.content.Context
import com.abrah.nightmare.Graph
import com.abrah.nightmare.Node
import com.abrah.nightmare.Source
import com.abrah.nightmare.Value
import com.abrah.nightmare.HarnessOps
import com.abrah.nightmare.ModelCatalog
import com.abrah.nightmare.SdSampler
import com.abrah.nightmare.canvas.Workflow
import com.abrah.nightmare.npu.WanVideoNode
import java.io.File
import kotlinx.coroutines.runBlocking

/** Experimental whole-job implementation. Do not register with the worker
 * until a shared local/remote backend ownership gate, exact model manifest,
 * runtime capability checks and cancellation/large-artifact transport exist.
 * Uses the existing app RunLock and exact installed-artifact fingerprint. */
internal class AppGenerateAdapter(
    private val context:Context,
    private val kind:BridgeGenerateJob.Kind,
    private val permit:BridgeGenerationPermit,
    private val pairedPin:()->ByteArray?
):BridgeStreamSession.Adapter {
    private val safety=AppGenerationSafety(context.applicationContext)
    override val id=kind.adapterId
    override fun executeFile(input:ByteArray):File = executeFile(input){}
    override fun executeFile(input:ByteArray,progress:(String)->Unit):File = render(BridgeGenerateJob.decode(input),true,progress)
    fun executeLocal(r:BridgeGenerateJob.Request,progress:(String)->Unit):File = render(r,false,progress)
    private fun render(r:BridgeGenerateJob.Request,remote:Boolean,progress:(String)->Unit):File {
        BridgeGenerateJob.encode(r)
        require(r.kind==kind)
        r.referencePng?.let { png ->
            val b=android.graphics.BitmapFactory.Options().apply{inJustDecodeBounds=true}
            android.graphics.BitmapFactory.decodeByteArray(png,0,png.size,b)
            require(b.outMimeType=="image/png" && BridgeImageResize.validSize(b.outWidth,b.outHeight))
            require(b.outWidth.toLong()*r.height==b.outHeight.toLong()*r.width) {
                "Reference and output aspect ratios must match"
            }
        }
        if(remote) {
            val peer=requireNotNull(pairedPin())
            progress("Waiting for tablet approval")
            require(AndroidGenerationApproval.approveExact(peer,r)) { "Local approval denied or expired" }
            require(permit.consume(peer,r)) { "Local approval required for this exact generation job" }
        }
        check(!Thread.currentThread().isInterrupted)
        progress("Checking model and runtime compatibility")
        return safety.exclusiveRun {
            check(!Thread.currentThread().isInterrupted)
            require(safety.fingerprintFor(r.modelId)==r.fingerprint) { "Unverified or mismatched model bytes" }
            val runtime=safety.workerRuntimeFingerprint(r.modelId)
            android.util.Log.i("DuoBridge","Verified worker runtime: "+runtime)
            val spec=requireNotNull(ModelCatalog.byId(r.modelId))
            require(spec.installed(context)) { "Model is not installed" }
            require(!spec.matte)
            // No implicit LoRA selection from embedded prompt markup.
            require(!r.prompt.contains("<lora:",ignoreCase=true) && !r.negative.contains("<lora:",ignoreCase=true))
            val params=mapOf("seed" to r.seed.toString(),"width" to r.width.toString(),"height" to r.height.toString())
            val reference=r.referencePng?.let { png ->
                val dir=File(context.cacheDir,"duo-generation-input").apply{mkdirs()}
                File.createTempFile("reference-",".png",dir).also { f ->
                    try { f.writeBytes(png) } catch(e:Throwable){f.delete();throw e}
                }
            }
            try {
            val sample=when(kind) {
                BridgeGenerateJob.Kind.IMAGE -> {
                    require(ModelCatalog.all.any{it.id==spec.id})
                    Node("generate",SdSampler.typeFor(spec.family,false),params+mapOf(
                        "model" to spec.id,"steps" to r.steps.toString()),mapOf("prompt" to Source("prompt")))
                }
                BridgeGenerateJob.Kind.VIDEO -> {
                    require(spec.id==ModelCatalog.WAN22.id && r.steps==spec.steps)
                    require(r.width>=WanVideoNode.MIN_SIDE && r.height>=WanVideoNode.MIN_SIDE)
                    Node("generate",WanVideoNode.name,params+("seconds" to r.seconds.toString()),
                        mapOf("prompt" to Source("prompt")) + if(reference!=null)mapOf("image" to Source("reference"))else emptyMap())
                }
            }
            // Fixed built-in recipe; no output node (would publish to worker gallery).
            val graph=Graph(listOf(Node("prompt","core.prompt",mapOf("prompt" to r.prompt,"negative" to r.negative)))+
                listOfNotNull(reference?.let{Node("reference","core.image",mapOf("uri" to it.absolutePath))})+sample)
            val ops=HarnessOps(context.applicationContext,object:HarnessOps.Sink {
                override fun say(text:String,bad:Boolean) { /* no prompt or output logging */ }
            })
            safety.assertReadyForModel(r.modelId)
            progress("Preparing generation backend")
            val output=runBlocking {
                check(ops.ensureBackendFor(graph)){"Backend refused requested job"}
                progress("Generating on worker")
                val result=ops.runWorkflow(Workflow(graph,emptyMap()),
                    onProgress={id,step,total->
                        if(id=="generate" && total>0 && step in 0..total)
                            progress("Inference: "+step+"/"+total+" ("+(100L*step/total)+"% of current phase)")
                    },
                    onPhase={id,phase->
                        if(id=="generate" && !phase.isNullOrBlank())
                            progress("Inference phase: "+phase.filter{it.isLetterOrDigit() || it in " _-./:"}.take(100))
                    })
                check(result.error==null){"Generation failed"}
                requireNotNull(result.outputs["generate"])
            }
            check(!Thread.currentThread().isInterrupted)
            progress("Validating generated media")
            val dir=File(context.cacheDir,"duo-stream-results").apply{mkdirs()}
            val target=File.createTempFile("duo-render-",".part",dir)
            try {
                when(kind) {
                    BridgeGenerateJob.Kind.IMAGE -> {
                        val image=output as Value.Image
                        require(image.w==r.width && image.h==r.height){"Output dimensions differ"}
                        val png=requireNotNull(ops.images.png(image.id))
                        require(BridgeGenerateJob.validResult(kind,png))
                        target.writeBytes(png)
                    }
                    BridgeGenerateJob.Kind.VIDEO -> {
                        val clip=output as Value.Video
                        require(clip.w==r.width && clip.h==r.height && clip.frames==WanVideoNode.FPS*r.seconds+1)
                        val file=File(clip.path)
                        require(file.isFile && file.length() in 12L..BridgeArtifactStream.MAX_BYTES)
                        require(dir.usableSpace>=file.length()+16L*1024*1024)
                        file.inputStream().buffered().use { input ->
                            val header=ByteArray(8)
                            java.io.DataInputStream(input).readFully(header)
                            require(header.copyOfRange(4,8).contentEquals(byteArrayOf(102,116,121,112)))
                            target.outputStream().buffered().use { out ->
                                out.write(header)
                                val buf=ByteArray(BridgeArtifactStream.CHUNK)
                                var count=8L
                                while(true) {
                                    check(!Thread.currentThread().isInterrupted)
                                    val n=input.read(buf)
                                    if(n<0)break
                                    count+=n;require(count<=BridgeArtifactStream.MAX_BYTES)
                                    out.write(buf,0,n)
                                }
                                require(count==file.length())
                            }
                        }
                    }
                }
                check(!Thread.currentThread().isInterrupted)
                target
            } catch(e:Throwable) { target.delete();throw e }
            } finally { reference?.delete() }
        }
    }
}
