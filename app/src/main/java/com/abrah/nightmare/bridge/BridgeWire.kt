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
    fun digest(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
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

    fun write(socket:SSLSocket, bytes:ByteArray) {
        require(bytes.size in 1..MAX)
        DataOutputStream(socket.outputStream.buffered()).apply {
            writeInt(bytes.size)
            write(bytes)
            flush()
        }
    }
    fun read(socket:SSLSocket):ByteArray {
        val input=DataInputStream(socket.inputStream.buffered())
        val size=input.readInt()
        require(size in 1..MAX)
        return ByteArray(size).also(input::readFully)
    }
    private const val MAX=8*1024*1024
}
