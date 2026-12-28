package com.abrah.nightmare.canvas

import android.graphics.Bitmap
import com.abrah.nightmare.BackendHost
import com.abrah.nightmare.DirectorAbi113Bundle
import com.abrah.nightmare.ModelCatalog
import com.abrah.nightmare.Node
import com.abrah.nightmare.NodeCtx
import com.abrah.nightmare.Value
import com.abrah.nightmare.npu.FilmJoin
import com.abrah.nightmare.npu.H3Node
import com.abrah.nightmare.npu.WanVideoNode
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Runs only inside the phone's generation owner with its normal NodeCtx.
 * Never launch a second backend from a connection callback. The owner must
 * cancel the active SSE request on Stop, as for a manual video node.
 */
internal object DirectorQueueWorker {
    private val exclusive = Mutex()

    suspend fun run(connection: DirectorPhoneConnection, ctx: NodeCtx, node: Node, negative: String, initialQueue: JSONObject? = null): File? =
        exclusive.withLock {
            DirectorH3WireRequest.requireVerifiedBuild()
            val android = requireNotNull(ctx.android)
            check(DirectorAbi113Bundle.activeRuntimeVerified(android)) {
                "Director ABI 113 native runtime is not active and verified"
            }
            require(ctx.host === BackendHost && node.type == H3Node.name)
            withContext(Dispatchers.IO) { consume(connection, ctx, node, negative, initialQueue) }
        }

    /** An authenticated socket alone is insufficient: the tablet must ACK settings. */
    private fun requireSettingsAck(reply: JSONObject) {
        require(reply.optString("type") == "ACK" && reply.optString("for") == "H3_SETTINGS") {
            "Director did not acknowledge current H3 settings"
        }
    }

    private suspend fun consume(connection: DirectorPhoneConnection, ctx: NodeCtx, node: Node, negative: String, initialQueue: JSONObject?): File? {
        val android = requireNotNull(ctx.android)
        var peer = connection.workerClient()
        val outputs = File(android.noBackupFilesDir, "director-output-v1")
        val cache = File(android.cacheDir, "director-media-v1")
        val (w,h) = H3Node.framesTo(node)
        val settings = DirectorH3WireRequest.Settings(w, h, H3Node.framesOf(node.params), WanVideoNode.H3.fps)
        // The tablet must know the actual selected phone engine settings before
        // leasing any shot. A rejected/missing ACK is not a successful sync.
        val job = currentCoroutineContext()
        suspend fun reconnect(lost: IOException) {
            if (!connection.retryAuthenticatedSocket(peer)) throw lost
            var restored: DirectorBridgeClient? = null
            for (attempt in 0 until 30) {
                job.ensureActive()
                restored = runCatching { connection.workerClient() }.getOrNull()
                if (restored != null) break
                delay(500)
            }
            peer = restored ?: throw lost
            requireSettingsAck(peer.sendSettings(settings.width, settings.height, settings.frames, settings.fps.toDouble()))
        }
        suspend fun <T> recoverExchange(block: (DirectorBridgeClient) -> T): T {
            return try { block(peer) } catch (lost: IOException) {
                reconnect(lost)
                job.ensureActive()
                block(peer)
            }
        }
        try {
            requireSettingsAck(peer.sendSettings(settings.width, settings.height, settings.frames, settings.fps.toDouble()))
        } catch (lost: IOException) {
            reconnect(lost)
        }
        var project: String? = null
        val continuation = DirectorQueueContinuation()
        // Preserve the active tablet lease across socket replacement. A reconnect
        // must retransmit the same revision, never pull and skip an unacked clip.
        // The tablet owns the lease, but the phone must remember its exact
        // revision across process death before consuming media or rendering.
        val lease = DirectorPendingLease(File(android.noBackupFilesDir, "director-pending-v1.json"))
        val assembly = DirectorPendingAssembly.inDirectory(android.noBackupFilesDir)
        var pendingShot: JSONObject? = lease.load()
        val pendingAssembly = assembly.load()
        check(pendingShot == null || pendingAssembly == null) { "Conflicting Director recovery journals" }
        // The fsync-persisted lease takes priority over any preflight envelope.
        // Never replay that stale envelope after the tablet acknowledges the
        // recovered revision; the next request must be pulled afresh.
        var firstReply = pendingAssembly ?: DirectorQueuePreflight.initialEnvelope(pendingShot != null, initialQueue)
        while (true) {
            job.ensureActive()
            // A broken TCP socket must not discard a completed local checkpoint.
            // Reconnect only on I/O failure; the tablet remains the lease owner.
            // Re-pulling the same revision lets recoverOutput() resend its bytes.
            val reply = try {
                if (runCatching { connection.workerClient() }.getOrNull() !== peer)
                    throw IOException("Director socket was replaced")
                pendingShot?.let { JSONObject().put("type", "QUEUED").put("payload", it) }
                    ?: firstReply?.also { firstReply = null }
                    ?: peer.pull()
            } catch (lost: IOException) {
                reconnect(lost)
                continue
            }
            if (reply.opt("type") == "EMPTY") {
                // Give the tablet's durable scheduler time to dispatch the next
                // shot or assembly while the run still owns its wake lock.
                // Only a real receipt arms this grace period.
                if (continuation.waitAfterEmpty()) {
                    delay(DirectorQueueContinuation.POLL_MS)
                    continue
                }
                return null
            }
            check(reply.opt("type") == "QUEUED")
            continuation.requestReceived()
            com.abrah.nightmare.RunWakeLock.renew()
            val request = reply.getJSONObject("payload")
            val projectId = request.getString("project_id")
            require(project == null || projectId == project) { "Director project changed during generation" }
            project = projectId
            // Assembly is a terminal queue command, not a SHOT_READY lease.
            // Do not send it through the shot validator or the worker will
            // never return the final movie after the last clip.
            if (request.optString("type") == "PROJECT_ASSEMBLE") {
                check(pendingShot == null && lease.load() == null) {
                    "Cannot assemble while a shot revision is still leased"
                }
                assembly.save(reply)
                try {
                    return connection.assembleProject(reply, settings, peer) { !job[kotlinx.coroutines.Job]!!.isActive }
                } catch (lost: IOException) {
                    // The finished film is content-addressed on disk. Recover
                    // the authenticated socket and retry this exact assembly
                    // envelope instead of waiting for a new user Render press.
                    reconnect(lost)
                    firstReply = reply
                    continue
                }
            }
            require(request.opt("type") == "SHOT_READY" && request.opt("require_clip") == true)
            // Durable before the first media byte is requested. A restarted
            // worker resumes this revision and cannot skip to the next shot.
            require(assembly.load() == null) { "A Director film is still pending publication" }
            lease.save(request)
            pendingShot = JSONObject(request.toString())
            ctx.say("Director shot ${request.getInt("index") + 1}, revision ${request.getInt("revision")}")
            fun stopForCorrection() {
                // Match the normal Run/Stop ordering: interrupt the backend
                // SSE before unwinding the generation coroutine. The idle
                // monitor acknowledges cancellation only after this owner ends.
                com.abrah.nightmare.Backend.abortInFlight()
                throw kotlinx.coroutines.CancellationException("Director tablet requested shot correction")
            }
            // A correction may have been requested after idle preflight
            // durably saved this lease, but before loading the H3 model.
            val initialLeaseState = recoverExchange { it.leaseState(request) }
            if (initialLeaseState in setOf("cancel_requested", "cancelled")) stopForCorrection()
            check(initialLeaseState in setOf("active", "completed")) {
                "Tablet no longer recognizes the durable Director shot revision"
            }
            fun status(state: String, percent: Int) {
                val ack = peer.sendRenderStatus(projectId, state, request.getString("shot_id"),
                    percent, request.getInt("revision"))
                require(ack.opt("type") == "ACK" && ack.opt("for") == "RENDER_STATUS" &&
                    ack.opt("project_id") == projectId &&
                    ack.opt("shot_id") == request.getString("shot_id") &&
                    ack.opt("revision") is Number &&
                    (ack.get("revision") as Number).toDouble() == request.getInt("revision").toDouble()) {
                    "Director status acknowledgement does not match the active shot revision"
                }
                if (ack.opt("cancel_requested") == true) stopForCorrection()
            }
            // Telemetry is optional, but coroutine cancellation is not. A Stop
            // request must interrupt the worker even if status delivery fails.
            fun bestEffortStatus(state: String, percent: Int) {
                try {
                    status(state, percent)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    job.ensureActive()
                }
            }
            // A rendered output is immutable and keyed by project/shot/revision.
            // On retry, deliver its retained bytes directly: the tablet may
            // already have revoked asset downloads after committing a receipt.
            val retained = DirectorMediaTransfer.recoverOutput(outputs, request)
            check(initialLeaseState != "completed" || retained != null) {
                "Tablet already accepted this revision, but its retained phone output is missing"
            }
            val saved = retained ?: run {
                // Status is best-effort telemetry. The authenticated asset
                // exchange and the final revision receipt, not progress ACKs,
                // determine whether a leased shot may advance.
                bestEffortStatus("receiving", 0)
                val media = try {
                    peer.downloadQueuedMedia(request, cache)
                } catch (lost: IOException) {
                    // The lease is still owned by the tablet and pendingShot
                    // remains pinned to this exact revision. Keep verified
                    // partial media in the content-addressed cache; reconnect
                    // and resume rather than pulling a different shot.
                    reconnect(lost)
                    peer.downloadQueuedMedia(request, cache)
                }
                bestEffortStatus("media_ready", 0)
                val shot = DirectorH3WireRequest.prepareLive(request, media, settings,
                    File(android.cacheDir, "director-preflight.nmv1").absolutePath)
                val spec = if (shot.wire.has("director_identities")) ModelCatalog.MINIMAX_H3_REF else ModelCatalog.MINIMAX_H3
                check(spec.installed(android)) { "Install the selected Director H3 model first" }
                val heartbeat = DirectorRenderHeartbeat()
                val prompt = Value.Prompt(shot.wire.getString("prompt"),negative)
                // Keep status and correction responsive even when the sampler
                // emits no progress (model launch, a thermal hold, encoding).
                val ports = heartbeat.watch(
                    report = { report ->
                        val ack = recoverExchange {
                            it.sendRenderStatus(projectId, report.status, shot.shotId, report.percent, shot.revision)
                        }
                        ack.optBoolean("cancel_requested")
                    },
                    abort = { com.abrah.nightmare.Backend.abortInFlight() },
                ) {
                    com.abrah.nightmare.BatteryHeat.awaitDirectorReady(
                        android, ctx, heartbeat::cooling, heartbeat::batteryHold)
                    check(ctx.switchKey?.invoke(WanVideoNode.keyFor(node, spec)) == true) { "H3 model launch failed" }
                    currentCoroutineContext().ensureActive()
                    heartbeat.phase("generating")
                    WanVideoNode.runClip(ctx,node,mapOf("prompt" to prompt),spec,null,shot,
                        directorHeatChanged = heartbeat::cooling, directorBatteryChanged = heartbeat::batteryHold) { update ->
                        heartbeat.progress(update.step, update.total)
                    }
                }
                job.ensureActive()
                val video = ports.getValue("video") as Value.Video
                val clip = File(video.path)
                check(video.frames == settings.frames && video.w == w && video.h == h &&
                    FilmJoin.frames(clip) == settings.frames && FilmJoin.fpsOf(clip) == settings.fps)
                val frame = ports.getValue(WanVideoNode.LAST_FRAME) as Value.Image
                val bitmap = checkNotNull(ctx.images.get(frame.id))
                check(bitmap.width == w && bitmap.height == h)
                val png = File.createTempFile("ending-", ".png", android.cacheDir)
                try {
                    png.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) }
                    val receipt = JSONObject().put("type","SHOT_COMPLETE").put("version",1)
                        .put("project_id",projectId).put("shot_id",shot.shotId).put("revision",shot.revision)
                        .put("clip_uri","phone://$projectId/${shot.shotId}/r${shot.revision}")
                        .put("ending_frames",JSONArray().put("end.png"))
                    DirectorMediaTransfer.retain(outputs, receipt, listOf(png), clip)
                } finally { png.delete() }
            }
            job.ensureActive()
            // Check again before sending a finished clip; the phone may have
            // received a correction request between sampler progress events.
            val deliveryState = recoverExchange { it.leaseState(request) }
            if (deliveryState in setOf("cancel_requested", "cancelled")) stopForCorrection()
            check(deliveryState in setOf("active", "completed")) {
                "Tablet no longer recognizes this Director result revision"
            }
            // Validate the retained artifact again before transmitting any
            // bytes. A damaged checkpoint must never be acknowledged as a
            // completed render, even when it was valid when first saved.
            val verified = DirectorMediaTransfer.savedOutput(outputs, request)
                ?: throw IllegalStateException("Director output checkpoint is missing or corrupt")
            require(verified.result.toString() == saved.result.toString()) {
                "Director shot receipt changed before delivery"
            }
            val receipt = try {
                peer.submitRenderedShot(verified.result, verified.frames, verified.clip)
            } catch (lost: IOException) {
                // The verified clip and ending frame are already durable. The
                // next authenticated lease will retransmit, not regenerate.
                reconnect(lost)
                continue
            }
            require(receipt.opt("type") == "RECEIVED" &&
                receipt.opt("project_id") == projectId &&
                receipt.opt("shot_id") == request.getString("shot_id") &&
                receipt.opt("revision") is Number &&
                (receipt.get("revision") as Number).toLong() == request.getInt("revision").toLong()) {
                "Director did not acknowledge the exact rendered shot revision"
            }
            // The exact revision is committed by the tablet; only now may the
            // worker lease the next shot in the automatic sequence.
            lease.clear(request)
            pendingShot = null
            continuation.receiptCommitted()
            // Completion is reported only after the tablet has committed the
            // exact shot revision. A telemetry failure must not rerender it.
            bestEffortStatus("completed", 100)
        }
    }
}
