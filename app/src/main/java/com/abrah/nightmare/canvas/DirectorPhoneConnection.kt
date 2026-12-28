package com.abrah.nightmare.canvas

import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.net.NetworkInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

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
    onPeers: (List<DirectorDiscoveredPeer>) -> Unit = {},
) : AutoCloseable {
    private val session = DirectorBridgeSession(onState)
    private val appContext = context.applicationContext
    private var receiverRegistered = false
    @Volatile private var closed = false
    private val socketWorker = Executors.newSingleThreadExecutor()
    private fun openOnWorker(pending: DirectorBridgeSession.PendingOwner?) {
        if (pending == null || closed) return
        try {
            socketWorker.execute { session.openReservedOwner(pending) }
        } catch (_: RejectedExecutionException) {
            // close() has already revoked the reserved generation.
        }
    }
    private val connectionReceiver = object : BroadcastReceiver() {
        @Suppress("DEPRECATION")
        override fun onReceive(context: Context, intent: Intent) = synchronized(this@DirectorPhoneConnection) {
            if (closed || !receiverRegistered) return@synchronized
            if (intent.action == WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION) {
                peer.refreshPeers()
                return@synchronized
            }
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
        appContext,
        onOwner = { host -> openOnWorker(session.reserveGroupOwner(host)) },
        onLost = { session.onGroupLost() },
        onError = { if (!closed) onState("wifi_direct_error") },
        onPeers = { if (!closed) onPeers(it) },
        onConnecting = { if (!closed) onState("connecting_group") },
    )

    /** Call when opt-in pairing is activated; close() unregisters. */
    @Synchronized fun startBroadcastMonitoring() {
        check(!closed) { "Director connection already closed" }
        if (receiverRegistered) return
        val filter = IntentFilter(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION).apply {
            addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
        }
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
    @Synchronized fun discoverPeers() {
        check(!closed) { "Director connection already closed" }
        startBroadcastMonitoring()
        peer.discoverPeers()
    }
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
    @Synchronized fun retryAuthenticatedSocket(expected: DirectorBridgeClient? = null): Boolean {
        if (closed) return false
        val pending = session.reserveRetry(expected)
            ?: return session.retryAlreadyActive(expected)
        openOnWorker(pending)
        return true
    }

    // Reconnect on the IO worker before returning a failed exchange to the
    // Compose monitor. Its connected-state update may cancel that monitor,
    // but the independent socket worker will publish a fresh connection epoch.
    private fun <T> recoverOnIo(block: () -> T): T {
        val expected = runCatching { session.workerClient() }.getOrNull()
        return try {
            block()
        } catch (lost: java.io.IOException) {
            retryAuthenticatedSocket(expected)
            throw lost
        }
    }
    internal fun workerClient(): DirectorBridgeClient {
        check(!closed)
        return session.workerClient()
    }

    private val outputs get() = java.io.File(appContext.noBackupFilesDir, "director-output-v1")

    /** Called by the phone worker only after a complete assembly request is pulled. */
    internal fun assembleProject(envelope: org.json.JSONObject, settings: DirectorH3WireRequest.Settings,
                                 expected: DirectorBridgeClient, cancelled: () -> Boolean): java.io.File {
        check(!closed)
        return session.finishAssembly(envelope, expected) { request, key ->
            DirectorAssembly.assemble(outputs, java.io.File(appContext.cacheDir, "director-media-v1"),
                request, key, settings.fps) { closed || cancelled() }
        }
    }

    /** Worker only. Commit before the first byte leaves the phone. */
    fun submitRenderedShot(result: org.json.JSONObject, frames: List<java.io.File>, clip: java.io.File): org.json.JSONObject {
        check(!closed) { "Director connection already closed" }
        return session.submitRenderedShot(result, frames, clip, outputs)
    }

    fun submitShotResult(result: org.json.JSONObject, images: org.json.JSONArray): org.json.JSONObject {
        check(!closed) { "Director connection already closed" }
        return session.submitShotResult(result, images)
    }

    fun pull(): org.json.JSONObject {
        check(!closed) { "Director connection already closed" }
        return recoverOnIo { session.pull() }
    }

    /** Call from a worker. Only private, hash-verified media files are returned. */
    fun downloadQueuedMedia(payload: org.json.JSONObject): Map<String, java.io.File> {
        check(!closed) { "Director connection already closed" }
        return session.downloadQueuedMedia(payload, java.io.File(appContext.cacheDir, "director-media-v1"))
    }

    /**
     * Pull one authenticated Director queue entry and stage its verified media.
     * This is a single worker-thread operation: no automatic render or ABI bypass.
     * Callers receive the exact queued JSON and immutable local media paths together,
     * instead of accidentally executing a request before its assets are available.
     */
    data class StagedQueuedShot(
        val request: org.json.JSONObject,
        val media: Map<String, java.io.File>,
    ) {
        fun prepareH3(settings: DirectorH3WireRequest.Settings, outputPath: String) =
            DirectorH3WireRequest.prepareLive(request, media, settings, outputPath)
    }

    fun pullAndStageQueuedShot(onValidatedQueue: (org.json.JSONObject) -> Unit = {}): StagedQueuedShot? {
        check(!closed) { "Director connection already closed" }
        val reply = session.pull()
        when (reply.optString("type")) {
            "EMPTY" -> return null
            "QUEUED" -> Unit
            "ERROR" -> throw IllegalStateException(
                "Director rejected queue request: " + reply.optString("reason")
            )
            else -> throw IllegalStateException("Unexpected Director queue reply")
        }
        val payload = reply.optJSONObject("payload")
            ?: throw IllegalArgumentException("Queued Director request has no payload")
        require(payload.optString("type") == "SHOT_READY") {
            "Queued Director entry is not a render shot; assembly requires its own handler"
        }
        require(payload.optJSONObject("shot") != null &&
            payload.optJSONObject("references") != null) {
            "Queued Director shot lacks required scene or references"
        }
        val projectId = payload.optString("project_id")
        val shotId = payload.optString("shot_id")
        val revision = payload.opt("revision")
        val safeId = Regex("[A-Za-z0-9_-]{1,128}")
        require(safeId.matches(projectId) && safeId.matches(shotId) &&
            revision is Number && revision.toDouble().isFinite() &&
            revision.toDouble() >= 1.0 &&
            revision.toDouble() <= Int.MAX_VALUE.toDouble() &&
            revision.toDouble() == kotlin.math.floor(revision.toDouble())) {
            "Invalid queued Director shot identity"
        }
        // Retain the validated queue identity before any network transfer. A
        // disconnect mid-chunk must not force a new PULL and lose the lease.
        onValidatedQueue(org.json.JSONObject(payload.toString()))
        // The download routine validates each declared hash and byte count before
        // returning. No H3 execution is reachable through this operation.
        val media = session.downloadQueuedMedia(
            payload, java.io.File(appContext.cacheDir, "director-media-v1")
        )
        // Publish a real, post-verification status to the tablet. This does
        // not claim rendering has begun and cannot authorize H3 execution.
        val acknowledgement = session.sendRenderStatus(
            projectId, "media_ready", shotId, 0, revision.toInt()
        )
        require(acknowledgement.optString("type") == "ACK" &&
            acknowledgement.optString("for") == "RENDER_STATUS") {
            "Director did not acknowledge verified media readiness"
        }
        return StagedQueuedShot(org.json.JSONObject(payload.toString()), media.toMap())
    }

    /**
     * Resume a previously leased shot without pulling a different queue entry.
     * The same validated status receipt is required as for first-time staging.
     */
    fun resumeStagedQueuedShot(payload: org.json.JSONObject): StagedQueuedShot {
        check(!closed) { "Director connection already closed" }
        require(payload.optString("type") == "SHOT_READY" &&
            payload.optJSONObject("shot") != null &&
            payload.optJSONObject("references") != null) { "Invalid retained Director shot" }
        val projectId = payload.optString("project_id")
        val shotId = payload.optString("shot_id")
        val safeId = Regex("[A-Za-z0-9_-]{1,128}")
        require(safeId.matches(projectId) && safeId.matches(shotId)) {
            "Invalid retained Director shot identity"
        }
        val revision = payload.opt("revision")
        require(revision is Number && revision.toDouble().isFinite() &&
            revision.toDouble() >= 1.0 && revision.toDouble() <= Int.MAX_VALUE.toDouble() &&
            revision.toDouble() == kotlin.math.floor(revision.toDouble())) {
            "Invalid retained Director revision"
        }
        val media = session.downloadQueuedMedia(
            payload, java.io.File(appContext.cacheDir, "director-media-v1")
        )
        val reply = session.sendRenderStatus(projectId, "media_ready", shotId, 0, revision.toInt())
        require(reply.optString("type") == "ACK" && reply.optString("for") == "RENDER_STATUS") {
            "Director did not acknowledge resumed media readiness"
        }
        return StagedQueuedShot(org.json.JSONObject(payload.toString()), media.toMap())
    }

    /** Publish the actual current phone settings; does not launch a render. */
    fun sendSettings(width: Int, height: Int, frames: Int, fps: Double): org.json.JSONObject {
        check(!closed) { "Director connection already closed" }
        return recoverOnIo { session.sendSettings(width, height, frames, fps) }
    }

    /** Clear the tablet's current settings when the graph has no unique H3 node. */
    fun sendSettingsUnavailable(): org.json.JSONObject {
        check(!closed) { "Director connection already closed" }
        return recoverOnIo { session.sendSettingsUnavailable() }
    }

    /** Report only an explicitly identified shot revision. */
    fun sendRenderStatus(projectId: String, status: String, shotId: String, progress: Int, revision: Int): org.json.JSONObject {
        check(!closed) { "Director connection already closed" }
        return session.sendRenderStatus(projectId, status, shotId, progress, revision)
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        if (receiverRegistered) {
            runCatching { appContext.unregisterReceiver(connectionReceiver) }
            receiverRegistered = false
        }
        try {
            peer.disconnectFromDirector()
        } finally {
            session.close()
            socketWorker.shutdownNow()
        }
    }
}
