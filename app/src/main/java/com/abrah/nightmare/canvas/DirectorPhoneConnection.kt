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
    private var generation = 0L

    private fun openOnWorker(pending: DirectorBridgeSession.PendingOwner?) {
        if (pending == null || closed) return
        try { socketWorker.execute { session.openReservedOwner(pending) } }
        catch (_: RejectedExecutionException) { /* revoked */ }
    }
    fun requiredPermission(): String = DirectorBluetoothPhoneRelay.requiredPermission()
    fun hasPermission(): Boolean = DirectorBluetoothPhoneRelay.permitted(appContext)

    @Synchronized fun discoverPeers() {
        check(!closed)
        onPeers(DirectorBluetoothPhoneRelay.bonded(appContext))
    }

    @Synchronized fun connect(deviceAddress: String) {
        check(!closed)
        require(Regex("^[0-9A-Fa-f:]{17}$").matches(deviceAddress))
        require(hasPermission())
        // The tablet transfers its fresh token only on secure RFCOMM to the
        // explicitly selected bonded phone; no IP or clipboard pairing.
        val previous = relay
        val ticket = ++generation
        session.close()
        previous?.close()
        val candidate = DirectorBluetoothPhoneRelay(appContext, deviceAddress)
        relay = candidate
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
            } catch (error: Exception) {
                candidate.close()
                synchronized(this) {
                    if (!closed && generation == ticket && relay === candidate) {
                        relay = null
                        session.close()
                        onState("disconnected")
                        onFailure(error.message ?: "Could not connect to paired tablet; tap Connect on the tablet first")
                    }
                }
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
    fun transmitWorkflow(payload: org.json.JSONObject): org.json.JSONObject {
        check(!closed) { "Director connection already closed" }
        return recoverOnIo {
            val reply = session.workerClient().exchange("PHONE_WORKFLOW", payload)
            check(reply.optString("type") == "ACK" && reply.optString("for") == "PHONE_WORKFLOW" &&
                reply.optString("id") == payload.optString("id")) {
                reply.optString("reason", "Director did not acknowledge the workflow")
            }
            reply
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
        generation++
        session.close()
        relay?.close()
        relay = null
        socketWorker.shutdownNow()
    }
}
