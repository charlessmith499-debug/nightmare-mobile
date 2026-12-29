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
 * Group-change broadcasts confirm Android group state before reconnecting;
 * host lifecycle calls close() to cancel recovery and revoke authentication.
 * No H3 execution or automatic rendering is reachable through this class.
 */
class DirectorPhoneConnection(
    context: Context,
    onState: (String) -> Unit,
    onPeers: (List<DirectorDiscoveredPeer>) -> Unit = {},
    onFailure: (String) -> Unit = {},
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
                DirectorWifiDirectBroadcastPolicy.Action.DISCONNECT -> refreshGroup()
                DirectorWifiDirectBroadcastPolicy.Action.IGNORE -> Unit
            }
        }
    }
    private val peer = DirectorWifiDirectPeer(
        appContext,
        onOwner = { host -> openOnWorker(session.reserveGroupOwner(host)) },
        onLost = { session.onGroupLost() },
        onError = { reason -> if (!closed) {
            onState("wifi_direct_error")
            onFailure(reason)
        } },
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
        session.stageAssemblySoundtrack(envelope, expected, java.io.File(appContext.cacheDir, "director-media-v1"))
        return session.finishAssembly(envelope, expected) { request, key ->
            DirectorAssembly.assemble(outputs, java.io.File(appContext.cacheDir, "director-media-v1"),
                request, key, settings.fps) { closed || cancelled() }
        }
    }

    /** Finalize an already-rendered project without loading an H3 node or model. */
    internal fun assembleRetainedProject(envelope: org.json.JSONObject,
                                        expected: DirectorBridgeClient,
                                        cancelled: () -> Boolean): java.io.File {
        check(!closed)
        val cache = java.io.File(appContext.cacheDir, "director-media-v1")
        session.stageAssemblySoundtrack(envelope, expected, cache)
        return session.finishAssembly(envelope, expected) { request, key ->
            val fps = DirectorAssembly.retainedFps(outputs, request)
            DirectorAssembly.assemble(outputs, java.io.File(appContext.cacheDir, "director-media-v1"),
                request, key, fps) { closed || cancelled() }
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

    /** Only the idle queue monitor calls this, after acquire() has committed
     * the exact durable shot. No second diagnostic PULL or render owner. */
    internal fun stageJournaledReceive(lease: DirectorPendingLease): Int? {
        check(!closed)
        return recoverOnIo {
            DirectorQueuePreflight.stageReceive(session.workerClient(), lease,
                java.io.File(appContext.cacheDir, "director-media-v1"))
        }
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
