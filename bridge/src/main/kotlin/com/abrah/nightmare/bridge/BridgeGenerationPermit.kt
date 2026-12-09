package com.abrah.nightmare.bridge

import java.security.MessageDigest

/** Default denied. A local UI must explicitly approve a specific request
 * received through pinned TLS. No persistent or wildcard authorization. */
internal class BridgeGenerationPermit(private val clock:()->Long={System.nanoTime()}) {
    private data class Approval(val pin:ByteArray,val requestHash:ByteArray,val expires:Long)
    private var approval:Approval?=null
    @Synchronized fun approve(peerPin:ByteArray,request:BridgeGenerateJob.Request,seconds:Int=120) {
        require(peerPin.size==32 && seconds in 1..300)
        val hash=BridgeWire.digest(BridgeGenerateJob.encode(request))
        approval=Approval(peerPin.copyOf(),hash,clock()+seconds*1_000_000_000L)
    }
    @Synchronized fun consume(peerPin:ByteArray,request:BridgeGenerateJob.Request):Boolean {
        val a=approval ?: return false
        if(clock()-a.expires>=0){approval=null;return false}
        if(!MessageDigest.isEqual(a.pin,peerPin) ||
            !MessageDigest.isEqual(a.requestHash,BridgeWire.digest(BridgeGenerateJob.encode(request))))return false
        approval=null
        return true
    }
    @Synchronized fun revoke(){approval=null}
}

/** Explicit, process-local authorization for a bounded set of jobs from one
 * verified peer. A slot is spent before rendering; failure never refunds it.
 * Expiry gates new work, not a render already accepted. */
internal class BridgeGenerationSession(private val clock:()->Long={System.nanoTime()}) {
    private data class Grant(val pin:ByteArray,val expires:Long,var remaining:Int)
    private var grant:Grant?=null
    @Synchronized fun arm(pin:ByteArray,seconds:Int=1800,jobs:Int=3) {
        require(pin.size==32 && seconds in 1..1800 && jobs in 1..3)
        grant=Grant(pin.copyOf(),clock()+seconds*1_000_000_000L,jobs)
    }
    @Synchronized fun active():Boolean {
        val g=grant ?: return false
        if(g.remaining<=0 || clock()-g.expires>=0){grant=null;return false}
        return true
    }
    @Synchronized fun consume(peer:ByteArray,request:BridgeGenerateJob.Request):Boolean {
        if(!active())return false
        val g=grant ?: return false
        if(!MessageDigest.isEqual(g.pin,peer))return false
        BridgeGenerateJob.encode(request)
        g.remaining--
        return true
    }
    @Synchronized fun revoke(){grant=null}
}
