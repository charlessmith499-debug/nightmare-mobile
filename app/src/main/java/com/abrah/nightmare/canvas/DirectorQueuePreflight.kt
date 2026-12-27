package com.abrah.nightmare.canvas

import org.json.JSONObject

/**
 * Authenticated queue handoff policy. EMPTY never starts the generation owner.
 * A shot lease must be durably journaled before the owner receives it.
 * Assembly is terminal and is never written into the shot lease journal.
 */
internal object DirectorQueuePreflight {
    /** A durable lease supersedes a potentially stale preflight envelope. */
    fun initialEnvelope(hasDurableLease: Boolean, queued: JSONObject?): JSONObject? =
        if (hasDurableLease) null else queued

    fun shouldPoll(connected: Boolean, busy: Boolean, paused: Boolean): Boolean =
        connected && !busy && !paused

    fun accept(envelope: JSONObject?, lease: DirectorPendingLease): JSONObject? {
        if (envelope == null || envelope.optString("type") == "EMPTY") return null
        require(envelope.optString("type") == "QUEUED") {
            "Unexpected Director queue envelope"
        }
        val payload = envelope.getJSONObject("payload")
        when (payload.optString("type")) {
            "SHOT_READY" -> {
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
                require(payload.opt("version") == 1)
                require(payload.optString("project_id").matches(Regex("[A-Za-z0-9_-]{1,128}")))
            }
            else -> throw IllegalArgumentException("Unsupported Director queue request")
        }
        return envelope
    }
}
