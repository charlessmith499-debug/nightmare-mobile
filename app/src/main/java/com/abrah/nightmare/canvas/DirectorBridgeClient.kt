package com.abrah.nightmare.canvas

import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.Closeable
import java.io.InputStreamReader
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
    private val input = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
    private val output = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))

    companion object {
        const val PORT = 47651
        private const val MAX_REPLY_CHARS = 65_536
        fun connect(pairingJson: String, timeoutMs: Int = 5_000): DirectorBridgeClient {
            val pairing = JSONObject(pairingJson)
            require(pairing.optString("transport") == "wifi_direct") { "Unsupported Director transport" }
            require(pairing.optInt("port") == PORT) { "Unexpected Director port" }
            val host = pairing.getString("host")
            val token = pairing.getString("token")
            require(token.length >= 16 && host.isNotBlank()) { "Invalid Director pairing credentials" }
            require(timeoutMs in 100..30_000) { "Invalid connection timeout" }
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress(host, PORT), timeoutMs)
                socket.soTimeout = timeoutMs
                return DirectorBridgeClient(socket, token)
            } catch (error: Exception) {
                socket.close()
                throw error
            }
        }
    }

    @Synchronized
    fun exchange(type: String, payload: JSONObject? = null): JSONObject {
        require(type in setOf("PULL", "H3_SETTINGS", "RENDER_STATUS")) {
            "Unsupported phone-originated Director message"
        }
        val request = JSONObject().put("token", token).put("type", type)
        if (payload != null) request.put("payload", payload)
        output.write(request.toString())
        output.newLine()
        output.flush()
        val line = input.readLine() ?: throw java.io.EOFException("Director disconnected")
        require(line.length <= MAX_REPLY_CHARS) { "Director reply exceeds control limit" }
        val reply = JSONObject(line)
        require(reply.optString("type") in setOf("EMPTY", "QUEUED", "ACK", "ERROR")) {
            "Unexpected Director reply"
        }
        return reply
    }

    fun pull(): JSONObject = exchange("PULL")
    fun sendSettings(width: Int, height: Int, frames: Int, fps: Double): JSONObject {
        require(width > 0 && height > 0 && frames > 0 && fps.isFinite() && fps > 0)
        return exchange("H3_SETTINGS", JSONObject()
            .put("width", width).put("height", height).put("frames", frames).put("fps", fps))
    }
    fun sendRenderStatus(projectId: String, status: String, shotId: String, progress: Int): JSONObject {
        require(projectId.isNotBlank() && progress in 0..100)
        return exchange("RENDER_STATUS", JSONObject()
            .put("project_id", projectId).put("status", status)
            .put("shot_id", shotId).put("progress_percent", progress))
    }
    override fun close() = socket.close()
}
