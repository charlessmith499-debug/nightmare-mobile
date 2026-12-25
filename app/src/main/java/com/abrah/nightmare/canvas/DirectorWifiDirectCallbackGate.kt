package com.abrah.nightmare.canvas

/** Reject asynchronous callbacks from disconnected or superseded Wi-Fi Direct attempts. */
internal class DirectorWifiDirectCallbackGate {
    @Volatile private var generation = 0
    @Volatile var active = false
        private set

    @Synchronized fun begin(): Int {
        generation++
        active = true
        return generation
    }

    @Synchronized fun end() {
        generation++
        active = false
    }

    @Synchronized fun current(): Int = generation

    @Synchronized fun accept(attempt: Int): Boolean = active && attempt == generation
}
