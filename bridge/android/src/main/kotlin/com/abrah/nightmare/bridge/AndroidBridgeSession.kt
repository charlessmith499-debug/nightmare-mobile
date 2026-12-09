package com.abrah.nightmare.bridge

import android.content.Context
import java.net.InetSocketAddress

/** No persisted opt-in or automatic media transfer after a process restart. */
internal object AndroidBridgeSession {
    data class Selection(val address:InetSocketAddress,val pin:String)
    @Volatile private var selection:Selection?=null
    fun enable(context:Context,address:InetSocketAddress) {
        val host=requireNotNull(address.address)
        require(host.isSiteLocalAddress || host.isLinkLocalAddress)
        val pin=requireNotNull(AndroidBridgeIdentity(context).pairedPin())
        selection=Selection(address,BridgePairing.format(pin))
    }
    fun selected(context:Context):Selection? {
        val s=selection ?: return null
        val pin=AndroidBridgeIdentity(context).pairedPin() ?: return null
        return s.takeIf { it.pin==BridgePairing.format(pin) }
    }
    fun disable(){selection=null}
}
