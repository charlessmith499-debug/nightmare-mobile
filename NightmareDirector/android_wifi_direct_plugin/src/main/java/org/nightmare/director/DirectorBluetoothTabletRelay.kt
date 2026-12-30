package org.nightmare.director

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors

/** Tablet-side secure Bluetooth Classic listener. The native chooser selects
 * one bonded phone; only that address can enter this RFCOMM session. The
 * existing Godot shot server remains private on loopback. */
internal class DirectorBluetoothTabletRelay(
    private val activity: () -> Activity?,
    private val ready: () -> Unit,
    private val status: (String) -> Unit,
    private val error: (String) -> Unit,
) {
    companion object { const val PERMISSION_REQUEST = 47652; private const val LOOPBACK_PORT = 47651 }
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val lock = Any()
    private var generation = 0L
    private var listener: BluetoothServerSocket? = null
    private var radio: BluetoothSocket? = null
    private var local: Socket? = null
    private var dialog: AlertDialog? = null
    private var pendingToken: String? = null
    private var destroyed = false
    private fun permission() = if (Build.VERSION.SDK_INT >= 31) Manifest.permission.BLUETOOTH_CONNECT else Manifest.permission.BLUETOOTH
    private fun active(ticket: Long) = synchronized(lock) { !destroyed && generation == ticket }
    private fun notify(ticket: Long, action: () -> Unit) = main.post { if (active(ticket)) action() }

    fun start(token: String) = main.post {
        stopNow()
        if (destroyed) return@post
        val host = activity()
        if (host == null || !DirectorBluetoothWire.validToken(token)) { error("Bluetooth or pairing session unavailable"); return@post }
        if (host.checkSelfPermission(permission()) != PackageManager.PERMISSION_GRANTED) {
            pendingToken = token
            host.requestPermissions(arrayOf(permission()), PERMISSION_REQUEST)
        } else choose(host, token)
    }
    fun permissionResult(request: Int) {
        if (request != PERMISSION_REQUEST) return
        main.post {
            val token = pendingToken ?: return@post
            pendingToken = null
            val host = activity()
            if (host == null || host.checkSelfPermission(permission()) != PackageManager.PERMISSION_GRANTED)
                error("Allow Nearby devices permission for Bluetooth")
            else choose(host, token)
        }
    }
    private fun choose(host: Activity, token: String) {
        val ticket = synchronized(lock) { generation }
        try {
            val adapter = requireNotNull(host.getSystemService(BluetoothManager::class.java)?.adapter) { "Bluetooth unavailable" }
            require(adapter.isEnabled) { "Turn Bluetooth on in Android Settings" }
            val devices = adapter.bondedDevices.sortedBy { it.name ?: it.address }
            require(devices.isNotEmpty()) { "Pair your Samsung phone in Android Bluetooth settings first" }
            val labels = devices.map { "${it.name ?: "Paired device"} — ${it.address}" }.toTypedArray()
            dialog = AlertDialog.Builder(host).setTitle("Connect to paired phone")
                .setItems(labels) { _, index ->
                    dialog = null
                    if (active(ticket)) worker.execute {
                        listen(ticket, adapter, devices[index], token)
                    }
                }
                .setNegativeButton("Cancel") { _, _ -> if (active(ticket)) error("Bluetooth connection cancelled") }
                .setOnCancelListener { if (active(ticket)) error("Bluetooth connection cancelled") }
                .show()
        } catch (e: Exception) { if (active(ticket)) error(e.message ?: "Bluetooth unavailable") }
    }
    private fun listen(ticket: Long, adapter: android.bluetooth.BluetoothAdapter, allowed: BluetoothDevice, token: String) {
        var server: BluetoothServerSocket? = null
        try {
            val opened = adapter.listenUsingRfcommWithServiceRecord(DirectorBluetoothWire.SERVICE, DirectorBluetoothWire.UUID)
            server = opened
            synchronized(lock) {
                if (!active(ticket)) { opened.close(); return }
                listener = opened
            }
            notify(ticket) { ready(); status("Waiting for ${allowed.name ?: "selected phone"} over Bluetooth") }
            while (active(ticket)) {
                val remote = opened.accept()
                if (!active(ticket) || remote.remoteDevice.address != allowed.address ||
                    remote.remoteDevice.bondState != BluetoothDevice.BOND_BONDED) {
                    remote.close()
                    continue
                }
                val inner = Socket()
                synchronized(lock) {
                    if (!active(ticket)) { remote.close(); inner.close(); return }
                    radio = remote; local = inner
                }
                try {
                    // The session secret is disclosed only over the encrypted,
                    // authenticated RFCOMM channel to the explicitly chosen phone.
                    DirectorBluetoothWire.writeToken(remote.outputStream, token)
                    inner.connect(InetSocketAddress("127.0.0.1", LOOPBACK_PORT), 2000)
                    notify(ticket) { status("Bluetooth link connected; authenticating Director") }
                    pipe(inner, remote)
                } catch (_: Exception) {
                } finally {
                    runCatching { inner.close() }; runCatching { remote.close() }
                    synchronized(lock) {
                        if (local === inner) local = null
                        if (radio === remote) radio = null
                    }
                }
                notify(ticket) { status("Bluetooth link disconnected; waiting for reconnection") }
            }
        } catch (e: Exception) { notify(ticket) { error(e.message ?: "Bluetooth listener stopped") } }
        finally {
            runCatching { server?.close() }
            synchronized(lock) { if (listener === server) listener = null }
        }
    }
    private fun pipe(inner: Socket, remote: BluetoothSocket) {
        val close = { runCatching { inner.close() }; runCatching { remote.close() }; Unit }
        val output = Thread({
            try { DirectorBluetoothWire.copy(inner.getInputStream(), remote.outputStream) }
            catch (_: Exception) {} finally { close() }
        }, "director-tablet-bt-out")
        output.start()
        try { DirectorBluetoothWire.copy(remote.inputStream, inner.getOutputStream()) }
        finally { close(); runCatching { output.join(2000) } }
    }
    fun stop() = main.post { stopNow() }
    private fun stopNow() {
        synchronized(lock) {
            generation++
            runCatching { listener?.close() }
            runCatching { radio?.close() }
            runCatching { local?.close() }
            listener = null; radio = null; local = null
        }
        pendingToken = null
        dialog?.dismiss()
        dialog = null
    }
    fun destroy() = main.post {
        stopNow()
        synchronized(lock) { destroyed = true }
        worker.shutdownNow()
    }
}
