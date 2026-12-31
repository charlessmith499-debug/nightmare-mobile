package org.nightmare.director

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** The tablet owns the private authenticated data server in either direction.
 * Both apps listen at startup. A tablet-originated Connect uses a separate
 * short RFCOMM request, so the phone still owns the existing data client. */
internal class DirectorBluetoothTabletRelay(
    private val activity: () -> Activity?,
    private val ready: () -> Unit,
    private val status: (String) -> Unit,
    private val error: (String) -> Unit,
) {
    companion object {
        const val PERMISSION_REQUEST = 47652
        private const val LOOPBACK_PORT = 47651
        private const val PREFS = "director_bluetooth_peer"
    }
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newCachedThreadPool()
    private val timer = Executors.newSingleThreadScheduledExecutor()
    private val lock = Any()
    private var generation = 0L
    private var listener: BluetoothServerSocket? = null
    private var listenerStarting = false
    private var radio: BluetoothSocket? = null
    private var local: Socket? = null
    private var rendezvous: BluetoothSocket? = null
    private var allowedAddress: String? = null
    private var sessionToken: String? = null
    private var dialog: AlertDialog? = null
    private var pendingToken: String? = null
    private var pendingChooser = false
    private var destroyed = false
    private fun permission() = if (Build.VERSION.SDK_INT >= 31) Manifest.permission.BLUETOOTH_CONNECT else Manifest.permission.BLUETOOTH
    private fun active(ticket: Long) = synchronized(lock) { !destroyed && generation == ticket }
    private fun notify(ticket: Long, action: () -> Unit) = main.post { if (active(ticket)) action() }

    fun listen(token: String) = main.post { begin(token, false) }
    fun start(token: String) = main.post { begin(token, true) }
    private fun begin(token: String, choose: Boolean) {
        if (destroyed) return
        val host = activity()
        if (host == null || !DirectorBluetoothWire.validToken(token)) { error("Bluetooth or pairing session unavailable"); return }
        if (host.checkSelfPermission(permission()) != PackageManager.PERMISSION_GRANTED) {
            // When first opening both apps Android may ask for Nearby devices.
            // This is not a second device selector. Subsequent launches listen.
            if (pendingToken != null) { pendingChooser = pendingChooser || choose; return }
            pendingToken = token
            pendingChooser = choose
            host.requestPermissions(arrayOf(permission()), PERMISSION_REQUEST)
            return
        }
        configure(host, token, choose)
    }
    fun permissionResult(request: Int) {
        if (request != PERMISSION_REQUEST) return
        main.post {
            val token = pendingToken ?: return@post
            val choose = pendingChooser
            pendingToken = null
            pendingChooser = false
            val host = activity()
            if (host == null || host.checkSelfPermission(permission()) != PackageManager.PERMISSION_GRANTED)
                error("Allow Nearby devices permission for Bluetooth")
            else configure(host, token, choose)
        }
    }
    private fun configure(host: Activity, token: String, choose: Boolean) {
        try {
            val adapter = requireNotNull(host.getSystemService(BluetoothManager::class.java)?.adapter) { "Bluetooth unavailable" }
            require(adapter.isEnabled) { "Turn Bluetooth on in Android Settings" }
            if (synchronized(lock) { sessionToken != token }) {
                stopNow()
                synchronized(lock) {
                    sessionToken = token
                    val remembered = host.getSharedPreferences(PREFS, 0).getString("address", null)
                    // Unbonding a device in Android also revokes remembered trust.
                    allowedAddress = remembered?.takeIf { address -> adapter.bondedDevices.any { it.address == address } }
                }
            }
            val ticket = synchronized(lock) { generation }
            synchronized(lock) {
                if (listener == null && !listenerStarting) {
                    listenerStarting = true
                    worker.execute { serve(ticket, adapter, token) }
                }
            }
            if (choose) choosePhone(host, adapter, ticket)
        } catch (e: Exception) { error(e.message ?: "Bluetooth unavailable") }
    }
    private fun choosePhone(host: Activity, adapter: BluetoothAdapter, ticket: Long) {
        if (dialog?.isShowing == true) return
        val devices = adapter.bondedDevices.sortedBy { it.name ?: it.address }
        if (devices.isEmpty()) { status("Pair your Samsung phone in Android Bluetooth Settings first."); return }
        val labels = devices.map { "${it.name ?: "Paired device"} — ${it.address}" }.toTypedArray()
        dialog = AlertDialog.Builder(host).setTitle("Connect to paired phone")
            .setItems(labels) { _, index ->
                dialog = null
                if (active(ticket)) {
                    val device = devices[index]
                    synchronized(lock) {
                        allowedAddress = device.address
                        remember(device.address)
                        runCatching { rendezvous?.close() }
                        // Explicitly choosing a different peer revokes the old data pipe.
                        if (radio?.remoteDevice?.address != device.address) {
                            runCatching { local?.close() }; runCatching { radio?.close() }
                        }
                    }
                    worker.execute { requestPhone(ticket, device) }
                }
            }
            .setNegativeButton("Cancel") { _, _ -> dialog = null; status("Ready for connection from the phone.") }
            .setOnCancelListener { dialog = null; status("Ready for connection from the phone.") }
            .show()
    }
    private fun remember(address: String) {
        activity()?.getSharedPreferences(PREFS, 0)?.edit()?.putString("address", address)?.apply()
    }

    private fun requestPhone(ticket: Long, device: BluetoothDevice) {
        var socket: BluetoothSocket? = null
        try {
            // The phone may dial as soon as it reads the request. Do not
            // send it until the tablet has actually registered its service.
            val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
            while (active(ticket) && synchronized(lock) { listener == null } && System.nanoTime() < end) Thread.sleep(50)
            check(active(ticket) && synchronized(lock) { listener != null && allowedAddress == device.address })
            if (synchronized(lock) { radio?.remoteDevice?.address == device.address }) {
                notify(ticket) { status("Bluetooth link already connected.") }
                return
            }
            check(device.bondState == BluetoothDevice.BOND_BONDED)
            // The phone's rendezvous service may be starting while the
            // tablet is already listening. Retry the same bonded peer instead
            // of requiring another tap after one transient socket failure.
            val retryUntil = System.nanoTime() + TimeUnit.SECONDS.toNanos(45)
            var acknowledged = false
            while (active(ticket) && !acknowledged && System.nanoTime() < retryUntil) {
                if (synchronized(lock) { radio?.remoteDevice?.address == device.address }) return
                val opened = device.createRfcommSocketToServiceRecord(DirectorBluetoothWire.RENDEZVOUS_UUID)
                socket = opened
                synchronized(lock) {
                    if (!active(ticket) || allowedAddress != device.address) { opened.close(); return }
                    rendezvous = opened
                }
                val deadline = timer.schedule({ runCatching { opened.close() } }, 12, TimeUnit.SECONDS)
                try {
                    opened.connect()
                    DirectorBluetoothWire.requestConnection(opened.outputStream)
                    DirectorBluetoothWire.readConnectionAcknowledgement(opened.inputStream)
                    acknowledged = true
                } catch (failure: Exception) {
                    if (!active(ticket) || device.bondState != BluetoothDevice.BOND_BONDED) throw failure
                    if (System.nanoTime() >= retryUntil) throw failure
                    Thread.sleep(750)
                } finally {
                    deadline.cancel(false)
                    runCatching { opened.close() }
                    synchronized(lock) { if (rendezvous === opened) rendezvous = null }
                }
            }
            if (acknowledged) notify(ticket) {
                if (synchronized(lock) { radio == null }) status("Phone accepted the connection request; authenticating.")
            }
        } catch (e: Exception) {
            notify(ticket) {
                if (synchronized(lock) { radio == null }) status("Phone did not accept the connection. Open Nightmare Mobile, check Nearby devices, or connect from the phone.")
            }
        } finally {
            runCatching { socket?.close() }
            synchronized(lock) { if (rendezvous === socket) rendezvous = null }
        }
    }
    private fun serve(ticket: Long, adapter: BluetoothAdapter, token: String) {
        var server: BluetoothServerSocket? = null
        try {
            val opened = adapter.listenUsingRfcommWithServiceRecord(DirectorBluetoothWire.SERVICE, DirectorBluetoothWire.UUID)
            server = opened
            synchronized(lock) {
                if (!active(ticket)) { opened.close(); return }
                listener = opened
                listenerStarting = false
            }
            notify(ticket) { ready(); status("Ready for Bluetooth. Tap Connect on either device.") }
            while (active(ticket)) {
                val remote = opened.accept()
                // Android's encrypted, bonded socket is the trust bootstrap
                // for first pairing. Thereafter pin the remembered peer.
                val accepted = synchronized(lock) {
                    val address = remote.remoteDevice.address
                    active(ticket) && remote.remoteDevice.bondState == BluetoothDevice.BOND_BONDED &&
                        (allowedAddress == null || allowedAddress == address)
                }
                if (!accepted) { remote.close(); continue }
                val inner = Socket()
                val claimed = synchronized(lock) {
                    if (!active(ticket) || (allowedAddress != null && allowedAddress != remote.remoteDevice.address)) false
                    else {
                        allowedAddress = remote.remoteDevice.address
                        remember(remote.remoteDevice.address)
                        radio = remote; local = inner
                        true
                    }
                }
                if (!claimed) { remote.close(); inner.close(); continue }
                try {
                    inner.connect(InetSocketAddress("127.0.0.1", LOOPBACK_PORT), 2000)
                    inner.tcpNoDelay = true
                    DirectorBluetoothWire.writeToken(remote.outputStream, token)
                    notify(ticket) { status("Bluetooth link connected; authenticating Director") }
                    pipe(inner, remote)
                } catch (_: Exception) {
                    notify(ticket) { status("Bluetooth data link interrupted; waiting for reconnection.") }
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
            synchronized(lock) {
                if (active(ticket)) listenerStarting = false
                if (listener === server) listener = null
            }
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
            runCatching { rendezvous?.close() }
            listener = null; radio = null; local = null; rendezvous = null
            listenerStarting = false; sessionToken = null; allowedAddress = null
        }
        pendingToken = null; pendingChooser = false
        dialog?.dismiss()
        dialog = null
    }
    fun destroy() = main.post {
        stopNow()
        synchronized(lock) { destroyed = true }
        worker.shutdownNow()
        timer.shutdownNow()
    }
}
