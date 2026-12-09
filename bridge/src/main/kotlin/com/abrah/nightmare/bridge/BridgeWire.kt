package com.abrah.nightmare.bridge

import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.security.MessageDigest
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

/** The pairing layer must provision a mutually trusted TLS context and store the peer's
 * certificate SHA-256 fingerprint after explicit user verification. Never trust on first use.
 * This transport has no unauthenticated fallback and does not implement discovery/pairing UI. */
internal object BridgeWire {
    const val MAX_PAYLOAD = 16 * 1024 * 1024
    private const val MAGIC = 0x4e444231
    private const val VERSION = 1
    enum class Type { REQUEST, RESULT, ERROR, STREAM_REQUEST, STREAM_RESULT, STREAM_PROGRESS, UPLOAD_REQUEST, UPLOAD_READY }
    data class Message(val type: Type, val job: String, val stage: String, val attempt: Long,
        val adapter: String, val payload: ByteArray)
    fun digest(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
    private fun validId(s: String) = s.length in 1..128 && s.all {
        it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "._:-"
    }
    private fun validate(m: Message) {
        require(validId(m.job) && validId(m.stage) && validId(m.adapter) && m.attempt > 0)
        require(m.payload.size <= MAX_PAYLOAD)
    }
    fun listen(context: SSLContext, bind: InetSocketAddress): SSLServerSocket {
        require(bind.address != null && !bind.address.isAnyLocalAddress)
        return (context.serverSocketFactory.createServerSocket() as SSLServerSocket).apply {
            try {
                needClientAuth = true
                enabledProtocols = enabledProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }.toTypedArray()
                soTimeout = 30_000
                bind(bind)
            } catch (e: Exception) { close(); throw e }
        }
    }
    private fun verify(socket: SSLSocket, pin: ByteArray): SSLSocket {
        try {
            require(pin.size == 32)
            socket.soTimeout = 30_000
            socket.enabledProtocols = socket.enabledProtocols.filter {
                it == "TLSv1.3" || it == "TLSv1.2"
            }.toTypedArray()
            socket.startHandshake()
            require(MessageDigest.isEqual(pin, digest(socket.session.peerCertificates.first().encoded))) {
                "Unpaired peer certificate"
            }
            return socket
        } catch (e: Exception) { socket.close(); throw e }
    }
    fun connect(context: SSLContext, address: InetSocketAddress, peerPin: ByteArray): SSLSocket {
        val socket = context.socketFactory.createSocket() as SSLSocket
        try {
            socket.useClientMode = true
            socket.connect(address, 10_000)
            return verify(socket, peerPin)
        } catch (e: Exception) { socket.close(); throw e }
    }
    fun accept(server: SSLServerSocket, peerPin: ByteArray): SSLSocket =
        verify(server.accept() as SSLSocket, peerPin)
    fun write(out: DataOutputStream, m: Message) {
        validate(m)
        out.writeInt(MAGIC); out.writeInt(VERSION); out.writeByte(m.type.ordinal)
        out.writeUTF(m.job); out.writeUTF(m.stage); out.writeLong(m.attempt)
        out.writeUTF(m.adapter); out.writeInt(m.payload.size); out.write(digest(m.payload))
        out.write(m.payload); out.flush()
    }
    fun read(input: DataInputStream): Message {
        require(input.readInt() == MAGIC && input.readInt() == VERSION) { "Incompatible protocol" }
        val type = Type.values().getOrNull(input.readUnsignedByte()) ?: error("Unknown message")
        val job = input.readUTF(); val stage = input.readUTF(); val attempt = input.readLong()
        val adapter = input.readUTF()
        require(validId(job) && validId(stage) && validId(adapter) && attempt > 0)
        val size = input.readInt()
        require(size in 0..MAX_PAYLOAD) { "Invalid payload length" }
        val hash = ByteArray(32).also { input.readFully(it) }
        val bytes = ByteArray(size).also { input.readFully(it) }
        require(MessageDigest.isEqual(hash, digest(bytes))) { "Payload checksum mismatch" }
        return Message(type, job, stage, attempt, adapter, bytes)
    }
}
