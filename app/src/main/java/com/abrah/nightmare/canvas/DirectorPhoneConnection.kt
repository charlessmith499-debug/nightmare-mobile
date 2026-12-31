package com.abrah.nightmare.canvas

import android.content.Context
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/** Opt-in Bluetooth Classic connection owner. The existing authenticated
 * Director session and render worker remain transport-independent. */
class DirectorPhoneConnection(
    context: Context,
    private val onState: (String) -> Unit,
    private val onPeers: (List<DirectorDiscoveredPeer>) -> Unit = {},
    private val onFailure: (String) -> Unit = {},
) : AutoCloseable {
    private val session = DirectorBridgeSession(onState)
    private val appContext = context.applicationContext
    @Volatile private var closed = false
    private val socketWorker = Executors.newSingleThreadExecutor()
    private var relay: DirectorBluetoothPhoneRelay? = null
    private var incoming: DirectorBluetoothPhoneListener? = null
    private var currentAddress: String? = null
    private var opening = false
    private val peerPrefs = appContext.getSharedPreferences("director_bluetooth_peer", 0)
    private var generation = 0L

    private fun openOnWorker(pending: DirectorBridgeSession.PendingOwner?) {
        if (pending == null || closed) return
        try { socketWorker.execute { session.openReservedOwner(pending) } }
        catch (_: RejectedExecutionException) { /* revoked */ }
    }
    fun requiredPermission(): String = DirectorBluetoothPhoneRelay.requiredPermission()
    fun hasPermission(): Boolean = DirectorBluetoothPhoneRelay.permitted(appContext)

    /** Passive receiver is armed when the app is opened, independently of
     * the Director command panel. Explicit Disconnect revokes it. */
    @Synchronized fun listen() {
        if (closed || !hasPermission() || incoming != null) return
        val candidate = DirectorBluetoothPhoneListener(appContext,
            onRequest = ::acceptIncomingRequest,
            onError = { reason ->
                synchronized(this) {
                    incoming = null
                    if (!closed && relay == null) onFailure("Bluetooth: $reason")
                }
            })
        incoming = candidate
        candidate.start()
    }

    @Synchronized private fun acceptIncomingRequest(address: String): Boolean {
        if (closed || !hasPermission()) return false
        val bonded = runCatching { DirectorBluetoothPhoneRelay.bonded(appContext) }.getOrDefault(emptyList())
        if (bonded.none { it.address == address }) return false
        val remembered = peerPrefs.getString("address", null)?.takeIf { saved -> bonded.any { it.address == saved } }
        if (remembered != null && remembered != address) return false
        if (relay != null && currentAddress != address) return false
        connect(address)
        return true
    }

    @Synchronized fun discoverPeers() {
        check(!closed)
        listen()
        onPeers(DirectorBluetoothPhoneRelay.bonded(appContext))
    }

    @Synchronized fun connect(deviceAddress: String) {
        check(!closed)
        require(Regex("^[0-9A-Fa-f:]{17}$").matches(deviceAddress))
        require(hasPermission())
        require(DirectorBluetoothPhoneRelay.bonded(appContext).any { it.address == deviceAddress }) { "Pair the tablet in Android Bluetooth Settings first" }
        if (relay != null && currentAddress == deviceAddress &&
            (opening || runCatching { session.workerClient() }.getOrNull() != null || session.retryAlreadyActive(null))) return
        listen()
        peerPrefs.edit().putString("address", deviceAddress).apply()
        currentAddress = deviceAddress
        // The tablet transfers its fresh token only on secure RFCOMM to the
        // explicitly selected bonded phone; no IP or clipboard pairing.
        val previous = relay
        val ticket = ++generation
        session.close()
        previous?.close()
        val candidate = DirectorBluetoothPhoneRelay(appContext, deviceAddress)
        relay = candidate
        opening = true
        onState("connecting_group")
        socketWorker.execute {
            try {
                val config = candidate.start()
                val pending = synchronized(this) {
                    if (closed || generation != ticket || relay !== candidate) {
                        candidate.close()
                        return@execute
                    }
                    session.setPairing(config)
                    session.reserveGroupOwner("127.0.0.1")
                }
                if (pending != null) session.openReservedOwner(pending)
                synchronized(this) {
                    if (!closed && generation == ticket && relay === candidate &&
                        runCatching { session.workerClient() }.getOrNull() == null) {
                        throw java.io.IOException("Director authentication failed; tap Connect to retry")
                    }
                }
            } catch (error: Exception) {
                candidate.close()
                synchronized(this) {
                    if (!closed && generation == ticket && relay === candidate) {
                        relay = null
                        currentAddress = null
                        session.close()
                        onState("disconnected")
                        onFailure(error.message ?: "Could not connect to paired tablet; open Nightmare Director and allow Nearby devices")
                    }
                }
            } finally {
                synchronized(this) { if (generation == ticket) opening = false }
            }
        }
    }
    @Synchronized fun retryAuthenticatedSocket(expected: DirectorBridgeClient? = null): Boolean {
        if (closed || relay == null) return false
        val pending = session.reserveRetry(expected) ?: return session.retryAlreadyActive(expected)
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

    /** User-initiated workflow transfer, independent of the render queue. */
    fun transmitWorkflow(payload: org.json.JSONObject, progress: (Int) -> Unit = {}): org.json.JSONObject {
        check(!closed)
        val ticket = synchronized(this) { generation }
        var client = session.workerClient()
        repeat(3) { attempt ->
            synchronized(this) { check(!closed && generation == ticket) { "Director connection changed" } }
            try {
                return client.uploadWorkflow(payload, progress)
            } catch (lost: java.io.IOException) {
                if (attempt == 2) throw lost
                // Keep the same immutable transfer ID and contents, and wait
                // for a new authenticated socket owned by this same pairing.
                // A user Disconnect or explicit peer switch revokes the retry.
                val expected = client
                if (!retryAuthenticatedSocket(expected)) throw lost
                val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(50)
                var replacement: DirectorBridgeClient? = null
                while (System.nanoTime() < deadline) {
                    synchronized(this) { check(!closed && generation == ticket) { "Director connection changed" } }
                    val current = runCatching { session.workerClient() }.getOrNull()
                    if (current != null && current !== expected) { replacement = current; break }
                    Thread.sleep(250)
                }
                client = replacement ?: throw lost
            }
        }
        error("Workflow transfer retry exhausted")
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
        generation++
        session.close()
        relay?.close()
        relay = null
        currentAddress = null
        opening = false
        incoming?.close()
        incoming = null
        socketWorker.shutdownNow()
    }
}
