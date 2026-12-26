package com.abrah.nightmare.canvas

import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.net.NetworkInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build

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
    private val appContext = context.applicationContext
    private var receiverRegistered = false
    private var closed = false
    private val connectionReceiver = object : BroadcastReceiver() {
        @Suppress("DEPRECATION")
        override fun onReceive(context: Context, intent: Intent) = synchronized(this@DirectorPhoneConnection) {
            if (closed || !receiverRegistered) return@synchronized
            if (intent.action != WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION) return@synchronized
            val networkInfo = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(WifiP2pManager.EXTRA_NETWORK_INFO, NetworkInfo::class.java)
            } else {
                intent.getParcelableExtra(WifiP2pManager.EXTRA_NETWORK_INFO)
            }
            when (DirectorWifiDirectBroadcastPolicy.decide(true, networkInfo?.isConnected)) {
                DirectorWifiDirectBroadcastPolicy.Action.REFRESH -> refreshGroup()
                DirectorWifiDirectBroadcastPolicy.Action.DISCONNECT -> groupDisconnected()
                DirectorWifiDirectBroadcastPolicy.Action.IGNORE -> Unit
            }
        }
    }
    private val peer = DirectorWifiDirectPeer(
        context,
        onOwner = { host -> session.onGroupOwner(host) },
        onLost = { session.onGroupLost() },
        onError = { onState("wifi_direct_error") },
    )

    /** Call when opt-in pairing is activated; close() unregisters. */
    @Synchronized fun startBroadcastMonitoring() {
        check(!closed) { "Director connection already closed" }
        if (receiverRegistered) return
        val filter = IntentFilter(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
        if (Build.VERSION.SDK_INT >= 33) {
            appContext.registerReceiver(connectionReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            appContext.registerReceiver(connectionReceiver, filter)
        }
        receiverRegistered = true
    }

    fun requiredPermission(): String = peer.requiredPermission()
    fun hasPermission(): Boolean = peer.hasPermission()
    @Synchronized fun configurePairing(pairingJson: String) {
        check(!closed) { "Director connection already closed" }
        // Pairing changes invalidate pending Android callbacks as well as the TCP socket.
        // A new group-owner confirmation must follow the next explicit connect().
        peer.disconnect()
        session.setPairing(pairingJson)
        try {
            startBroadcastMonitoring()
        } catch (error: RuntimeException) {
            // No authenticated pairing may remain usable without group-loss monitoring.
            peer.disconnect()
            session.close()
            throw error
        }
    }
    @Synchronized fun connect(deviceAddress: String) {
        check(!closed) { "Director connection already closed" }
        peer.connectToDirector(deviceAddress)
    }
    @Synchronized fun refreshGroup() { if (!closed) peer.refresh() }
    /** Immediate fail-closed handling for a disconnected Wi-Fi Direct broadcast. */
    @Synchronized fun groupDisconnected() { if (!closed) peer.disconnect() }
    @Synchronized fun retryAuthenticatedSocket() {
        if (!closed) session.retryConnection()
    }
    @Synchronized fun pull(): org.json.JSONObject {
        check(!closed) { "Director connection already closed" }
        return session.pull()
    }

    /** Publish the actual current phone settings; does not launch a render. */
    @Synchronized fun sendSettings(width: Int, height: Int, frames: Int, fps: Double): org.json.JSONObject {
        check(!closed) { "Director connection already closed" }
        return session.sendSettings(width, height, frames, fps)
    }

    /** Report only an explicitly identified shot revision. */
    @Synchronized fun sendRenderStatus(projectId: String, status: String, shotId: String, progress: Int, revision: Int): org.json.JSONObject {
        check(!closed) { "Director connection already closed" }
        return session.sendRenderStatus(projectId, status, shotId, progress, revision)
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        if (receiverRegistered) {
            appContext.unregisterReceiver(connectionReceiver)
            receiverRegistered = false
        }
        peer.disconnect()
        session.close()
    }
}
