package com.abrah.nightmare.bridge

import android.content.Context
import java.io.File
import java.net.InetSocketAddress

/** Called only from an explicit submission in the controller UI. The peer
 * sees no prompt or image during eligibility checks. Do not retry elsewhere
 * after a job has been submitted: denial/cancellation must remain final. */
internal object AppGenerationDispatch {
    fun run(context:Context,address:InetSocketAddress?,request:BridgeGenerateJob.Request,
        cancellation:BridgeStreamSession.Cancellation,progress:(String)->Unit):File {
        progress("Checking eligible generation devices")
        cancellation.attachLocalThread()
        try {
            val q=BridgeGenerationAllocation.query(request)
            val local=AppGenerationSafety(context.applicationContext).offer(q)
            check(!cancellation.cancelled)
            val controller=AndroidBridgeController(AndroidBridgeIdentity(context))
            val remote=address?.let {
                runCatching{controller.generationOffer(it,q,cancellation)}.getOrNull()
            }
            check(!cancellation.cancelled)
            val selected=BridgeGenerationAllocation.choose(local,remote)
                ?: error("Neither device is eligible: check installed models, memory, thermal state and tablet approval mode")
            return when(selected) {
                BridgeGenerationAllocation.Lane.PHONE -> {
                    progress("Selected phone: compatible model and estimated memory headroom")
                    val adapter=AppGenerateAdapter(context.applicationContext,request.kind,BridgeGenerationPermit(),{null})
                    adapter.executeLocal(request,progress)
                }
                BridgeGenerationAllocation.Lane.TABLET -> {
                    progress("Selected tablet: compatible model and estimated memory headroom")
                    val dir=File(context.cacheDir,"duo-received").apply{mkdirs()}
                    controller.generate(requireNotNull(address),request,dir,cancellation,progress)
                }
            }
        } finally {
            cancellation.detachLocalThread()
            if(cancellation.cancelled)Thread.interrupted()
        }
    }
}
