package com.abrah.nightmare.canvas

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import org.json.JSONObject
import java.io.Closeable
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Secure RFCOMM to an explicitly selected bonded tablet. The protocol
 * endpoint is loopback-only; no Wi-Fi group, IP discovery or network access
 * from the other device. Reconnecting must retain the same session token. */
internal class DirectorBluetoothPhoneRelay(private val context: Context, private val address: String) : Closeable {
    companion object {
        fun requiredPermission() = if (Build.VERSION.SDK_INT >= 31) Manifest.permission.BLUETOOTH_CONNECT else Manifest.permission.BLUETOOTH
        fun permitted(context: Context) = context.checkSelfPermission(requiredPermission()) == PackageManager.PERMISSION_GRANTED
        fun adapter(context: Context): BluetoothAdapter =
            requireNotNull(context.getSystemService(BluetoothManager::class.java)?.adapter) { "Bluetooth unavailable" }
        fun bonded(context: Context): List<DirectorDiscoveredPeer> {
            require(permitted(context)) { "Bluetooth permission required" }
            val adapter = adapter(context)
            require(adapter.isEnabled) { "Turn Bluetooth on in Android Settings" }
            return adapter.bondedDevices.sortedBy { it.name ?: it.address }.map {
                DirectorDiscoveredPeer(it.name ?: "Paired device", it.address)
            }
        }
    }
    private val guard = Any()
    private val listener = ServerSocket()
    private val worker = Executors.newSingleThreadExecutor()
    private val timer = Executors.newSingleThreadScheduledExecutor()
    @Volatile private var closed = false
    private var radio: BluetoothSocket? = null
    private var tcp: Socket? = null
    private var token = ""

    private fun openRadio(): Pair<BluetoothSocket, String> {
        val adapter = adapter(context)
        require(permitted(context) && adapter.isEnabled) { "Bluetooth permission or radio unavailable" }
        val device = adapter.bondedDevices.firstOrNull { it.address == address }
            ?: error("Pair the tablet in Android Bluetooth settings first")
        check(device.bondState == BluetoothDevice.BOND_BONDED)
        val socket = device.createRfcommSocketToServiceRecord(DirectorBluetoothWire.UUID)
        synchronized(guard) {
            if (closed) { socket.close(); error("Bluetooth connection cancelled") }
            radio = socket
        }
        val deadline = timer.schedule({ runCatching { socket.close() } }, 20, TimeUnit.SECONDS)
        try {
            socket.connect()
            check(device.bondState == BluetoothDevice.BOND_BONDED && socket.isConnected)
            val shared = DirectorBluetoothWire.readToken(socket.inputStream)
            return socket to shared
        } catch (e: Exception) {
            runCatching { socket.close() }
            throw e
        } finally { deadline.cancel(false) }
    }

    /** Called once on the phone's I/O worker, before publishing a session. */
    fun start(): String {
        val limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(25)
        var prepared: Pair<BluetoothSocket, String>? = null
        var failure: Exception? = null
        while (!closed && prepared == null) {
            try { prepared = openRadio() }
            catch (e: Exception) {
                failure = e
                if (closed || System.nanoTime() >= limit) break
                Thread.sleep(750)
            }
        }
        val (first, shared) = prepared ?: throw (failure ?: java.io.IOException("Bluetooth connection cancelled"))
        token = shared
        synchronized(guard) {
            check(!closed)
            listener.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 1)
        }
        worker.execute { acceptLoop(first) }
        return JSONObject().put("bridge_version", DirectorBridgeClient.PROTOCOL_VERSION)
            .put("transport", "bluetooth").put("host", "127.0.0.1")
            .put("port", listener.localPort).put("token", shared).toString()
    }

    private fun acceptLoop(first: BluetoothSocket) {
        var prepared: BluetoothSocket? = first
        try {
            while (!closed) {
                val local = listener.accept()
                local.tcpNoDelay = true
                synchronized(guard) {
                    if (closed) { local.close(); return }
                    tcp = local
                }
                var bt: BluetoothSocket? = null
                try {
                    bt = prepared
                    prepared = null
                    if (bt == null) {
                        // The tablet may still be restarting its RFCOMM listener
                        // after a dropped pipe. Retry transient transport failures
                        // without changing the authenticated session or peer.
                        val reconnectUntil = System.nanoTime() + TimeUnit.SECONDS.toNanos(45)
                        var lastFailure: Exception? = null
                        while (!closed && bt == null) {
                            try {
                                val (next, shared) = openRadio()
                                if (!MessageDigest.isEqual(token.toByteArray(Charsets.US_ASCII), shared.toByteArray(Charsets.US_ASCII))) {
                                    next.close()
                                    throw SecurityException("Tablet pairing changed; reconnect explicitly")
                                }
                                bt = next
                            } catch (security: SecurityException) {
                                throw security
                            } catch (failure: Exception) {
                                lastFailure = failure
                                if (closed || System.nanoTime() >= reconnectUntil) break
                                Thread.sleep(750)
                            }
                        }
                        if (bt == null) throw (lastFailure ?: java.io.IOException("Bluetooth reconnection cancelled"))
                    }
                    pipe(local, requireNotNull(bt))
                } catch (_: Exception) {
                    // Closing the local stream revokes the protocol socket; a
                    // new authenticated retry can reopen RFCOMM to the same peer.
                } finally {
                    runCatching { local.close() }
                    runCatching { bt?.close() }
                    synchronized(guard) {
                        if (tcp === local) tcp = null
                        if (radio === bt) radio = null
                    }
                }
            }
        } catch (_: Exception) {
        } finally { runCatching { prepared?.close() }; close() }
    }
    private fun pipe(local: Socket, bluetooth: BluetoothSocket) {
        val cleanup = {
            runCatching { local.close() }
            runCatching { bluetooth.close() }
            Unit
        }
        val outgoing = Thread({
            try { DirectorBluetoothWire.copy(local.getInputStream(), bluetooth.outputStream) }
            catch (_: Exception) {} finally { cleanup() }
        }, "director-bt-out")
        outgoing.start()
        try { DirectorBluetoothWire.copy(bluetooth.inputStream, local.getOutputStream()) }
        finally { cleanup(); runCatching { outgoing.join(2000) } }
    }
    override fun close() {
        synchronized(guard) {
            if (closed) return
            closed = true
            runCatching { listener.close() }
            runCatching { radio?.close() }
            runCatching { tcp?.close() }
            radio = null; tcp = null
        }
        timer.shutdownNow()
        worker.shutdownNow()
    }
}
