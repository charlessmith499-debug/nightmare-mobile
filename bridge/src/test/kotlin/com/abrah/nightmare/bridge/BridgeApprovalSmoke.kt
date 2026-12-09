package com.abrah.nightmare.bridge

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal object BridgeApprovalSmoke {
    @JvmStatic fun main(args:Array<String>) {
        val q=BridgeApprovalQueue()
        val peer=ByteArray(32){1}
        val png=byteArrayOf(137.toByte(),80,78,71,13,10,26,10,1)
        val request=BridgeGenerateJob.Request(BridgeGenerateJob.Kind.VIDEO,"wan22_ti2v_turbo","ab".repeat(32),"a fox","",42,512,512,4,1,png)
        val round=BridgeGenerateJob.decode(BridgeGenerateJob.encode(request))
        check(round.referencePng!!.contentEquals(png))
        check(runCatching{BridgeGenerateJob.encode(request.copy(kind=BridgeGenerateJob.Kind.IMAGE,seconds=0))}.isFailure)
        val permit=BridgeGenerationPermit()
        permit.approve(peer,request)
        check(!permit.consume(peer,request.copy(referencePng=png.copyOf().apply{this[lastIndex]=2})))
        check(permit.consume(peer,round))
        check(!permit.consume(peer,round))
        check(!q.await(peer,request))
        q.enable()
        val pool=Executors.newSingleThreadExecutor()
        try {
            fun pending():BridgeApprovalQueue.Pending {
                repeat(200){q.current()?.let{return it};Thread.sleep(10)}
                error("No pending request")
            }
            val first=pool.submit<Boolean>{q.await(peer,request,5)}
            val a=pending()
            check(!q.decide(a.token+1,true));check(q.decide(a.token,true))
            check(first.get(5,TimeUnit.SECONDS))
            val second=pool.submit<Boolean>{q.await(peer,request,5)}
            val b=pending()
            check(!q.decide(a.token,true));check(q.decide(b.token,false))
            check(!second.get(5,TimeUnit.SECONDS))
            val third=pool.submit<Boolean>{q.await(peer,request,5)}
            pending();q.disable()
            check(!third.get(5,TimeUnit.SECONDS))
        } finally {q.disable();pool.shutdownNow()}
        println("Approval queue, stale decision rejection and exact reference binding passed")
    }
}
