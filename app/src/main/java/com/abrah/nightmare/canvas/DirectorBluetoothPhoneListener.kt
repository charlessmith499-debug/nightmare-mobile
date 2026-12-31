package com.abrah.nightmare.canvas

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import java.io.Closeable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** A small authenticated-by-Android connection-request endpoint. It only
 * asks the phone to open its normal Director data connection. Never forwards
 * project data, pairing tokens, or render commands on the rendezvous socket. */
internal class DirectorBluetoothPhoneListener(
    context: Context,
    private val onRequest: (String) -> Boolean,
    private val onError: (String) -> Unit,
) : Closeable {
    private val app = context.applicationContext
    private val worker = Executors.newSingleThreadExecutor()
    private val deadlines = Executors.newSingleThreadScheduledExecutor()
    private val lock = Any()
    private var closed = false
    private var started = false
    private var listener: BluetoothServerSocket? = null
    private var request: BluetoothSocket? = null

    fun start() {
        synchronized(lock) {
            if (started || closed) return
            started = true
            worker.execute(::serve)
        }
    }
    private fun active() = synchronized(lock) { !closed }
    private fun serve() {
        var server: BluetoothServerSocket? = null
        try {
            check(DirectorBluetoothPhoneRelay.permitted(app))
            val adapter = DirectorBluetoothPhoneRelay.adapter(app)
            check(adapter.isEnabled) { "Turn Bluetooth on in Android Settings" }
            val opened = adapter.listenUsingRfcommWithServiceRecord(
                DirectorBluetoothWire.RENDEZVOUS_SERVICE, DirectorBluetoothWire.RENDEZVOUS_UUID)
            server = opened
            synchronized(lock) {
                if (closed) { opened.close(); return }
                listener = opened
            }
            while (active()) {
                val socket = opened.accept()
                val claimed = synchronized(lock) {
                    if (closed) false else { request = socket; true }
                }
                if (!claimed) { socket.close(); break }
                var deadline: java.util.concurrent.ScheduledFuture<*>? = null
                try {
                    // Bound the rendezvous read, even when a bonded device
                    // connects but never sends a complete request.
                    deadline = deadlines.schedule({ runCatching { socket.close() } }, 8, TimeUnit.SECONDS)
                    if (socket.remoteDevice.bondState != BluetoothDevice.BOND_BONDED) continue
                    DirectorBluetoothWire.readConnectionRequest(socket.inputStream)
                    if (active() && onRequest(socket.remoteDevice.address))
                        DirectorBluetoothWire.acknowledgeConnection(socket.outputStream)
                } catch (_: Exception) {
                    // An invalid or abandoned request cannot stop listening.
                } finally {
                    deadline?.cancel(false)
                    runCatching { socket.close() }
                    synchronized(lock) { if (request === socket) request = null }
                }
            }
        } catch (e: Exception) { if (active()) onError(e.message ?: "Bluetooth request listener unavailable") }
        finally {
            runCatching { server?.close() }
            close()
        }
    }
    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            runCatching { request?.close() }
            runCatching { listener?.close() }
            request = null; listener = null
        }
        worker.shutdownNow()
        deadlines.shutdownNow()
    }
}
