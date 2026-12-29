package com.abrah.nightmare.canvas

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.p2p.WifiP2pManager
import android.net.wifi.p2p.WifiP2pDevice
import android.os.Build

/**
 * Phone-side Wi-Fi Direct peer lifecycle. Host UI requests runtime permission,
 * calls connectToDirector, then receives the group-owner address. Never renders.
 * On disconnect, call refresh() after the Android connection-change broadcast.
 */
data class DirectorDiscoveredPeer(val name: String, val address: String)

class DirectorWifiDirectPeer(
    private val context: Context,
    private val onOwner: (String) -> Unit,
    private val onLost: () -> Unit,
    private val onError: (String) -> Unit,
    private val onPeers: (List<DirectorDiscoveredPeer>) -> Unit = {},
    private val onConnecting: () -> Unit = {},
) {
    private val manager = requireNotNull(context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager) {
        "Wi-Fi Direct is unavailable on this device"
    }
    private val channel = requireNotNull(manager.initialize(context, context.mainLooper, null)) {
        "Wi-Fi Direct channel unavailable"
    }
    private val callbacks = DirectorWifiDirectCallbackGate()
    private var confirmedGroup = false
    private val handler = android.os.Handler(context.mainLooper)
    private var pollDeadline = 0L
    private var selectedPeer: String? = null
    private var reconnectAttempts = 0
    private val reconnect = Runnable {
        synchronized(this) { selectedPeer?.let { invite(it) } }
    }
    private val groupPoll = object : Runnable {
        override fun run() {
            synchronized(this@DirectorWifiDirectPeer) {
                if (!callbacks.active) return
                if (!confirmedGroup && android.os.SystemClock.elapsedRealtime() >= pollDeadline) {
                    disconnect()
                    onError("Wi-Fi Direct invitation timed out")
                    return
                }
                refresh(initiationProbe = !confirmedGroup)
                if (callbacks.active) handler.postDelayed(this, 1500L)
            }
        }
    }
    // Serialize generation checks with socket-lifecycle callbacks.

    fun requiredPermission(): String =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES
        else Manifest.permission.ACCESS_FINE_LOCATION

    fun hasPermission(): Boolean =
        context.checkSelfPermission(requiredPermission()) == PackageManager.PERMISSION_GRANTED

    fun discoverPeers() {
        if (!hasPermission()) {
            onError("Wi-Fi Direct permission required")
            return
        }
        try {
            manager.discoverPeers(channel, object : WifiP2pManager.ActionListener {
                override fun onSuccess() { refreshPeers() }
                override fun onFailure(reason: Int) { onError("Wi-Fi Direct discovery failed: $reason") }
            })
        } catch (error: SecurityException) {
            onError("Wi-Fi Direct permission revoked")
        }
    }

    fun refreshPeers() {
        if (!hasPermission()) return
        try {
            manager.requestPeers(channel) { list ->
                if (!hasPermission()) return@requestPeers
                onPeers(list.deviceList
                    .filter { it.deviceAddress.matches(Regex("(?i)^(?:[0-9a-f]{2}:){5}[0-9a-f]{2}$")) &&
                        it.status != WifiP2pDevice.UNAVAILABLE }
                    .map { DirectorDiscoveredPeer(it.deviceName?.takeIf { name -> name.isNotBlank() } ?: "Wi-Fi Direct device", it.deviceAddress) }
                    .distinctBy { it.address }
                    .sortedBy { it.name })
            }
        } catch (error: SecurityException) {
            onError("Wi-Fi Direct permission revoked")
        }
    }

    @Synchronized fun connectToDirector(deviceAddress: String) {
        handler.removeCallbacks(reconnect)
        selectedPeer = null
        reconnectAttempts = 0
        invite(deviceAddress)
    }

    private fun invite(deviceAddress: String) {
        // Every replacement request revokes the previous authenticated socket,
        // including malformed addresses and denied permissions.
        callbacks.end()
        confirmedGroup = false
        onLost()
        require(Regex("(?i)^(?:[0-9a-f]{2}:){5}[0-9a-f]{2}$").matches(deviceAddress)) {
            "Invalid Director Wi-Fi Direct device address"
        }
        if (!hasPermission()) {
            onError("Wi-Fi Direct permission required")
            return
        }
        selectedPeer = deviceAddress
        val attempt = callbacks.begin()
        handler.removeCallbacks(groupPoll)
        pollDeadline = android.os.SystemClock.elapsedRealtime() + 45000L
        handler.postDelayed(groupPoll, 450L)
        onConnecting()
        val config = android.net.wifi.p2p.WifiP2pConfig().apply {
            this.deviceAddress = deviceAddress
            wps.setup = android.net.wifi.WpsInfo.PBC
        }
        try {
            manager.connect(channel, config, object : WifiP2pManager.ActionListener {
            // ActionListener success means initiation, not a formed group.
            // Probe in case the group was already connected, but do not revoke
            // a new attempt merely because this early probe is unformed.
            override fun onSuccess() = synchronized(this@DirectorWifiDirectPeer) {
                if (callbacks.accept(attempt)) refresh(initiationProbe = true)
            }
            override fun onFailure(reason: Int) = synchronized(this@DirectorWifiDirectPeer) {
                if (callbacks.revokeIfCurrent(attempt)) {
                    onLost()
                    onError("Wi-Fi Direct connect failed: $reason")
                }
            }
            })
        } catch (error: SecurityException) {
            if (callbacks.revokeIfCurrent(attempt)) {
                onLost()
                onError("Wi-Fi Direct permission revoked")
            }
        }
    }

    @Synchronized fun refresh(initiationProbe: Boolean = false) {
        if (!callbacks.active) return
        if (!hasPermission()) {
            disconnect()
            onError("Wi-Fi Direct permission revoked")
            return
        }
        val ticket = callbacks.nextRefresh() ?: return
        try {
            manager.requestConnectionInfo(channel) { info -> synchronized(this@DirectorWifiDirectPeer) {
            if (!callbacks.acceptRefresh(ticket)) return@synchronized
            if (!hasPermission()) {
                disconnect()
                onError("Wi-Fi Direct permission revoked")
                return@synchronized
            }
            val host = info.groupOwnerAddress?.hostAddress
            when (DirectorWifiDirectBroadcastPolicy.groupInfo(
                info.groupFormed, info.isGroupOwner, !host.isNullOrBlank(), initiationProbe || !confirmedGroup, confirmedGroup,
            )) {
                DirectorWifiDirectBroadcastPolicy.GroupInfo.CONNECT -> {
                    confirmedGroup = true
                    reconnectAttempts = 0
                    onOwner(requireNotNull(host))
                }
                DirectorWifiDirectBroadcastPolicy.GroupInfo.WAIT_FOR_GROUP -> Unit
                DirectorWifiDirectBroadcastPolicy.GroupInfo.REVOKE -> {
                    // An authoritative group loss ends the attempt. No later
                    // broadcast can revive its socket without a new connect.
                    val recover = confirmedGroup && !info.groupFormed && selectedPeer != null && reconnectAttempts < 3
                    callbacks.end()
                    confirmedGroup = false
                    onLost()
                    if (recover) {
                        reconnectAttempts++
                        handler.removeCallbacks(groupPoll)
                        handler.postDelayed(reconnect, 1800L)
                    }
                }
            }
            } }
        } catch (error: SecurityException) {
            if (callbacks.revokeIfRefreshCurrent(ticket)) {
                onLost()
                onError("Wi-Fi Direct permission revoked")
            }
        }
    }

    @Synchronized fun disconnect() {
        handler.removeCallbacks(groupPoll)
        handler.removeCallbacks(reconnect)
        selectedPeer = null
        callbacks.end()
        confirmedGroup = false
        onLost()
    }

    // Only explicit user disconnect/close should ask Android to remove the
    // group. A failed or stale callback revokes transport but does not remove
    // an unrelated group.
    @Synchronized fun disconnectFromDirector() {
        val hadAttempt = callbacks.active
        val hadGroup = confirmedGroup
        disconnect()
        if (hasPermission()) {
            try {
                val listener = object : WifiP2pManager.ActionListener {
                    override fun onSuccess() = Unit
                    override fun onFailure(reason: Int) = Unit
                }
                manager.stopPeerDiscovery(channel, listener)
                if (hadGroup) manager.removeGroup(channel, listener)
                else if (hadAttempt) manager.cancelConnect(channel, listener)
            } catch (_: SecurityException) {
                // Authentication has already been revoked.
            }
        }
    }
}
