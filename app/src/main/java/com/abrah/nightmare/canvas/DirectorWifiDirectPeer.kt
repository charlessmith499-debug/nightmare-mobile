package com.abrah.nightmare.canvas

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build

/**
 * Phone-side Wi-Fi Direct peer lifecycle. Host UI requests runtime permission,
 * calls connectToDirector, then receives the group-owner address. Never renders.
 * On disconnect, call refresh() after the Android connection-change broadcast.
 */
class DirectorWifiDirectPeer(
    private val context: Context,
    private val onOwner: (String) -> Unit,
    private val onLost: () -> Unit,
    private val onError: (String) -> Unit,
) {
    private val manager = context.getSystemService(Context.WIFI_P2P_SERVICE) as WifiP2pManager
    private val channel = manager.initialize(context, context.mainLooper, null)
    private val callbacks = DirectorWifiDirectCallbackGate()

    fun requiredPermission(): String =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES
        else Manifest.permission.ACCESS_FINE_LOCATION

    fun hasPermission(): Boolean =
        context.checkSelfPermission(requiredPermission()) == PackageManager.PERMISSION_GRANTED

    fun connectToDirector(deviceAddress: String) {
        // Every replacement request revokes the previous authenticated socket,
        // including malformed addresses and denied permissions.
        callbacks.end()
        onLost()
        require(Regex("(?i)^(?:[0-9a-f]{2}:){5}[0-9a-f]{2}$").matches(deviceAddress)) {
            "Invalid Director Wi-Fi Direct device address"
        }
        if (!hasPermission()) {
            onError("Wi-Fi Direct permission required")
            return
        }
        val attempt = callbacks.begin()
        val config = android.net.wifi.p2p.WifiP2pConfig().apply {
            this.deviceAddress = deviceAddress
            wps.setup = android.net.wifi.WpsInfo.PBC
        }
        try {
            manager.connect(channel, config, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                if (callbacks.accept(attempt)) refresh()
            }
            override fun onFailure(reason: Int) {
                if (callbacks.accept(attempt)) {
                    callbacks.end()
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

    fun refresh() {
        if (!callbacks.active) return
        if (!hasPermission()) {
            disconnect()
            onError("Wi-Fi Direct permission revoked")
            return
        }
        val ticket = callbacks.nextRefresh() ?: return
        try {
            manager.requestConnectionInfo(channel) { info ->
            if (!callbacks.acceptRefresh(ticket)) return@requestConnectionInfo
            if (!hasPermission()) {
                disconnect()
                onError("Wi-Fi Direct permission revoked")
                return@requestConnectionInfo
            }
            val host = info.groupOwnerAddress?.hostAddress
            if (info.groupFormed && !info.isGroupOwner && !host.isNullOrBlank()) onOwner(host)
            else onLost()
            }
        } catch (error: SecurityException) {
            if (callbacks.revokeIfRefreshCurrent(ticket)) {
                onLost()
                onError("Wi-Fi Direct permission revoked")
            }
        }
    }

    fun disconnect() {
        callbacks.end()
        onLost()
    }
}
