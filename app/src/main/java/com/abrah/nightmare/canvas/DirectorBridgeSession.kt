package com.abrah.nightmare.canvas

import org.json.JSONObject
import java.io.Closeable

/**
 * Safe phone-side connection coordinator. The Android host owns permissions,
 * broadcasts, and the DirectorWifiDirectPeer lifecycle. This controller only
 * opens authenticated transport after the group-owner address is known.
 * No rendering or shot execution is permitted here.
 */
class DirectorBridgeSession(private val onState: (String) -> Unit) : Closeable {
    private var client: DirectorBridgeClient? = null
    private var pairing: String? = null
    private var ownerAddress: String? = null

    @Synchronized
    fun setPairing(pairingJson: String) {
        val json = JSONObject(pairingJson)
        require(json.optString("transport") == "wifi_direct" &&
            json.optInt("port") == DirectorBridgeClient.PORT &&
            json.optString("token").length >= 16)
        close()
        pairing = pairingJson
        ownerAddress = null
        onState("waiting_for_group")
    }

    @Synchronized
    fun onGroupOwner(host: String) {
        val config = pairing ?: return
        ownerAddress = host
        val expected = JSONObject(config).optString("host")
        if (host != expected) {
            ownerAddress = null
            close()
            onState("owner_mismatch")
            return
        }
        // Repeated Wi-Fi Direct connection-info broadcasts must not reset a live TCP session.
        if (client != null) return
        try {
            client = DirectorBridgeClient.connect(config)
            onState("connected")
        } catch (error: Exception) {
            onState("disconnected")
        }
    }

    // All exchanges share the same lock/socket. Telemetry is informational;
    // neither method authorizes or starts H3 rendering.
    private fun exchangeActive(block: (DirectorBridgeClient) -> JSONObject): JSONObject {
        val active = client ?: throw IllegalStateException("Director bridge disconnected")
        return try { block(active) } catch (error: Exception) {
            onGroupLost()
            throw error
        }
    }

    @Synchronized
    fun pull(): JSONObject = exchangeActive { it.pull() }

    @Synchronized
    fun sendSettings(width: Int, height: Int, frames: Int, fps: Double): JSONObject =
        exchangeActive { it.sendSettings(width, height, frames, fps) }

    @Synchronized
    fun sendRenderStatus(projectId: String, status: String, shotId: String, progress: Int, revision: Int): JSONObject =
        exchangeActive { it.sendRenderStatus(projectId, status, shotId, progress, revision) }

    @Synchronized
    fun onGroupLost() {
        client?.close()
        client = null
        ownerAddress = null
        onState("disconnected")
    }

    /** Retry only when the Android Wi-Fi Direct group is still confirmed. */
    @Synchronized
    fun retryConnection() {
        val host = ownerAddress ?: return
        if (client == null) onGroupOwner(host)
    }

    @Synchronized
    override fun close() {
        client?.close()
        client = null
        ownerAddress = null
        pairing = null
    }
}
