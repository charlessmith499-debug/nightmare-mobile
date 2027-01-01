package com.abrah.nightmare.canvas

import org.json.JSONObject
import java.io.BufferedWriter
import java.io.Closeable
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Phone-side transport for the Director tablet's authenticated line-delimited TCP protocol.
 * This class deliberately cannot invoke H3 or start rendering: ABI 112 remains fail-closed.
 * Call on a background thread after Android Wi-Fi Direct pairing is established.
 */
class DirectorBridgeClient private constructor(
    private val socket: Socket,
    private val token: String,
) : Closeable {
    // Buffered reads avoid a socket syscall per byte while receiving thousands
    // of authenticated media chunks. exchange() remains synchronized and bounded.
    private val input = java.io.BufferedInputStream(socket.getInputStream(), 64 * 1024)
    private val output = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))

    companion object {
        const val PROTOCOL_VERSION = 1
        fun checkProtocol(pairing: JSONObject) {
            require(pairing.opt("bridge_version") == PROTOCOL_VERSION) {
                "Incompatible Director bridge version. Update both applications and pair again."
            }
        }
        internal fun pairingProof(token: String, role: String, nonce: String): String {
            val mac = javax.crypto.Mac.getInstance("HmacSHA256")
            mac.init(javax.crypto.spec.SecretKeySpec(token.toByteArray(Charsets.UTF_8), "HmacSHA256"))
            return mac.doFinal("nightmare-director-pair-v1:$role:$nonce".toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it.toInt() and 255) }
        }

        const val PORT = 47651
        private const val MAX_CONTROL_REPLY_CHARS = 65_536
        private const val MAX_QUEUED_REPLY_CHARS = 1_048_576
        internal fun validateTransport(pairing: JSONObject) {
            val transport = pairing.optString("transport")
            val port = pairing.optInt("port")
            require((transport == "wifi_direct" && port == PORT) ||
                (transport == "bluetooth" && pairing.optString("host") == "127.0.0.1" && port in 1024..65535)) {
                "Unsupported or invalid Director transport"
            }
        }
        fun connect(pairingJson: String, timeoutMs: Int = 5_000): DirectorBridgeClient {
            val pairing = JSONObject(pairingJson)
            checkProtocol(pairing)
            validateTransport(pairing)
            val bluetooth = pairing.optString("transport") == "bluetooth"
            val host = pairing.getString("host")
            val port = pairing.getInt("port")
            val token = pairing.getString("token")
            if (bluetooth) require(DirectorBluetoothWire.validToken(token)) { "Invalid Bluetooth session token" }
            // Wi-Fi Direct pairing supplies a numeric group-owner address, not a
            // hostname. Never allow DNS to redirect a token-bearing connection.
            val octets = host.split(".")
            require(octets.size == 4 && octets.all {
                it.isNotEmpty() && it.length <= 3 && it.all(Char::isDigit) &&
                    (it.toIntOrNull()?.let { number -> number in 0..255 } == true)
            } && token.length in 16..256 &&
                token.all { it.isLetterOrDigit() || it == '-' || it == '_' }) {
                "Invalid Director pairing credentials"
            }
            require(timeoutMs in 100..30_000) { "Invalid connection timeout" }
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress(host, port), timeoutMs)
                // RFCOMM is slower than Wi-Fi and may need time to reconnect
                // through the private relay. Keep bounded reads on both paths.
                socket.soTimeout = if (bluetooth) 30_000 else timeoutMs
                return DirectorBridgeClient(socket, token)
            } catch (error: Exception) {
                socket.close()
                throw error
            }
        }
    }

    /** Verify both peers know the copied pairing secret before reporting ready. */
    @Synchronized
    internal fun authenticate() {
        val nonce = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val request = JSONObject().put("bridge_version", PROTOCOL_VERSION).put("type", "PAIR")
            .put("nonce", nonce).put("proof", pairingProof(token, "phone", nonce))
        val reply = sendRequest(request, MAX_CONTROL_REPLY_CHARS)
        val expected = pairingProof(token, "tablet", nonce)
        require(reply.optString("type") == "ACK" && reply.optString("for") == "PAIR" &&
            reply.optString("nonce") == nonce && java.security.MessageDigest.isEqual(
                expected.toByteArray(Charsets.US_ASCII), reply.optString("proof").toByteArray(Charsets.US_ASCII)
            )) { "Director pairing authentication failed" }
    }

    @Synchronized
    fun exchange(type: String, payload: JSONObject? = null): JSONObject {
        require(type in setOf("PULL", "PHONE_WORKFLOW", "WORKFLOW_BEGIN", "WORKFLOW_CHUNK", "WORKFLOW_COMMIT", "H3_SETTINGS", "RENDER_STATUS", "SHOT_COMPLETE", "PROJECT_COMPLETE", "ASSET_CHUNK", "ASSEMBLY_AUDIO_CHUNK", "FRAME_CHUNK", "SHOT_LEASE_STATE", "CANCEL_POLL", "SHOT_CANCEL_ACK", "SHOT_PACKAGE_VALIDATED")) {
            "Unsupported phone-originated Director message"
        }
        val request = JSONObject().put("bridge_version", PROTOCOL_VERSION).put("token", token).put("type", type)
        if (payload != null) {
            if (type == "SHOT_COMPLETE") {
                request.put("result", payload.getJSONObject("result"))
                request.put("images", payload.getJSONArray("images"))
            } else request.put("payload", payload)
        }
        // Final validation includes PNG decoding and an atomic disk commit on
        // the tablet; keep a bounded but adequate timeout for that one step.
        val previousTimeout = socket.soTimeout
        if (type == "WORKFLOW_COMMIT") socket.soTimeout = maxOf(previousTimeout, 90_000)
        try {
            return sendRequest(request, if (type == "PULL") MAX_QUEUED_REPLY_CHARS else MAX_CONTROL_REPLY_CHARS)
        } finally {
            if (!socket.isClosed) runCatching { socket.soTimeout = previousTimeout }
        }
    }

    private fun sendRequest(request: JSONObject, maxReplyChars: Int): JSONObject {
        output.write(request.toString())
        output.newLine()
        output.flush()
        // Bound memory while reading, not after readLine has already buffered an untrusted reply.
        val replyBytes = java.io.ByteArrayOutputStream()
        while (true) {
            val next = input.read()
            if (next == -1) throw java.io.EOFException("Director disconnected")
            if (next == 10) break
            require(replyBytes.size() < maxReplyChars) { "Director reply exceeds control limit" }
            replyBytes.write(next)
        }
        val line = replyBytes.toByteArray().toString(Charsets.UTF_8).trimEnd('\r')
        val reply = JSONObject(line)
        require(reply.optString("type") in setOf("EMPTY", "QUEUED", "ACK", "ERROR", "RECEIVED", "ASSET_CHUNK", "ASSEMBLY_AUDIO_CHUNK")) {
            "Unexpected Director reply"
        }
        return reply
    }

    /** Send a portable workflow in hash-bound resumable chunks. Each chunk
     * has its own ACK; unrelated control exchanges can interleave safely.
     * Recalling this method with the exact payload resumes its durable prefix. */
    fun uploadWorkflow(payload: JSONObject, progress: (Int) -> Unit = {}): JSONObject {
        val id = payload.getString("id")
        require(Regex("[a-f0-9]{32}").matches(id))
        val content = payload.toString().toByteArray(Charsets.UTF_8)
        require(content.size in 1..24 * 1024 * 1024)
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(content)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val descriptor = JSONObject().put("id", id).put("sha256", hash).put("bytes", content.size)
        fun acknowledged(reply: JSONObject, kind: String): Int {
            check(reply.optString("type") == "ACK" && reply.optString("for") == kind &&
                reply.optString("id") == id && reply.optString("sha256") == hash &&
                (reply.opt("bytes") as? Number)?.toDouble() == content.size.toDouble()) {
                reply.optString("reason", "Director did not acknowledge $kind")
            }
            val offset = reply.opt("next_offset") as? Number ?: error("Invalid workflow acknowledgement")
            val next = offset.toDouble()
            check(next.isFinite() && next == next.toInt().toDouble() && next in 0.0..content.size.toDouble())
            val n = next.toInt()
            check(n == content.size || n % DirectorMediaTransfer.CHUNK_BYTES == 0)
            return n
        }
        val begin = exchange("WORKFLOW_BEGIN", descriptor)
        var offset = acknowledged(begin, "WORKFLOW_BEGIN")
        progress((offset.toLong() * 100 / content.size).toInt().coerceAtMost(99))
        if (begin.optBoolean("complete")) {
            check(offset == content.size)
            progress(100)
            return begin
        }
        while (offset < content.size) {
            val end = minOf(offset + DirectorMediaTransfer.CHUNK_BYTES, content.size)
            val part = java.util.Base64.getEncoder().encodeToString(content.copyOfRange(offset, end))
            val next = JSONObject(descriptor.toString()).put("offset", offset).put("base64", part)
            val ack = acknowledged(exchange("WORKFLOW_CHUNK", next), "WORKFLOW_CHUNK")
            check(ack >= end) { "Director did not retain the workflow chunk" }
            offset = ack
            progress((offset.toLong() * 100 / content.size).toInt().coerceAtMost(99))
        }
        val committed = exchange("WORKFLOW_COMMIT", descriptor)
        check(acknowledged(committed, "WORKFLOW_COMMIT") == content.size && committed.optBoolean("complete"))
        progress(100)
        return committed
    }

    fun pull(): JSONObject = exchange("PULL")
    private fun leaseIdentity(request: JSONObject): JSONObject {
        val safeId = Regex("[A-Za-z0-9_-]{1,128}")
        val project = request.optString("project_id")
        val shot = request.optString("shot_id")
        val revision = request.opt("revision")
        require(safeId.matches(project) && safeId.matches(shot) && revision is Number &&
            revision.toDouble().isFinite() && revision.toDouble() in 1.0..Int.MAX_VALUE.toDouble() &&
            revision.toDouble() == kotlin.math.floor(revision.toDouble()))
        return JSONObject().put("project_id", project).put("shot_id", shot).put("revision", revision.toInt())
    }

    private fun leaseReply(kind: String, request: JSONObject, allowed: Set<String>): String {
        val identity = leaseIdentity(request)
        val reply = exchange(kind, identity)
        val revision = reply.opt("revision")
        val state = reply.optString("state")
        require(reply.optString("type") == "ACK" && reply.optString("for") == kind &&
            reply.optString("project_id") == identity.getString("project_id") &&
            reply.optString("shot_id") == identity.getString("shot_id") &&
            revision is Number && revision.toDouble() == identity.getInt("revision").toDouble() &&
            state in allowed) { "Invalid Director lease acknowledgement" }
        return state
    }

    fun leaseState(request: JSONObject): String = leaseReply("SHOT_LEASE_STATE", request,
        setOf("active", "completed", "cancel_requested", "cancelled", "unknown"))

    /** Call only after the generation owner has stopped. The tablet must
     * persist the exact terminal receipt before the phone releases its lease. */
    fun acknowledgeCancellation(request: JSONObject): String = leaseReply("SHOT_CANCEL_ACK", request,
        setOf("cancelled", "completed"))

    fun pollCancellation(): JSONObject? {
        val reply = exchange("CANCEL_POLL")
        if (reply.optString("type") == "EMPTY") return null
        require(reply.optString("type") == "QUEUED")
        val request = reply.getJSONObject("payload")
        val version = request.opt("version")
        require(request.optString("type") == "SHOT_CANCEL_REQUEST" && version is Number && version.toDouble() == 1.0)
        leaseIdentity(request)
        return request
    }

    private fun settingsAcknowledgement(reply: JSONObject): JSONObject {
        require(reply.opt("type") == "ACK" && reply.opt("for") == "H3_SETTINGS") {
            "Director did not acknowledge phone H3 settings"
        }
        return reply
    }

    fun sendSettings(width: Int, height: Int, frames: Int, fps: Double): JSONObject {
        require(width in 256..4096 && height in 256..4096 &&
            width % 32 == 0 && height % 32 == 0 &&
            frames in 1..1000 && fps.isFinite() && fps > 0 && fps <= 240.0) {
            "Invalid H3 settings for Director bridge"
        }
        return settingsAcknowledgement(exchange("H3_SETTINGS", JSONObject()
            .put("width", width).put("height", height).put("frames", frames).put("fps", fps)))
    }
    fun sendSettingsUnavailable(): JSONObject =
        settingsAcknowledgement(exchange("H3_SETTINGS", JSONObject().put("available", false)))

    fun sendRenderStatus(projectId: String, status: String, shotId: String, progress: Int, revision: Int): JSONObject {
        require(projectId.matches(Regex("[A-Za-z0-9_-]{1,128}")) &&
            shotId.matches(Regex("[A-Za-z0-9_-]{1,128}")) &&
            status.matches(Regex("[a-z_]{1,40}")) &&
            progress in 0..100 && revision > 0) { "Invalid render status" }
        val reply = exchange("RENDER_STATUS", JSONObject()
            .put("project_id", projectId).put("status", status)
            .put("shot_id", shotId).put("progress_percent", progress).put("revision", revision))
        require(reply.opt("type") == "ACK" && reply.opt("for") == "RENDER_STATUS" &&
            reply.opt("project_id") == projectId && reply.opt("shot_id") == shotId &&
            reply.opt("revision") is Number &&
            (reply.get("revision") as Number).toDouble() == revision.toDouble()) {
            "Mismatched Director render status acknowledgement"
        }
        return reply
    }
    /**
     * Transfers only an already-produced result. This API cannot launch a render.
     * Images must be supplied as authenticated base64 frames matching ending_frames.
     */
    @Synchronized
    fun submitRenderedShot(result: org.json.JSONObject, frames: List<java.io.File>, clip: java.io.File): org.json.JSONObject {
        val receipt = JSONObject(result.toString())
        val descriptors = DirectorMediaTransfer.sendFrames(receipt, frames, clip) { exchange("FRAME_CHUNK", it) }
        return submitShotResult(receipt, descriptors)
    }

    fun submitShotResult(result: JSONObject, images: org.json.JSONArray): JSONObject {
        require(result.optString("type") == "SHOT_COMPLETE") { "Invalid shot result type" }
        require(result.opt("version") == 1 && (result.opt("clip_uri") as? String)?.isNotBlank() == true) {
            "Missing clip or unsupported shot result version"
        }
        val revision = result.opt("revision")
        val validRevision = revision is Number && revision.toDouble().isFinite() &&
            revision.toDouble() >= 1.0 && revision.toDouble() <= Int.MAX_VALUE.toDouble() &&
            revision.toDouble() == kotlin.math.floor(revision.toDouble())
        val safeId = Regex("[A-Za-z0-9_-]{1,128}")
        require(safeId.matches(result.optString("project_id")) &&
            safeId.matches(result.optString("shot_id")) && validRevision) {
            "Invalid shot result identity"
        }
        require(images.length() in 1..8) { "Invalid ending-frame count" }
        val reply = exchange("SHOT_COMPLETE", JSONObject().put("result", result).put("images", images))
        if (reply.optString("type") == "ERROR") return reply
        val acknowledged = reply.opt("revision")
        require(reply.optString("type") == "RECEIVED" && reply.opt("project_id") == result.opt("project_id") &&
            reply.opt("shot_id") == result.opt("shot_id") && acknowledged is Number &&
            acknowledged.toDouble() == (revision as Number).toDouble()) { "Mismatched shot completion acknowledgement" }
        return reply
    }
    /** Downloads and durably validates the exact scene package before the
     * caller may prepare H3 guidance. A lost ACK is safe to retry. Legacy
     * queued requests remain compatible with their existing media-ready ACK. */
    fun downloadQueuedMedia(payload: JSONObject, directory: java.io.File): Map<String, java.io.File> {
        val files = DirectorMediaTransfer.download(payload, directory) { exchange("ASSET_CHUNK", it) }
        payload.optJSONObject("scene_package")?.let { descriptor ->
            val identity = leaseIdentity(payload).put("sha256", descriptor.getString("sha256"))
            val ack = exchange("SHOT_PACKAGE_VALIDATED", identity)
            require(ack.optString("type") == "ACK" && ack.optString("for") == "SHOT_PACKAGE_VALIDATED" &&
                ack.opt("project_id") == identity.get("project_id") &&
                ack.opt("shot_id") == identity.get("shot_id") &&
                (ack.opt("revision") as? Number)?.toDouble() == identity.getInt("revision").toDouble() &&
                ack.opt("sha256") == identity.get("sha256")) {
                "Director did not acknowledge the validated scene package"
            }
            DirectorMediaTransfer.confirmPackageAcknowledgement(payload, directory)
        }
        return files
    }

    override fun close() = socket.close()
}
