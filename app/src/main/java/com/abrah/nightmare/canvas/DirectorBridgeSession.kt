package com.abrah.nightmare.canvas

import org.json.JSONObject
import java.io.Closeable

/**
 * Wi-Fi Direct connection coordinator. Reserve the group-owner generation on
 * the Android callback thread, then open the TCP socket on a worker. Group loss
 * revokes that generation without waiting for blocking network I/O.
 * No rendering or shot execution is permitted here.
 */
class DirectorBridgeSession(private val onState: (String) -> Unit) : Closeable {
    private var client: DirectorBridgeClient? = null
    private var pairing: String? = null
    private var ownerAddress: String? = null
    private var generation = 0L
    private var connecting = false

    internal class PendingOwner internal constructor(
        internal val generation: Long,
        internal val config: String,
    )

    @Synchronized
    fun setPairing(pairingJson: String) {
        close()
        val json = JSONObject(pairingJson)
        DirectorBridgeClient.checkProtocol(json)
        require(json.optString("transport") == "wifi_direct" &&
            json.optInt("port") == DirectorBridgeClient.PORT &&
            json.optString("host").isNotBlank() &&
            json.optString("token").length >= 16)
        pairing = pairingJson
        onState("waiting_for_group")
    }

    // Only the callback confirming the current Wi-Fi Direct owner can reserve
    // a socket-open ticket. A queued worker cannot create its own reservation.
    @Synchronized
    internal fun reserveGroupOwner(host: String): PendingOwner? {
        val config = pairing ?: return null
        val expected = JSONObject(config).optString("host")
        if (host != expected) {
            close()
            onState("owner_mismatch")
            return null
        }
        ownerAddress = host
        if (client != null || connecting) return null
        connecting = true
        return PendingOwner(++generation, config)
    }

    internal fun openReservedOwner(pending: PendingOwner) {
        synchronized(this) {
            if (pending.generation != generation || !connecting) return
        }
        // No lock around the socket connect; group loss/re-pair can revoke it.
        val opened = try {
            connectWhenListening(pending).let { candidate ->
                try { candidate.authenticate(); candidate }
                catch (error: Exception) { candidate.close(); throw error }
            }
        } catch (error: Exception) {
            synchronized(this) {
                if (pending.generation == generation && connecting) {
                    connecting = false
                    onState("disconnected")
                }
            }
            return
        }
        synchronized(this) {
            if (pending.generation != generation || !connecting || pairing != pending.config) {
                opened.close()
                return
            }
            connecting = false
            client = opened
            onState("connected")
        }
    }

    // Retry only TCP rendezvous failures, never failed authentication.
    private fun connectWhenListening(pending: PendingOwner): DirectorBridgeClient {
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(45)
        while (true) {
            synchronized(this) {
                check(pending.generation == generation && connecting) { "Director connection revoked" }
            }
            try {
                return DirectorBridgeClient.connect(pending.config, 2000)
            } catch (error: java.io.IOException) {
                if (System.nanoTime() >= deadline) throw error
                Thread.sleep(750)
            }
        }
    }

    // Synchronous entry point for non-Android callers and loopback tests.
    fun onGroupOwner(host: String) {
        reserveGroupOwner(host)?.let(::openReservedOwner)
    }

    // The worker must stay bound to this socket. A replacement pairing may
    // never inherit the previous peer's in-flight result or telemetry.
    @Synchronized internal fun workerClient(): DirectorBridgeClient =
        checkNotNull(client) { "Director bridge disconnected" }

    private fun <T> exchangeActive(block: (DirectorBridgeClient) -> T): T {
        val active = synchronized(this) {
            client ?: throw IllegalStateException("Director bridge disconnected")
        }
        val result = try { block(active) } catch (error: Exception) {
            synchronized(this) {
                if (client === active) {
                    if (error is java.io.IOException) {
                        // A lost TCP reply is not evidence that Android's
                        // confirmed Wi-Fi Direct group has disappeared.
                        revokeSocket(keepOwner = true)
                        onState("disconnected")
                    } else onGroupLost()
                }
            }
            throw error
        }
        synchronized(this) {
            check(client === active) { "Director bridge connection was revoked" }
        }
        return result
    }

    fun submitRenderedShot(result: JSONObject, frames: List<java.io.File>, clip: java.io.File,
                           retainIn: java.io.File? = null): JSONObject = exchangeActive { active ->
        if (retainIn == null) active.submitRenderedShot(result, frames, clip)
        else {
            // Capture the authenticated socket before any disk I/O. Re-pairing
            // closes it and must never redirect this output to the new peer.
            val saved = DirectorMediaTransfer.retain(retainIn, result, frames, clip)
            active.submitRenderedShot(saved.result, saved.frames, saved.clip)
        }
    }

    fun submitShotResult(result: JSONObject, images: org.json.JSONArray): JSONObject =
        exchangeActive { it.submitShotResult(result, images) }

    internal fun stageAssemblySoundtrack(envelope: JSONObject, expected: DirectorBridgeClient,
                                         cache: java.io.File) {
        exchangeActive { active ->
            check(active === expected) { "Director socket changed" }
            require(envelope.optString("type") == "QUEUED")
            val filename = envelope.getString("filename")
            require(Regex("PROJECT_ASSEMBLE_[a-f0-9]{64}[.]json").matches(filename))
            val key = filename.removePrefix("PROJECT_ASSEMBLE_").removeSuffix(".json")
            val request = envelope.getJSONObject("payload")
            require(request.optString("type") == "PROJECT_ASSEMBLE")
            DirectorMediaTransfer.downloadAssemblySoundtrack(cache, request, key) {
                active.exchange("ASSEMBLY_AUDIO_CHUNK", it)
            }
        }
    }

    internal fun finishAssembly(envelope: JSONObject, expected: DirectorBridgeClient, assemble: (JSONObject, String) -> java.io.File): java.io.File =
        exchangeActive { active ->
            check(active === expected) { "Director socket changed" }
            require(envelope.get("type") == "QUEUED")
            val filename = envelope.getString("filename")
            require(Regex("PROJECT_ASSEMBLE_[a-f0-9]{64}[.]json").matches(filename))
            val key = filename.removePrefix("PROJECT_ASSEMBLE_").removeSuffix(".json")
            val request = envelope.getJSONObject("payload")
            val version = request.opt("version")
            require(request.get("type") == "PROJECT_ASSEMBLE" && version is Number && version.toDouble() == 1.0)
            val project = request.getString("project_id")
            val file = assemble(request, key)
            check(file.isFile && file.length() > 0)
            val digest = DirectorMediaTransfer.hash(file)
            val reply = active.exchange("PROJECT_COMPLETE", JSONObject().put("project_id",project)
                .put("assembly_id",key).put("sha256",digest).put("bytes",file.length()))
            check(reply.opt("type") == "RECEIVED" && reply.opt("project_id") == project &&
                reply.opt("assembly_id") == key && reply.opt("sha256") == digest) {
                "Director did not acknowledge the assembled film"
            }
            file
        }

    fun pull(): JSONObject = exchangeActive { it.pull() }

    fun downloadQueuedMedia(payload: JSONObject, directory: java.io.File): Map<String, java.io.File> =
        exchangeActive { it.downloadQueuedMedia(payload, directory) }

    fun sendSettings(width: Int, height: Int, frames: Int, fps: Double): JSONObject =
        exchangeActive { it.sendSettings(width, height, frames, fps) }

    fun sendSettingsUnavailable(): JSONObject =
        exchangeActive { it.sendSettingsUnavailable() }

    fun sendRenderStatus(projectId: String, status: String, shotId: String, progress: Int, revision: Int): JSONObject =
        exchangeActive { it.sendRenderStatus(projectId, status, shotId, progress, revision) }

    @Synchronized
    fun onGroupLost() {
        revokeSocket()
        onState("disconnected")
    }

    @Synchronized
    internal fun reserveRetry(expected: DirectorBridgeClient? = null): PendingOwner? {
        val host = ownerAddress ?: return null
        // A redundant retry cannot revoke a newly authenticated replacement
        // or invalidate a socket-open operation already queued on the worker.
        if (connecting || (expected != null && client != null && client !== expected)) return null
        // A transport read/write may fail while the stale socket is still
        // registered as active. Revoke that socket generation without revoking
        // the authenticated pairing or Android Wi-Fi Direct group owner.
        val old = client
        client = null
        connecting = false
        generation++
        runCatching { old?.close() }
        return reserveGroupOwner(host)
    }

    fun retryConnection() {
        reserveRetry()?.let(::openReservedOwner)
    }

    @Synchronized internal fun retryAlreadyActive(expected: DirectorBridgeClient?): Boolean =
        ownerAddress != null && (connecting || (expected != null && client != null && client !== expected))

    private fun revokeSocket(keepOwner: Boolean = false) {
        generation++
        connecting = false
        val old = client
        client = null
        if (!keepOwner) ownerAddress = null
        runCatching { old?.close() }
    }

    @Synchronized
    override fun close() {
        revokeSocket()
        pairing = null
    }
}
