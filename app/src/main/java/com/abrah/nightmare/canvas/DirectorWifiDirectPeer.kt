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
    private val recovery = DirectorWifiDirectRecovery()
    private var reconnectTask: Runnable? = null

    private fun clearReconnectTask() {
        reconnectTask?.let { handler.removeCallbacks(it) }
        reconnectTask = null
    }

    private fun cancelRecovery() {
        clearReconnectTask()
        recovery.cancel()
    }

    private fun scheduleReconnect(retry: DirectorWifiDirectRecovery.Retry?, failure: String) {
        handler.removeCallbacks(groupPoll)
        clearReconnectTask()
        if (retry == null) {
            cancelRecovery()
            onError(failure)
            return
        }
        val task = Runnable {
            synchronized(this@DirectorWifiDirectPeer) {
                val address = recovery.take(retry) ?: return@synchronized
                reconnectTask = null
                invite(address)
            }
        }
        reconnectTask = task
        onConnecting()
        handler.postDelayed(task, retry.delayMillis)
    }

    private fun cancelPendingInvitation() {
        if (!hasPermission()) return
        try {
            manager.cancelConnect(channel, object : WifiP2pManager.ActionListener {
                override fun onSuccess() = Unit
                override fun onFailure(reason: Int) = Unit
            })
        } catch (_: SecurityException) {
            // Callback generation has already been revoked.
        }
    }
    private val groupPoll = object : Runnable {
        override fun run() {
            synchronized(this@DirectorWifiDirectPeer) {
                if (!callbacks.active) return
                if (!confirmedGroup && android.os.SystemClock.elapsedRealtime() >= pollDeadline) {
                    callbacks.end()
                    onLost()
                    cancelPendingInvitation()
                    scheduleReconnect(recovery.inviteFailed(), "Wi-Fi Direct invitation timed out")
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
        cancelRecovery()
        handler.removeCallbacks(groupPoll)
        // Revoke the previous attempt before validating or selecting its replacement.
        callbacks.end()
        confirmedGroup = false
        onLost()
        require(Regex("(?i)^(?:[0-9a-f]{2}:){5}[0-9a-f]{2}$").matches(deviceAddress)) {
            "Invalid Director Wi-Fi Direct device address"
        }
        recovery.select(deviceAddress)
        invite(deviceAddress)
    }

    private fun invite(deviceAddress: String) {
        if (!hasPermission()) {
            cancelRecovery()
            onError("Wi-Fi Direct permission required")
            return
        }
        val attempt = callbacks.begin()
        handler.removeCallbacks(groupPoll)
        pollDeadline = android.os.SystemClock.elapsedRealtime() + 45000L
        handler.postDelayed(groupPoll, 450L)
        onConnecting()
        val config = android.net.wifi.p2p.WifiP2pConfig().apply {
            this.deviceAddress = deviceAddress
            // The Director tablet hosts the bridge; the phone is always its client.
            groupOwnerIntent = 0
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
                    confirmedGroup = false
                    onLost()
                    val retry = if (reason == WifiP2pManager.P2P_UNSUPPORTED) null else recovery.inviteFailed()
                    scheduleReconnect(retry, "Wi-Fi Direct connect failed: $reason")
                }
            }
            })
        } catch (error: SecurityException) {
            if (callbacks.revokeIfCurrent(attempt)) {
                confirmedGroup = false
                cancelRecovery()
                handler.removeCallbacks(groupPoll)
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
                    recovery.confirmed()
                    clearReconnectTask()
                    onOwner(requireNotNull(host))
                }
                DirectorWifiDirectBroadcastPolicy.GroupInfo.WAIT_FOR_GROUP -> Unit
                DirectorWifiDirectBroadcastPolicy.GroupInfo.REVOKE -> {
                    // End the old authenticated generation before retrying.
                    // Invalid owner/role is never treated as a recoverable loss.
                    val retry = if (confirmedGroup && !info.groupFormed) recovery.groupLost() else null
                    callbacks.end()
                    confirmedGroup = false
                    onLost()
                    scheduleReconnect(retry, if (info.groupFormed)
                        "Director tablet must be the Wi-Fi Direct group owner" else "Wi-Fi Direct group lost")
                }
            }
            } }
        } catch (error: SecurityException) {
            if (callbacks.revokeIfRefreshCurrent(ticket)) {
                confirmedGroup = false
                cancelRecovery()
                handler.removeCallbacks(groupPoll)
                onLost()
                onError("Wi-Fi Direct permission revoked")
            }
        }
    }

    @Synchronized fun disconnect() {
        handler.removeCallbacks(groupPoll)
        cancelRecovery()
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
