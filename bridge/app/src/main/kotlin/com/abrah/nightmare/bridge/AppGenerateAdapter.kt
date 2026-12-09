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
 * Host supplies the already verified fingerprint and exclusive execution lease. */
internal class AppGenerateAdapter(
    private val context:Context,
    private val kind:BridgeGenerateJob.Kind,
    private val fingerprintFor:(String)->String?,
    private val exclusiveRun:((()->ByteArray)->ByteArray)
):BridgePeer.Adapter {
    override val id=kind.adapterId
    override fun execute(input:ByteArray):ByteArray {
        val r=BridgeGenerateJob.decode(input)
        require(r.kind==kind)
        return exclusiveRun {
            check(!Thread.currentThread().isInterrupted)
            require(fingerprintFor(r.modelId)==r.fingerprint) { "Unverified or mismatched model/runtime" }
            val spec=requireNotNull(ModelCatalog.byId(r.modelId))
            require(spec.installed(context)) { "Model is not installed" }
            require(!spec.matte)
            // No implicit LoRA selection from embedded prompt markup.
            require(!r.prompt.contains("<lora:",ignoreCase=true) && !r.negative.contains("<lora:",ignoreCase=true))
            val params=mapOf("seed" to r.seed.toString(),"width" to r.width.toString(),"height" to r.height.toString())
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
                        mapOf("prompt" to Source("prompt")))
                }
            }
            // Fixed built-in recipe; no output node (would publish to worker gallery).
            val graph=Graph(listOf(Node("prompt","core.prompt",mapOf("prompt" to r.prompt,"negative" to r.negative)),sample))
            val ops=HarnessOps(context.applicationContext,object:HarnessOps.Sink {
                override fun say(text:String,bad:Boolean) { /* no prompt or output logging */ }
            })
            val output=runBlocking {
                check(ops.ensureBackendFor(graph)){"Backend refused requested job"}
                val result=ops.runWorkflow(Workflow(graph,emptyMap()))
                check(result.error==null){"Generation failed"}
                requireNotNull(result.outputs["generate"])
            }
            check(!Thread.currentThread().isInterrupted)
            val bytes=when(kind) {
                BridgeGenerateJob.Kind.IMAGE -> {
                    val image=output as Value.Image
                    require(image.w==r.width && image.h==r.height){"Output dimensions differ"}
                    requireNotNull(ops.images.png(image.id))
                }
                BridgeGenerateJob.Kind.VIDEO -> {
                    val clip=output as Value.Video
                    require(clip.w==r.width && clip.h==r.height && clip.frames==WanVideoNode.FPS*r.seconds+1)
                    val file=File(clip.path)
                    require(file.isFile && file.length() in 12L..BridgeWire.MAX_PAYLOAD.toLong()) {
                        "Clip exceeds bounded transport; streaming is required"
                    }
                    file.readBytes()
                }
            }
            require(BridgeGenerateJob.validResult(kind,bytes))
            bytes
        }
    }
}
