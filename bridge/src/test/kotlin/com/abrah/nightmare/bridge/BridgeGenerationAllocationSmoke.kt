package com.abrah.nightmare.bridge
internal object BridgeGenerationAllocationSmoke {
    @JvmStatic fun main(args:Array<String>) {
        val a=BridgeGenerationAllocation
        val r=BridgeGenerateJob.Request(BridgeGenerateJob.Kind.VIDEO,"wan22_ti2v_turbo","ab".repeat(32),"test","",42,512,512,4,1)
        val q=a.query(r)
        check(a.decode(a.encode(q))==q)
        val phone=BridgeGenerationAllocation.Offer(true,6000,3500,true,true,true,2048)
        val tablet=phone.copy(availableMiB=5000)
        check(a.decodeOffer(a.encodeOffer(phone))==phone)
        check(a.choose(phone,tablet)==BridgeGenerationAllocation.Lane.PHONE)
        check(a.choose(phone.copy(idle=false),tablet)==BridgeGenerationAllocation.Lane.TABLET)
        check(a.choose(phone,tablet.copy(thermalReady=false))==BridgeGenerationAllocation.Lane.PHONE)
        check(a.choose(phone.copy(availableMiB=2000),tablet.copy(availableMiB=2000))==null)
        check(a.choose(phone,tablet.copy(compatible=false))==BridgeGenerationAllocation.Lane.PHONE)
        check(a.choose(phone,tablet,20.0,10.0)==BridgeGenerationAllocation.Lane.TABLET)
        val timings=BridgeGenerationTimings(2)
        val key=BridgeGenerationTimings.Key(q,"peer-a",false)
        check(timings.select(key,phone,tablet)==BridgeGenerationAllocation.Lane.PHONE)
        timings.record(key,BridgeGenerationAllocation.Lane.PHONE,20_000_000_000)
        check(timings.select(key,phone,tablet)==BridgeGenerationAllocation.Lane.TABLET)
        check(timings.select(key,phone,tablet.copy(thermalReady=false))==BridgeGenerationAllocation.Lane.PHONE)
        timings.record(key,BridgeGenerationAllocation.Lane.TABLET,10_000_000_000)
        check(timings.select(key,phone,tablet)==BridgeGenerationAllocation.Lane.TABLET)
        check(timings.select(key.copy(peerPin="peer-b"),phone,tablet)==BridgeGenerationAllocation.Lane.PHONE)
        check(timings.select(key.copy(hasReference=true),phone,tablet)==BridgeGenerationAllocation.Lane.PHONE)
        check(timings.select(key.copy(query=q.copy(width=768)),phone,tablet)==BridgeGenerationAllocation.Lane.PHONE)
        timings.record(key.copy(peerPin="peer-b"),BridgeGenerationAllocation.Lane.PHONE,1_000_000_000)
        timings.record(key.copy(peerPin="peer-c"),BridgeGenerationAllocation.Lane.PHONE,1_000_000_000)
        check(timings.select(key,phone,tablet)==BridgeGenerationAllocation.Lane.PHONE)
        val pose=BridgeAdaptiveAllocator()
        check(!pose.shouldOverlap())
        repeat(2){pose.observe(BridgeAdaptiveAllocator.Lane.LOCAL,100_000_000)}
        check(pose.shouldOverlap())
        repeat(2){pose.observe(BridgeAdaptiveAllocator.Lane.REMOTE,120_000_000)}
        check(pose.shouldOverlap())
        pose.disableRemote();check(!pose.shouldOverlap())
        println("Generation preflight allocation and parallel pose lane selection passed")
    }
}
