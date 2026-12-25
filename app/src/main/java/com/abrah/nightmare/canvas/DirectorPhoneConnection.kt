package com.abrah.nightmare.canvas

import android.content.Context

/**
 * Opt-in Director connection owner for the phone application.
 * The UI must obtain Android runtime permission and a Wi-Fi Direct peer address.
 * Connected-group broadcasts call refreshGroup(); disconnected-group broadcasts
 * call groupDisconnected() immediately; host lifecycle calls close().
 * No H3 execution or automatic rendering is reachable through this class.
 */
class DirectorPhoneConnection(
    context: Context,
    onState: (String) -> Unit,
) : AutoCloseable {
    private val session = DirectorBridgeSession(onState)
    private val peer = DirectorWifiDirectPeer(
        context,
        onOwner = { host -> session.onGroupOwner(host) },
        onLost = { session.onGroupLost() },
        onError = { onState("wifi_direct_error") },
    )

    fun requiredPermission(): String = peer.requiredPermission()
    fun hasPermission(): Boolean = peer.hasPermission()
    fun configurePairing(pairingJson: String) {
        // Pairing changes invalidate pending Android callbacks as well as the TCP socket.
        // A new group-owner confirmation must follow the next explicit connect().
        peer.disconnect()
        session.setPairing(pairingJson)
    }
    fun connect(deviceAddress: String) = peer.connectToDirector(deviceAddress)
    fun refreshGroup() = peer.refresh()
    /** Immediate fail-closed handling for a disconnected Wi-Fi Direct broadcast. */
    fun groupDisconnected() = peer.disconnect()
    fun retryAuthenticatedSocket() = session.retryConnection()
    fun pull(): org.json.JSONObject = session.pull()

    override fun close() {
        peer.disconnect()
        session.close()
    }
}
