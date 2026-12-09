package com.abrah.nightmare.bridge

import java.net.InetSocketAddress
import java.util.UUID

/** Blocking call: caller must dispatch on a background executor owned by the UI.
 * The discovered address is only a routing hint, never a trust decision. */
internal class AndroidBridgeController(private val identity:AndroidBridgeIdentity) {
    fun query(address:InetSocketAddress):BridgeCapabilities.Snapshot {
        val host=requireNotNull(address.address)
        require(host.isSiteLocalAddress || host.isLinkLocalAddress)
        require(address.port in 1..65535)
        val pin=requireNotNull(identity.pairedPin()) { "Pair both devices first" }
        val leases=BridgePeer.Leases()
        val request=leases.issue(UUID.randomUUID().toString(),"readiness",BridgeCapabilities.ADAPTER,byteArrayOf())
        val reply=BridgePeer.exchange(BridgeWire.connect(identity.tls(),address,pin),request)
        check(reply.type==BridgeWire.Type.RESULT) { "Worker rejected readiness query" }
        val snapshot=BridgeCapabilities.decode(reply.payload)
        check(leases.commit(reply))
        return snapshot
    }
}
