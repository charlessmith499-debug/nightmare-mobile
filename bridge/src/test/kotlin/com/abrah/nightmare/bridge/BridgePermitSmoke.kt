package com.abrah.nightmare.bridge

internal object BridgePermitSmoke {
    @JvmStatic fun main(args:Array<String>) {
        var clock=0L
        val permits=BridgeGenerationPermit{clock}
        val peer=ByteArray(32){1}
        val other=ByteArray(32){2}
        val request=BridgeGenerateJob.Request(BridgeGenerateJob.Kind.IMAGE,"model-v1","ab".repeat(32),"a mountain","",42,512,512,4,0)
        check(!permits.consume(peer,request))
        permits.approve(peer,request)
        check(!permits.consume(other,request))
        check(!permits.consume(peer,request.copy(prompt="a forest")))
        check(!permits.consume(peer,request.copy(seed=43)))
        check(permits.consume(peer,request))
        check(!permits.consume(peer,request))
        permits.approve(peer,request,1)
        clock+=1_000_000_000L
        check(!permits.consume(peer,request))
        permits.approve(peer,request)
        permits.revoke()
        check(!permits.consume(peer,request))
        println("One-shot local generation consent tests passed")
    }
}
