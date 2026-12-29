package com.abrah.nightmare.canvas

/** Reject asynchronous callbacks from disconnected or superseded Wi-Fi Direct attempts. */
internal class DirectorWifiDirectCallbackGate {
    @Volatile private var generation = 0
    private var refreshSequence = 0
    @Volatile var active = false
        private set

    @Synchronized fun begin(): Int {
        generation++
        refreshSequence++
        active = true
        return generation
    }

    @Synchronized fun end() {
        generation++
        refreshSequence++
        active = false
    }

    /** Atomically revoke only the attempt whose Android call failed. */
    @Synchronized fun revokeIfCurrent(attempt: Int): Boolean {
        if (!accept(attempt)) return false
        end()
        return true
    }

    /** A stale refresh exception must not tear down a newer connection. */
    @Synchronized fun revokeIfRefreshCurrent(ticket: Pair<Int, Int>): Boolean {
        if (!acceptRefresh(ticket)) return false
        end()
        return true
    }

    @Synchronized fun current(): Int = generation

    @Synchronized fun accept(attempt: Int): Boolean = active && attempt == generation

    @Synchronized fun nextRefresh(): Pair<Int, Int>? {
        if (!active) return null
        refreshSequence++
        return generation to refreshSequence
    }

    @Synchronized fun acceptRefresh(ticket: Pair<Int, Int>): Boolean =
        active && ticket.first == generation && ticket.second == refreshSequence
}

/** Re-invite only the explicitly selected peer after a confirmed Android
 * group disappears. A rejected invite (e.g. BUSY while the tablet re-creates
 * its group) must consume the next retry, not discard the recovery intent.
 * All calls are serialized by DirectorWifiDirectPeer's lifecycle lock. */
internal class DirectorWifiDirectRecovery {
    data class Retry internal constructor(val address: String, val delayMillis: Long)

    private var selected: String? = null
    private var recovering = false
    private var attempts = 0
    private var pending: Retry? = null

    fun select(address: String) {
        cancel()
        selected = address
    }

    fun confirmed() {
        recovering = false
        attempts = 0
        pending = null
    }

    fun groupLost(): Retry? {
        recovering = selected != null
        return next()
    }

    fun inviteFailed(): Retry? = next()

    private fun next(): Retry? {
        val address = selected ?: return null
        if (!recovering || attempts >= 3 || pending != null) return null
        val delay = 1800L shl attempts
        attempts++
        return Retry(address, delay).also { pending = it }
    }

    /** Object identity also rejects a delayed task for a replaced pairing,
     * including an explicit reconnect to the same MAC address. */
    fun take(retry: Retry): String? {
        if (pending !== retry) return null
        pending = null
        return selected
    }

    fun cancel() {
        selected = null
        recovering = false
        attempts = 0
        pending = null
    }
}
