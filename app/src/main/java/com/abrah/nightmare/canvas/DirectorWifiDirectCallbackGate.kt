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
