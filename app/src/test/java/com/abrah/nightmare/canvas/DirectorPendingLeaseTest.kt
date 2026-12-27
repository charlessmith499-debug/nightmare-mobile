package com.abrah.nightmare.canvas

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class DirectorPendingLeaseTest {
    private fun shot(revision: Int = 1): JSONObject = JSONObject()
        .put("type", "SHOT_READY").put("version", 1).put("require_clip", true)
        .put("project_id", "project").put("shot_id", "shot_0001")
        .put("revision", revision).put("shot", JSONObject())
        .put("references", JSONObject())
        .put("media_manifest", JSONObject().put("version", 1).put("assets", JSONArray()))

    @Test fun processRestartResumesExactRevisionAndCannotAdvanceWithoutReceipt() {
        val root = kotlin.io.path.createTempDirectory("director-lease").toFile()
        try {
            val journal = File(root, "pending.json")
            DirectorPendingLease(journal).save(shot())
            val restarted = DirectorPendingLease(journal)
            assertEquals(1, restarted.load()!!.getInt("revision"))
            assertThrows(IllegalArgumentException::class.java) { restarted.save(shot(2)) }
            assertThrows(IllegalArgumentException::class.java) { restarted.clear(shot(2)) }
            assertEquals(1, restarted.load()!!.getInt("revision"))
            restarted.clear(shot())
            assertNull(DirectorPendingLease(journal).load())
            restarted.save(shot(2))
            assertEquals(2, restarted.load()!!.getInt("revision"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun damagedJournalFailsClosedRatherThanPullingAnotherShot() {
        val root = kotlin.io.path.createTempDirectory("director-lease-damage").toFile()
        try {
            val journal = File(root, "pending.json")
            journal.writeText("{")
            assertThrows(Exception::class.java) { DirectorPendingLease(journal).load() }
            assertThrows(Exception::class.java) { DirectorPendingLease(journal).save(shot()) }
            assertEquals("{", journal.readText())
        } finally {
            root.deleteRecursively()
        }
    }
}
