package com.abrah.nightmare.canvas

/** Fail closed on missing network state; unrelated broadcasts are ignored. */
internal object DirectorWifiDirectBroadcastPolicy {
    enum class Action { IGNORE, REFRESH, DISCONNECT }
    enum class GroupInfo { CONNECT, WAIT_FOR_GROUP, REVOKE }

    /** The immediate connect-initiation probe may precede group formation.
     * Never authorize a socket until Android confirms a client group and owner.
     * A lost established group or an invalid connected broadcast always revokes.
     */
    fun groupInfo(formed: Boolean, isOwner: Boolean, hostPresent: Boolean,
                  initiationProbe: Boolean, previouslyConfirmed: Boolean): GroupInfo = when {
        formed && !isOwner && hostPresent -> GroupInfo.CONNECT
        !formed && initiationProbe && !previouslyConfirmed -> GroupInfo.WAIT_FOR_GROUP
        else -> GroupInfo.REVOKE
    }

    fun decide(isConnectionChanged: Boolean, isConnected: Boolean?): Action =
        when {
            !isConnectionChanged -> Action.IGNORE
            isConnected == true -> Action.REFRESH
            else -> Action.DISCONNECT
        }
}
