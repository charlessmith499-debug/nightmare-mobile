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
