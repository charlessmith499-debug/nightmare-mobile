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
        val done=java.util.concurrent.CompletableFuture.completedFuture(17)
        check(BridgeRemoteWait.await(done,100,{false}){error("Finished stage abandoned")}==17)
        val stalled=java.util.concurrent.CompletableFuture<Int>()
        var abandoned=0
        val timeout=runCatching{BridgeRemoteWait.await(stalled,30,{false}){abandoned++}}
        check(timeout.exceptionOrNull() is BridgeRemoteWait.Expired && abandoned==1 && stalled.isCancelled)
        val cancelled=java.util.concurrent.CompletableFuture<Int>()
        val stop=runCatching{BridgeRemoteWait.await(cancelled,100,{true}){abandoned++}}
        check(stop.exceptionOrNull() is java.io.InterruptedIOException && abandoned==2 && cancelled.isCancelled)
        println("Adaptive allocation, stalled remote stage and cancellation tests passed")
    }
}
