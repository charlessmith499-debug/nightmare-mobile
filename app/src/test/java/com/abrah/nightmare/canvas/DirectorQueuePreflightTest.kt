package com.abrah.nightmare.canvas

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class DirectorQueuePreflightTest {
    private fun shot(revision: Int = 1) = JSONObject()
        .put("type", "SHOT_READY").put("version", 1).put("require_clip", true)
        .put("project_id", "film").put("shot_id", "shot_0001")
        .put("revision", revision).put("shot", JSONObject())
        .put("references", JSONObject()).put("media_manifest", JSONObject())
    private fun queued(payload: JSONObject) =
        JSONObject().put("type", "QUEUED").put("payload", payload)

    @Test fun emptyQueueNeverStartsGenerationOwner() {
        val root = kotlin.io.path.createTempDirectory("preflight-empty").toFile()
        try {
            val lease = DirectorPendingLease(File(root, "lease.json"))
            assertNull(DirectorQueuePreflight.accept(JSONObject().put("type", "EMPTY"), lease))
            assertNull(DirectorQueuePreflight.accept(null, lease))
            assertNull(lease.load())
        } finally { root.deleteRecursively() }
    }

    @Test fun shotIsJournaledBeforeHandoffAndSurvivesRestart() {
        val root = kotlin.io.path.createTempDirectory("preflight-shot").toFile()
        try {
            val file = File(root, "lease.json")
            val accepted = DirectorQueuePreflight.accept(queued(shot(3)), DirectorPendingLease(file))
            assertEquals("QUEUED", accepted!!.getString("type"))
            assertEquals(3, DirectorPendingLease(file).load()!!.getInt("revision"))
            assertThrows(IllegalArgumentException::class.java) {
                DirectorQueuePreflight.accept(queued(shot(4)), DirectorPendingLease(file))
            }
            assertEquals(3, DirectorPendingLease(file).load()!!.getInt("revision"))
        } finally { root.deleteRecursively() }
    }

    @Test fun assemblyCannotOvertakePendingShotAndNeverCreatesShotLease() {
        val root = kotlin.io.path.createTempDirectory("preflight-assembly").toFile()
        try {
            val lease = DirectorPendingLease(File(root, "lease.json"))
            val assembly = queued(JSONObject().put("type", "PROJECT_ASSEMBLE")
                .put("version", 1).put("project_id", "film"))
            assertEquals("QUEUED", DirectorQueuePreflight.accept(assembly, lease)!!.getString("type"))
            assertNull(lease.load())
            lease.save(shot())
            assertThrows(IllegalArgumentException::class.java) {
                DirectorQueuePreflight.accept(assembly, lease)
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun unsupportedEnvelopeAndPayloadFailClosed() {
        val root = kotlin.io.path.createTempDirectory("preflight-invalid").toFile()
        try {
            val lease = DirectorPendingLease(File(root, "lease.json"))
            assertThrows(IllegalArgumentException::class.java) {
                DirectorQueuePreflight.accept(JSONObject().put("type", "ERROR"), lease)
            }
            assertThrows(IllegalArgumentException::class.java) {
                DirectorQueuePreflight.accept(queued(JSONObject().put("type", "UNKNOWN")), lease)
            }
        } finally { root.deleteRecursively() }
    }
    @Test fun stopPausesAutomaticPollingAcrossReconnectUntilExplicitResume() {
        assertTrue(DirectorQueuePreflight.shouldPoll(connected = true, busy = false, paused = false))
        assertFalse(DirectorQueuePreflight.shouldPoll(connected = true, busy = false, paused = true))
        assertFalse(DirectorQueuePreflight.shouldPoll(connected = true, busy = true, paused = false))
        assertFalse(DirectorQueuePreflight.shouldPoll(connected = false, busy = false, paused = false))
        // Reconnection must not silently undo an explicit Stop.
        assertFalse(DirectorQueuePreflight.shouldPoll(connected = true, busy = false, paused = true))
        // Only explicit Render clears the pause.
        assertTrue(DirectorQueuePreflight.shouldPoll(connected = true, busy = false, paused = false))
    }


    @Test fun recoveredLeaseSupersedesStalePreflightEnvelope() {
        val stale = queued(shot())
        assertNull(DirectorQueuePreflight.initialEnvelope(hasDurableLease = true, queued = stale))
        assertEquals(stale, DirectorQueuePreflight.initialEnvelope(hasDurableLease = false, queued = stale))
        assertNull(DirectorQueuePreflight.initialEnvelope(hasDurableLease = false, queued = null))
    }

    @Test fun unacknowledgedShotCannotBeReplacedByAnotherRevision() {
        val root = kotlin.io.path.createTempDirectory("preflight-conflict").toFile()
        try {
            val lease = DirectorPendingLease(File(root, "lease.json"))
            val original = shot()
            DirectorQueuePreflight.accept(queued(original), lease)
            // Repeated preflight of the identical durable revision is idempotent.
            assertEquals("QUEUED", DirectorQueuePreflight.accept(queued(original), lease)!!.getString("type"))
            val conflicting = JSONObject(original.toString())
                .put("revision", original.optInt("revision") + 1)
            assertThrows(IllegalArgumentException::class.java) {
                DirectorQueuePreflight.accept(queued(conflicting), lease)
            }
            assertEquals(original.toString(), lease.load()!!.toString())
        } finally { root.deleteRecursively() }
    }

}
