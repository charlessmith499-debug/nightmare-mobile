package com.abrah.nightmare.canvas

import org.json.JSONObject

/**
 * Authenticated queue handoff policy. EMPTY never starts the generation owner.
 * A shot lease must be durably journaled before the owner receives it.
 * Assembly is terminal and has its own publication journal.
 */
internal object DirectorQueuePreflight {
    /** A durable lease supersedes a potentially stale preflight envelope. */
    fun initialEnvelope(hasDurableLease: Boolean, queued: JSONObject?): JSONObject? =
        if (hasDurableLease) null else queued

    fun shouldPoll(connected: Boolean, busy: Boolean, paused: Boolean): Boolean =
        connected && !busy && !paused

    /** Final assembly is authenticated queue work, not native H3 generation. */
    fun dispatch(envelope: JSONObject?, renderReady: Boolean): String? = when (
        envelope?.optJSONObject("payload")?.optString("type")
    ) {
        "PROJECT_ASSEMBLE" -> "film"
        "SHOT_READY" -> if (renderReady) "shot" else null
        else -> null
    }

    /**
     * Only the idle generation owner may settle a tablet stop request.
     * The phone's durable lease is removed strictly after the matching tablet
     * cancellation ACK. A completed receipt wins instead and retains the lease
     * so that the verified output can be retried normally.
     */
    fun reconcileCancellation(client: DirectorBridgeClient, lease: DirectorPendingLease): Boolean {
        val pending = lease.load()
        if (pending != null) {
            val state = client.leaseState(pending)
            if (state == "cancel_requested" || state == "cancelled") {
                if (client.acknowledgeCancellation(pending) == "cancelled") {
                    lease.clear(pending)
                    return true
                }
            }
            return false
        }
        val request = client.pollCancellation() ?: return false
        client.acknowledgeCancellation(request)
        return true
    }

    fun pendingEnvelope(lease: DirectorPendingLease, assembly: DirectorPendingAssembly): JSONObject? {
        val shot = lease.load()
        val film = assembly.load()
        check(shot == null || film == null) { "Conflicting Director recovery journals" }
        return film ?: shot?.let { JSONObject().put("type", "QUEUED").put("payload", it) }
    }

    /** Both automatic pickup and explicit Receive use the same durable journal.
     * Never issue another PULL while either a shot or a film is pending.
     */
    fun acquire(lease: DirectorPendingLease, assembly: DirectorPendingAssembly,
                pull: () -> JSONObject): JSONObject? =
        accept(pendingEnvelope(lease, assembly) ?: pull(), lease, assembly)

    /** Manual Receive can stage media even while rendering is paused or the
     * native runtime is unavailable. It cannot start generation or release a
     * lease. A completed revision needs delivery recovery, not a new download.
     */
    fun stageReceive(client: DirectorBridgeClient, lease: DirectorPendingLease,
                     cache: java.io.File): Int? {
        val shot = requireNotNull(lease.load()) { "No durable Director shot to receive" }
        val state = client.leaseState(shot)
        if (state == "completed") return null
        require(state == "active") { "Shot is no longer active; wait for tablet cancellation to settle" }
        val files = client.downloadQueuedMedia(shot, cache)
        val ack = client.sendRenderStatus(shot.getString("project_id"), "media_ready",
            shot.getString("shot_id"), 0, shot.getInt("revision"))
        // A forged or stale status ACK must not mark media ready for a
        // different shot. The automatic render worker enforces this same
        // exact-revision contract; manual Receive must not bypass it.
        require(ack.optString("type") == "ACK" &&
            ack.optString("for") == "RENDER_STATUS" &&
            ack.optString("project_id") == shot.getString("project_id") &&
            ack.optString("shot_id") == shot.getString("shot_id") &&
            ack.opt("revision") is Number &&
            (ack.get("revision") as Number).toLong() == shot.getInt("revision").toLong()) {
            "Director media-ready acknowledgement does not match the active shot revision"
        }
        require(!ack.optBoolean("cancel_requested")) { "Tablet requested shot correction; wait for cancellation" }
        return files.values.toSet().size
    }

    fun accept(envelope: JSONObject?, lease: DirectorPendingLease, assembly: DirectorPendingAssembly? = null): JSONObject? {
        if (envelope == null || envelope.optString("type") == "EMPTY") return null
        require(envelope.optString("type") == "QUEUED") {
            "Unexpected Director queue envelope"
        }
        val payload = envelope.getJSONObject("payload")
        when (payload.optString("type")) {
            "SHOT_READY" -> {
                require(assembly?.load() == null) { "A Director film is still pending publication" }
                val existing = lease.load()
                require(existing == null || (
                    existing.optString("project_id") == payload.optString("project_id") &&
                    existing.optString("shot_id") == payload.optString("shot_id") &&
                    existing.optInt("revision", -1) == payload.optInt("revision", -2) &&
                    existing.toString() == payload.toString()
                )) { "Refusing to overwrite an unacknowledged Director shot lease" }
                if (existing == null) lease.save(payload)
            }
            "PROJECT_ASSEMBLE" -> {
                require(lease.load() == null) {
                    "Cannot assemble while an unacknowledged shot is leased"
                }
                val version = payload.opt("version")
                require(version is Number && version.toDouble() == 1.0)
                require(payload.optString("project_id").matches(Regex("[A-Za-z0-9_-]{1,128}")))
                assembly?.save(envelope)
            }
            else -> throw IllegalArgumentException("Unsupported Director queue request")
        }
        return envelope
    }
}


/** The normal phone Run/Stop controls own automatic Director pickup.
 * A tablet correction cancels the generation without calling userStop(),
 * so it can advance to the corrected revision after the cancellation ACK.
 * A user Stop survives a transient disconnect and is only cleared by Run.
 */
internal class DirectorRunGate {
    var connected = false
        private set
    var paused = false
        private set
    var ownsRun = false
        private set

    fun connectionChanged(ready: Boolean) { connected = ready }
    fun started() { ownsRun = true }
    fun finished() { ownsRun = false }
    fun userStop() { if (ownsRun) paused = true }
    fun failed() { if (ownsRun) paused = true }

    /** true means Run belongs to the paired tablet, not a separate canvas job. */
    fun handleRunButton(): Boolean {
        if (!connected) return false
        paused = false
        return true
    }
}

/** The real tablet schedules its next immutable request asynchronously after
 * committing a receipt. Keep the generation owner awake across that short
 * handoff, but never hold it indefinitely when the tablet pauses or goes idle.
 * An initial EMPTY still releases the owner immediately.
 */
internal class DirectorQueueContinuation(private val maxWaitPolls: Int = 16) {
    init { require(maxWaitPolls > 0) }
    private var remaining = 0
    fun receiptCommitted() { remaining = maxWaitPolls }
    fun requestReceived() { remaining = 0 }
    fun waitAfterEmpty(): Boolean {
        if (remaining == 0) return false
        remaining--
        return true
    }
    companion object { const val POLL_MS = 750L }
}
