package com.abrah.nightmare.bridge

/** A single independent stage at a time. Measure end-to-end remote time,
 * including PNG encoding, TLS and transfer, rather than advertised TOPS.
 * Periodic probes accommodate changed scene complexity and device load. */
internal class BridgeAdaptiveAllocator {
    enum class Lane { LOCAL, REMOTE }
    private var localNs=0.0
    private var remoteNs=0.0
    private var localCount=0
    private var remoteCount=0
    private var decisions=0L
    private var remoteBlocked=false
    fun choose(remoteReady:Boolean):Lane {
        decisions++
        if(!remoteReady || remoteBlocked)return Lane.LOCAL
        if(localCount<2)return Lane.LOCAL
        if(remoteCount<2)return Lane.REMOTE
        // Re-sample the slower lane periodically, without oscillating on noise.
        if(decisions%24L==0L)return if(localNs<=remoteNs) Lane.REMOTE else Lane.LOCAL
        return if(remoteNs<localNs*.90) Lane.REMOTE else Lane.LOCAL
    }
    fun observe(lane:Lane,nanos:Long) {
        if(nanos<=0)return
        val n=nanos.toDouble()
        when(lane) {
            Lane.LOCAL -> {localNs=if(localCount==0)n else .8*localNs+.2*n;localCount++}
            Lane.REMOTE -> {remoteNs=if(remoteCount==0)n else .8*remoteNs+.2*n;remoteCount++}
        }
    }
    fun disableRemote(){remoteBlocked=true}
    fun summary():String="local_ms="+(localNs/1e6).toLong()+";remote_ms="+(remoteNs/1e6).toLong()+
        ";local_samples="+localCount+";remote_samples="+remoteCount+";remote_blocked="+remoteBlocked
}
