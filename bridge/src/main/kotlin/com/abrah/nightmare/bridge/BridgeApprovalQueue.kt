package com.abrah.nightmare.bridge

/** A worker thread may wait for one local decision. The UI receives an immutable
 * request and a nonce; a stale dialog cannot approve a different request. */
internal class BridgeApprovalQueue(private val clock:()->Long={System.nanoTime()}) {
    data class Pending(val token:Long,val request:BridgeGenerateJob.Request,val peer:String)
    private val lock=java.lang.Object()
    private var serial=0L
    private var pending:Pending?=null
    private var decision:Boolean?=null
    private var enabled=false
    fun enable(){synchronized(lock){enabled=true}}
    fun disable(){synchronized(lock){enabled=false;decision=false;lock.notifyAll()}}
    fun current():Pending?=synchronized(lock){pending?.takeIf{decision==null && enabled}}
    fun decide(token:Long,allow:Boolean):Boolean=synchronized(lock){
        if(!enabled || pending?.token!=token || decision!=null)return@synchronized false
        decision=allow;lock.notifyAll();true
    }
    fun await(peerPin:ByteArray,request:BridgeGenerateJob.Request,timeoutSeconds:Int=120):Boolean {
        require(peerPin.size==32 && timeoutSeconds in 1..300)
        BridgeGenerateJob.encode(request)
        synchronized(lock) {
            if(!enabled || pending!=null)return false
            val mine=Pending(++serial,request,BridgePairing.format(peerPin))
            pending=mine;decision=null
            val end=clock()+timeoutSeconds*1_000_000_000L
            try {
                while(enabled && decision==null) {
                    val left=end-clock()
                    if(left<=0)return false
                    lock.wait(minOf(1000L,(left/1_000_000L).coerceAtLeast(1L)))
                }
                return enabled && decision==true && clock()-end<0
            } finally {pending=null;decision=null;lock.notifyAll()}
        }
    }
}
