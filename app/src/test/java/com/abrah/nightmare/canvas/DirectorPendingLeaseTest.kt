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

    @Test fun multiShotCheckpointRequiresExactReceiptBeforeNextShot() {
        val root = kotlin.io.path.createTempDirectory("director-multishot-checkpoint").toFile()
        try {
            val journal = File(root, "pending.json")
            val first = shot(1)
            val second = shot(1).put("shot_id", "shot_0002")
            val third = shot(2).put("shot_id", "shot_0003")
            DirectorPendingLease(journal).save(first)
            assertThrows(IllegalArgumentException::class.java) { DirectorPendingLease(journal).save(second) }
            assertThrows(IllegalArgumentException::class.java) { DirectorPendingLease(journal).clear(second) }
            assertEquals("shot_0001", DirectorPendingLease(journal).load()!!.getString("shot_id"))
            DirectorPendingLease(journal).clear(first)
            DirectorPendingLease(journal).save(second)
            assertThrows(IllegalArgumentException::class.java) { DirectorPendingLease(journal).save(third) }
            DirectorPendingLease(journal).clear(second)
            DirectorPendingLease(journal).save(third)
            assertEquals("shot_0003", DirectorPendingLease(journal).load()!!.getString("shot_id"))
            assertEquals(2, DirectorPendingLease(journal).load()!!.getInt("revision"))
        } finally { root.deleteRecursively() }
    }

    @Test fun terminalFilmAssemblySurvivesRestartAndRejectsWrongPublication() {
        val root = kotlin.io.path.createTempDirectory("director-film-checkpoint").toFile()
        try {
            val digest = "a".repeat(64)
            val filename = "PROJECT_ASSEMBLE_${digest}.json"
            val envelope = JSONObject().put("type", "QUEUED").put("filename", filename)
                .put("payload", JSONObject().put("type", "PROJECT_ASSEMBLE")
                    .put("version", 1).put("project_id", "project"))
            val journal = DirectorPendingAssembly.inDirectory(root)
            journal.save(envelope)
            assertEquals(filename, DirectorPendingAssembly.inDirectory(root).load()!!.getString("filename"))
            assertThrows(IllegalArgumentException::class.java) {
                DirectorPendingAssembly.inDirectory(root).clearForFilm("film-${"b".repeat(64)}.mp4")
            }
            assertThrows(IllegalArgumentException::class.java) {
                journal.save(JSONObject(envelope.toString()).put("filename", "PROJECT_ASSEMBLE_${"b".repeat(64)}.json"))
            }
            assertEquals(filename, journal.load()!!.getString("filename"))
            DirectorPendingAssembly.inDirectory(root).clearForFilm("film-${digest}.mp4")
            assertNull(DirectorPendingAssembly.inDirectory(root).load())
        } finally { root.deleteRecursively() }
    }

    @Test fun interruptedAssemblyTransactionRecoversBeforeAnyNewQueueLease() {
        val root = kotlin.io.path.createTempDirectory("director-assembly-interrupted").toFile()
        try {
            val digest = "c".repeat(64)
            val filename = "PROJECT_ASSEMBLE_${digest}.json"
            val envelope = JSONObject().put("type", "QUEUED").put("filename", filename)
                .put("payload", JSONObject().put("type", "PROJECT_ASSEMBLE")
                    .put("version", 1).put("project_id", "project"))
            val journal = File(root, "director-pending-assembly-v1.json")
            val temporary = File(root, journal.name + ".tmp")
            temporary.writeText(envelope.toString())
            val restored = DirectorPendingAssembly.inDirectory(root).load()
            assertEquals(filename, restored!!.getString("filename"))
            assertTrue(journal.isFile)
            assertFalse(temporary.exists())
            assertThrows(IllegalArgumentException::class.java) {
                DirectorPendingAssembly.inDirectory(root).save(
                    JSONObject(envelope.toString()).put("filename", "PROJECT_ASSEMBLE_${"d".repeat(64)}.json"))
            }
            DirectorPendingAssembly.inDirectory(root).clearForFilm("film-${digest}.mp4")
            assertNull(DirectorPendingAssembly.inDirectory(root).load())
        } finally { root.deleteRecursively() }
    }

    @Test fun damagedAssemblyJournalNeverDisappearsSilentlyOnRestart() {
        val root = kotlin.io.path.createTempDirectory("director-assembly-damaged").toFile()
        try {
            val journal = File(root, "director-pending-assembly-v1.json")
            journal.writeText("{")
            assertThrows(Exception::class.java) { DirectorPendingAssembly.inDirectory(root).load() }
            assertEquals("{", journal.readText())
        } finally { root.deleteRecursively() }
    }

}
