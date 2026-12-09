package com.abrah.nightmare.bridge

internal object BridgeAllocatorSmoke {
    @JvmStatic fun main(args:Array<String>) {
        val a=BridgeAdaptiveAllocator()
        val local=BridgeAdaptiveAllocator.Lane.LOCAL
        val remote=BridgeAdaptiveAllocator.Lane.REMOTE
        val slow=BridgeAdaptiveAllocator()
        check(slow.overlapWaitMillis()==100L)
        slow.observe(local,2_000_000_000L)
        check(slow.overlapWaitMillis()==1500L)
        val verySlow=BridgeAdaptiveAllocator()
        verySlow.observe(local,20_000_000_000L)
        check(verySlow.overlapWaitMillis()==5000L)
        repeat(2){check(a.choose(true)==local);a.observe(local,100_000_000)}
        repeat(2){check(a.choose(true)==remote);a.observe(remote,40_000_000)}
        check(a.choose(true)==remote)
        check(a.choose(false)==local)
        repeat(10){a.observe(remote,200_000_000)}
        check(a.choose(true)==local)
        a.disableRemote()
        repeat(50){check(a.choose(true)==local)}
        check(a.summary().contains("remote_blocked=true"))
        println("Adaptive allocation and fallback tests passed")
    }
}
