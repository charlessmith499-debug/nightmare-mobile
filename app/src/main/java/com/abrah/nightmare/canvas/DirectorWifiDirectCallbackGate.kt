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
