package com.abrah.nightmare.canvas

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class DirectorQueuePreflightTest {
    @Test fun filmFinalizationDoesNotRequireH3Readiness() {
        val film = queued(JSONObject().put("type", "PROJECT_ASSEMBLE").put("project_id", "film"))
        val shot = queued(shot())
        assertEquals("film", DirectorQueuePreflight.dispatch(film, false))
        assertEquals("film", DirectorQueuePreflight.dispatch(film, true))
        assertNull(DirectorQueuePreflight.dispatch(shot, false))
        assertEquals("shot", DirectorQueuePreflight.dispatch(shot, true))
        assertNull(DirectorQueuePreflight.dispatch(null, true))
    }

    private fun shot(revision: Int = 1) = JSONObject()
        .put("type", "SHOT_READY").put("version", 1).put("require_clip", true)
        .put("project_id", "film").put("shot_id", "shot_0001")
        .put("revision", revision).put("shot", JSONObject())
        .put("references", JSONObject()).put("media_manifest", JSONObject())
    private fun queued(payload: JSONObject) =
        JSONObject().put("type", "QUEUED").put("payload", payload)

    private fun withCancellationPeer(states: List<Pair<String,Int>>, block: (DirectorBridgeClient) -> Unit) {
        val server = java.net.ServerSocket(DirectorBridgeClient.PORT, 1, java.net.InetAddress.getByName("127.0.0.1"))
        server.soTimeout = 5000
        val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            val handled = executor.submit<Int> {
                server.accept().use { socket ->
                    socket.soTimeout = 5000
                    val reader = socket.getInputStream().bufferedReader()
                    val writer = socket.getOutputStream().bufferedWriter()
                    for ((state, revision) in states) {
                        val request = JSONObject(reader.readLine())
                        assertEquals("1234567890123456", request.getString("token"))
                        val payload = request.getJSONObject("payload")
                        assertEquals("film", payload.getString("project_id"))
                        assertEquals("shot_0001", payload.getString("shot_id"))
                        val reply = JSONObject().put("type", "ACK").put("for", request.getString("type"))
                            .put("project_id", "film").put("shot_id", "shot_0001")
                            .put("revision", revision).put("state", state)
                        writer.write(reply.toString())
                        writer.newLine()
                        writer.flush()
                    }
                    states.size
                }
            }
            val pairing = """{"bridge_version":1,"transport":"wifi_direct","host":"127.0.0.1","port":47651,"token":"1234567890123456"}"""
            DirectorBridgeClient.connect(pairing).use(block)
            assertEquals(states.size, handled.get(8, java.util.concurrent.TimeUnit.SECONDS))
        } finally {
            server.close()
            executor.shutdownNow()
        }
    }

    @Test fun cancellationRequiresMatchingDurableAckBeforeRelease() {
        val root = kotlin.io.path.createTempDirectory("preflight-cancel").toFile()
        try {
            val file = File(root, "lease.json")
            val lease = DirectorPendingLease(file)
            lease.save(shot(4))
            withCancellationPeer(listOf("cancel_requested" to 4, "cancelled" to 5)) { client ->
                assertThrows(IllegalArgumentException::class.java) {
                    DirectorQueuePreflight.reconcileCancellation(client, lease)
                }
            }
            assertEquals(4, DirectorPendingLease(file).load()!!.getInt("revision"))
            // A completed receipt wins the race; retain the exact lease for
            // normal retry rather than abandoning an already accepted clip.
            withCancellationPeer(listOf("cancel_requested" to 4, "completed" to 4)) { client ->
                assertFalse(DirectorQueuePreflight.reconcileCancellation(client, lease))
            }
            assertEquals(4, DirectorPendingLease(file).load()!!.getInt("revision"))
            // Simulate process death after tablet committed cancellation but
            // before the phone received its acknowledgement.
            withCancellationPeer(listOf("cancelled" to 4, "cancelled" to 4)) { client ->
                assertTrue(DirectorQueuePreflight.reconcileCancellation(client, DirectorPendingLease(file)))
            }
            assertNull(DirectorPendingLease(file).load())
            DirectorQueuePreflight.accept(queued(shot(5)), lease)
            assertEquals(5, lease.load()!!.getInt("revision"))
        } finally { root.deleteRecursively() }
    }


    @Test fun authenticatedCalendarCannotAdvanceUntilEveryShotReceiptIsCommitted() {
        val root = kotlin.io.path.createTempDirectory("director-calendar-lease").toFile()
        try {
            val lease = DirectorPendingLease(File(root, "lease.json"))
            val assembly = DirectorPendingAssembly.inDirectory(root)
            val first = shot(1)
            val second = shot(1).put("shot_id", "shot_0002")
            val finalDigest = "e".repeat(64)
            val film = queued(JSONObject().put("type", "PROJECT_ASSEMBLE")
                .put("version", 1).put("project_id", "film"))
                .put("filename", "PROJECT_ASSEMBLE_$finalDigest.json")
            assertEquals("QUEUED", DirectorQueuePreflight.accept(queued(first), lease, assembly)!!.getString("type"))
            assertThrows(IllegalArgumentException::class.java) {
                DirectorQueuePreflight.accept(queued(second), lease, assembly)
            }
            assertThrows(IllegalArgumentException::class.java) {
                DirectorQueuePreflight.accept(film, lease, assembly)
            }
            assertEquals("shot_0001", DirectorPendingLease(File(root, "lease.json")).load()!!.getString("shot_id"))
            lease.clear(first)
            DirectorQueuePreflight.accept(queued(second), lease, assembly)
            assertThrows(IllegalArgumentException::class.java) {
                DirectorQueuePreflight.accept(film, lease, assembly)
            }
            lease.clear(second)
            DirectorQueuePreflight.accept(film, lease, assembly)
            assertNull(lease.load())
            assertEquals(film.toString(), DirectorQueuePreflight.pendingEnvelope(lease, assembly)!!.toString())
            assertThrows(IllegalArgumentException::class.java) {
                DirectorQueuePreflight.accept(queued(first), lease, assembly)
            }
            DirectorPendingAssembly.inDirectory(root).clearForFilm("film-$finalDigest.mp4")
            assertNull(DirectorQueuePreflight.pendingEnvelope(lease, assembly))
        } finally { root.deleteRecursively() }
    }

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
                .put("version", 1.0).put("project_id", "film"))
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

    @Test fun normalStopAndRunControlTheDirectorGenerationOwner() {
        val gate = DirectorRunGate()
        assertFalse(gate.handleRunButton()) // ordinary disconnected Run
        gate.connectionChanged(true)
        gate.started()
        gate.userStop()
        assertTrue(gate.paused)
        gate.finished()
        gate.connectionChanged(false)
        assertFalse(gate.handleRunButton()) // normal canvas is still usable offline
        assertTrue(gate.paused)
        gate.connectionChanged(true)
        assertFalse(DirectorQueuePreflight.shouldPoll(gate.connected, false, gate.paused))
        assertTrue(gate.handleRunButton())  // paired Run resumes tablet pickup
        assertFalse(gate.paused)
        gate.started()
        gate.finished() // tablet correction, not a phone user Stop
        assertTrue(DirectorQueuePreflight.shouldPoll(gate.connected, false, gate.paused))
        gate.started()
        gate.failed() // e.g. missing H3 model must not retry every 1.5s
        gate.finished()
        assertTrue(gate.paused)
        assertTrue(gate.handleRunButton())
        assertFalse(gate.paused)
    }
    @Test fun acknowledgedAssemblySurvivesRestartUntilMatchingFilmPublication() {
        val root = kotlin.io.path.createTempDirectory("preflight-film").toFile()
        try {
            val lease = DirectorPendingLease(File(root, "lease.json"))
            val key = "a".repeat(64)
            val filename = "PROJECT_ASSEMBLE_$key.json"
            val envelope = queued(JSONObject().put("type", "PROJECT_ASSEMBLE")
                .put("version", 1).put("project_id", "film")).put("filename", filename)
            DirectorQueuePreflight.accept(envelope, lease, DirectorPendingAssembly.inDirectory(root))
            val reopened = DirectorPendingAssembly.inDirectory(root)
            assertEquals(envelope.toString(), DirectorQueuePreflight.pendingEnvelope(lease, reopened)!!.toString())
            assertThrows(IllegalArgumentException::class.java) {
                DirectorQueuePreflight.accept(queued(shot()), lease, reopened)
            }
            assertThrows(IllegalArgumentException::class.java) {
                reopened.clearForFilm("film-${"b".repeat(64)}.mp4")
            }
            assertEquals(envelope.toString(), reopened.load()!!.toString())
            reopened.clearForFilm("film-$key.mp4")
            assertNull(DirectorQueuePreflight.pendingEnvelope(lease, reopened))
        } finally { root.deleteRecursively() }
    }

    @Test fun manualAndAutomaticReceiveShareAnExactDurableHandoff() {
        val root = kotlin.io.path.createTempDirectory("receive-handoff").toFile()
        try {
            val lease = DirectorPendingLease(File(root, "lease.json"))
            val assembly = DirectorPendingAssembly.inDirectory(root)
            var pulls = 0
            val first = DirectorQueuePreflight.acquire(lease, assembly) { pulls++; queued(shot(7)) }!!
            val recovered = DirectorQueuePreflight.acquire(DirectorPendingLease(File(root, "lease.json")), assembly) {
                error("Manual Receive must not pull over the active lease")
            }!!
            assertEquals(first.getJSONObject("payload").toString(), recovered.getJSONObject("payload").toString())
            assertEquals(1, pulls)
        } finally { root.deleteRecursively() }
    }

    @Test fun heartbeatPreservesProgressWhileCoolingAndDoesNotRegress() {
        val heartbeat = DirectorRenderHeartbeat()
        assertEquals(DirectorRenderHeartbeat.Report("loading_model", 0), heartbeat.snapshot())
        heartbeat.phase("generating")
        heartbeat.progress(2, 4)
        heartbeat.cooling(true)
        heartbeat.progress(0, 4)
        assertEquals(DirectorRenderHeartbeat.Report("cooling", 50), heartbeat.snapshot())
        heartbeat.cooling(false)
        heartbeat.progress(4, 4)
        assertEquals(DirectorRenderHeartbeat.Report("generating", 99), heartbeat.snapshot())
    }

    @Test fun heartbeatRetriesTelemetryFailureAndStopsAfterWorkReturns() = kotlinx.coroutines.runBlocking {
        val heartbeat = DirectorRenderHeartbeat()
        val reports = java.util.concurrent.atomic.AtomicInteger()
        val aborted = java.util.concurrent.atomic.AtomicBoolean()
        val response = heartbeat.watch(intervalMs = 10, report = {
            if (reports.incrementAndGet() == 1) throw java.io.IOException("network unavailable")
            false
        }, abort = { aborted.set(true) }) {
            kotlinx.coroutines.withTimeout(3_000) {
                while (reports.get() < 2) kotlinx.coroutines.delay(10)
                "retained clip"
            }
        }
        val after = reports.get()
        kotlinx.coroutines.delay(50)
        assertEquals("retained clip", response)
        assertEquals(after, reports.get())
        assertFalse(aborted.get())
    }

    @Test fun independentBatteryAndThermalHoldsMustBothClearBeforeResume() {
        fun DirectorSafetyHold.sample(c: Double?, low: Boolean?) = update(true, c, 45.0, 40.0, true, low)
        val both = DirectorSafetyHold().sample(46.0, true)
        assertTrue(both.cooling && both.lowBattery && both.paused)
        val coolingCleared = both.sample(40.0, true)
        assertFalse(coolingCleared.cooling)
        assertTrue(coolingCleared.paused)
        assertTrue(coolingCleared.sample(null, null).paused)
        assertFalse(coolingCleared.sample(39.0, false).paused)
        val powerCleared = both.sample(42.0, false)
        assertTrue(powerCleared.cooling && powerCleared.paused)
        assertFalse(powerCleared.lowBattery)
        assertFalse(powerCleared.sample(40.0, false).paused)
        assertFalse(DirectorSafetyHold().update(false, 50.0, 45.0, 40.0, false, true).paused)
    }

    @Test fun batteryHoldKeepsTheLastSamplerProgressUntilAllHoldsClear() {
        val heartbeat = DirectorRenderHeartbeat()
        heartbeat.phase("generating")
        heartbeat.progress(2, 4)
        heartbeat.batteryHold(true)
        assertEquals(DirectorRenderHeartbeat.Report("battery_hold", 50), heartbeat.snapshot())
        heartbeat.cooling(true)
        assertEquals(DirectorRenderHeartbeat.Report("cooling", 50), heartbeat.snapshot())
        heartbeat.cooling(false)
        assertEquals(DirectorRenderHeartbeat.Report("battery_hold", 50), heartbeat.snapshot())
        heartbeat.batteryHold(false)
        assertEquals(DirectorRenderHeartbeat.Report("generating", 50), heartbeat.snapshot())
    }

    @Test fun streamAbortFailureRemainsTabletCorrectionRatherThanH3Failure() {
        val aborts = java.util.concurrent.atomic.AtomicInteger()
        assertThrows(kotlinx.coroutines.CancellationException::class.java) {
            kotlinx.coroutines.runBlocking {
                val inFlight = kotlinx.coroutines.CompletableDeferred<Unit>()
                val heartbeat = DirectorRenderHeartbeat()
                heartbeat.watch(intervalMs = 10, report = {
                    inFlight.await()
                    true
                }, abort = { aborts.incrementAndGet(); Unit }) {
                    inFlight.complete(Unit)
                    try { kotlinx.coroutines.awaitCancellation() }
                    catch (_: kotlinx.coroutines.CancellationException) { throw java.io.IOException("SSE interrupted") }
                }
            }
        }
        assertEquals(1, aborts.get())
    }

    @Test fun continuationWaitsOnlyAfterReceiptAndIsBounded() {
        val grace = DirectorQueueContinuation(maxWaitPolls = 3)
        assertFalse(grace.waitAfterEmpty())
        grace.receiptCommitted()
        assertTrue(grace.waitAfterEmpty())
        grace.requestReceived()
        assertFalse(grace.waitAfterEmpty())
        grace.receiptCommitted()
        repeat(3) { assertTrue(grace.waitAfterEmpty()) }
        assertFalse(grace.waitAfterEmpty())
        assertFalse(grace.waitAfterEmpty())
    }

}
