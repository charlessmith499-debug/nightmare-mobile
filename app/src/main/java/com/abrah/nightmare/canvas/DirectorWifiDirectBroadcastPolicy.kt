package com.abrah.nightmare.canvas

/** Fail closed on missing network state; unrelated broadcasts are ignored. */
internal object DirectorWifiDirectBroadcastPolicy {
    enum class Action { IGNORE, REFRESH, DISCONNECT }

    fun decide(isConnectionChanged: Boolean, isConnected: Boolean?): Action =
        when {
            !isConnectionChanged -> Action.IGNORE
            isConnected == true -> Action.REFRESH
            else -> Action.DISCONNECT
        }
}
