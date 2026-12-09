package com.abrah.nightmare.bridge

import android.content.Context
import java.io.File
import java.net.InetSocketAddress

/** Called only from an explicit submission in the controller UI. The peer
 * sees no prompt or image during eligibility checks. Do not retry elsewhere
 * after a job has been submitted: denial/cancellation must remain final. */
internal object AppGenerationDispatch {
    private val timings=BridgeGenerationTimings()
    fun run(context:Context,address:InetSocketAddress?,request:BridgeGenerateJob.Request,
        cancellation:BridgeStreamSession.Cancellation,progress:(String)->Unit):File {
        progress("Checking eligible generation devices")
        cancellation.attachLocalThread()
        try {
            val q=BridgeGenerationAllocation.query(request)
            val local=AppGenerationSafety(context.applicationContext).offer(q)
            check(!cancellation.cancelled)
            val identity=AndroidBridgeIdentity(context)
            val peerPin=if(address!=null)identity.pairedPin()?.let(BridgePairing::format) else null
            val controller=AndroidBridgeController(identity)
            val remote=address?.let {
                runCatching{controller.generationOffer(it,q,cancellation)}.getOrNull()
            }
            check(!cancellation.cancelled)
            val key=BridgeGenerationTimings.Key(q,peerPin,request.referencePng!=null)
            val selected=timings.select(key,local,remote)
                ?: error("Neither device is eligible: check installed models, memory, thermal state and tablet approval mode")
            val started=System.nanoTime()
            val output=when(selected) {
                BridgeGenerationAllocation.Lane.PHONE -> {
                    progress("Selected phone: eligibility and available performance measurements")
                    val adapter=AppGenerateAdapter(context.applicationContext,request.kind,BridgeGenerationPermit(),{null})
                    adapter.executeLocal(request,progress)
                }
                BridgeGenerationAllocation.Lane.TABLET -> {
                    progress("Selected tablet: eligibility and available performance measurements")
                    val dir=File(context.cacheDir,"duo-received").apply{mkdirs()}
                    controller.generate(requireNotNull(address),request,dir,cancellation,progress)
                }
            }
            if(!cancellation.cancelled && output.isFile && output.length()>0 &&
                (address==null || identity.pairedPin()?.let(BridgePairing::format)==peerPin)) {
                timings.record(key,selected,System.nanoTime()-started)
            }
            return output
        } finally {
            cancellation.detachLocalThread()
            if(cancellation.cancelled)Thread.interrupted()
        }
    }
}
