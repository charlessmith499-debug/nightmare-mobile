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

    @Test fun godotJsonNumericVersionCanBeJournaledWithoutAcceptingCoercions() {
        val root = kotlin.io.path.createTempDirectory("director-lease-wire").toFile()
        try {
            val lease = DirectorPendingLease(File(root, "lease.json"))
            val godot = shot(2).put("version", 1.0).put("revision", 2.0)
            lease.save(godot)
            assertEquals(2, lease.load()!!.getInt("revision"))
            lease.clear(lease.load()!!)
            for (bad in listOf("1", 1.5, 2, true)) {
                assertThrows(IllegalArgumentException::class.java) { lease.save(shot().put("version", bad)) }
            }
        } finally { root.deleteRecursively() }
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
    @Test fun authenticatedPreflightHandoffSurvivesRestartBeforeWorkerStarts() {
        val root = kotlin.io.path.createTempDirectory("director-preflight").toFile()
        try {
            val journal = File(root, "pending.json")
            val authenticatedEnvelope = JSONObject().put("type", "QUEUED")
                .put("payload", shot(4))
            // The idle connection monitor commits the exact lease before the
            // generation owner can start, including if Android kills the app.
            DirectorPendingLease(journal).save(authenticatedEnvelope.getJSONObject("payload"))
            val resumed = DirectorPendingLease(journal).load()!!
            assertEquals("project", resumed.getString("project_id"))
            assertEquals("shot_0001", resumed.getString("shot_id"))
            assertEquals(4, resumed.getInt("revision"))
            assertThrows(IllegalArgumentException::class.java) {
                DirectorPendingLease(journal).save(shot(5))
            }
            // Only a matching tablet-acknowledged result releases this lease.
            DirectorPendingLease(journal).clear(resumed)
            assertNull(DirectorPendingLease(journal).load())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun recoversFsyncedUncommittedLeaseWithoutAdvancingRevision() {
        val root = kotlin.io.path.createTempDirectory("director-lease-interrupted").toFile()
        try {
            val journal = File(root, "pending.json")
            File(root, "pending.json.tmp").writeText(shot(7).toString())
            val recovered = DirectorPendingLease(journal)
            assertEquals(7, recovered.load()!!.getInt("revision"))
            assertTrue(journal.isFile)
            assertFalse(File(root, "pending.json.tmp").exists())
            assertThrows(IllegalArgumentException::class.java) { recovered.save(shot(8)) }
            recovered.clear(shot(7))
        } finally { root.deleteRecursively() }
    }

    @Test fun committedLeaseWinsOverOrphanedDifferentRevision() {
        val root = kotlin.io.path.createTempDirectory("director-lease-stale-tmp").toFile()
        try {
            val journal = File(root, "pending.json")
            journal.writeText(shot(3).toString())
            File(root, "pending.json.tmp").writeText(shot(4).toString())
            assertEquals(3, DirectorPendingLease(journal).load()!!.getInt("revision"))
            assertFalse(File(root, "pending.json.tmp").exists())
        } finally { root.deleteRecursively() }
    }

    @Test fun damagedUncommittedLeaseFailsClosed() {
        val root = kotlin.io.path.createTempDirectory("director-lease-bad-tmp").toFile()
        try {
            val journal = File(root, "pending.json")
            File(root, "pending.json.tmp").writeText("{")
            assertThrows(Exception::class.java) { DirectorPendingLease(journal).load() }
            assertFalse(journal.exists())
        } finally { root.deleteRecursively() }
    }

}
