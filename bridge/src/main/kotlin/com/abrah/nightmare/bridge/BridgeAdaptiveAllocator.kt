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
    @Synchronized fun choose(remoteReady:Boolean):Lane {
        decisions++
        if(!remoteReady || remoteBlocked)return Lane.LOCAL
        if(localCount<2)return Lane.LOCAL
        if(remoteCount<2)return Lane.REMOTE
        // Re-sample the slower lane periodically, without oscillating on noise.
        if(decisions%24L==0L)return if(localNs<=remoteNs) Lane.REMOTE else Lane.LOCAL
        return if(remoteNs<localNs*.90) Lane.REMOTE else Lane.LOCAL
    }
    @Synchronized fun observe(lane:Lane,nanos:Long) {
        if(nanos<=0)return
        val n=nanos.toDouble()
        when(lane) {
            Lane.LOCAL -> {localNs=if(localCount==0)n else .8*localNs+.2*n;localCount++}
            Lane.REMOTE -> {remoteNs=if(remoteCount==0)n else .8*remoteNs+.2*n;remoteCount++}
        }
    }
    @Synchronized fun shouldOverlap():Boolean {
        decisions++
        if(remoteBlocked || localCount<2)return false
        return remoteCount<2 || remoteNs<localNs*1.8 || decisions%24L==0L
    }
    /** After local work has already overlapped the remote frame, waiting longer
     * than the expected cost of local recovery defeats the purpose of offload. */
    @Synchronized fun overlapWaitMillis():Long =
        (localNs*.75/1e6).toLong().coerceIn(100L,5000L)
    @Synchronized fun disableRemote(){remoteBlocked=true}
    @Synchronized fun summary():String="local_ms="+(localNs/1e6).toLong()+";remote_ms="+(remoteNs/1e6).toLong()+
        ";local_samples="+localCount+";remote_samples="+remoteCount+";remote_blocked="+remoteBlocked
}

/** Bounded wait shared by the Android path and executable host regression. */
internal object BridgeRemoteWait {
    class Expired:java.io.IOException("Remote stage exceeded recovery budget")
    fun <T> await(future:java.util.concurrent.Future<T>,budgetMillis:Long,
        cancelled:()->Boolean,onAbandon:()->Unit):T {
        require(budgetMillis in 1L..5000L)
        val started=System.nanoTime()
        val budget=java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(budgetMillis)
        try {
            while(true) {
                if(cancelled() || Thread.currentThread().isInterrupted)
                    throw java.io.InterruptedIOException("Cancelled")
                val left=budget-(System.nanoTime()-started)
                if(left<=0 && !future.isDone)throw Expired()
                try {
                    return future.get(minOf(100L,java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(left).coerceAtLeast(1L)),
                        java.util.concurrent.TimeUnit.MILLISECONDS)
                } catch(_:java.util.concurrent.TimeoutException) { }
            }
        } catch(e:Exception) {
            try { onAbandon() } finally { future.cancel(true) }
            throw e
        }
    }
}
