package com.abrah.nightmare.bridge

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import java.util.concurrent.Executors

/** Android integration component; intended to be owned by a user-enabled foreground
 * service. Requires paired TLS context, a concrete local interface and registered
 * model adapters. Does not create keys, expose a public listener or start itself. */
internal class AndroidBridgeWorker(context: Context) : AutoCloseable {
    private val app = context.applicationContext
    private val am = app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    private val pm = app.getSystemService(Context.POWER_SERVICE) as PowerManager
    data class Readiness(val totalMiB: Long, val availableMiB: Long,
        val lowMemory: Boolean, val thermalStatus: Int?)
    fun readiness(): Readiness {
        val m = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val thermal = if (Build.VERSION.SDK_INT >= 29) pm.currentThermalStatus else null
        return Readiness(m.totalMem / 1048576, m.availMem / 1048576, m.lowMemory, thermal)
    }
    private fun ready(minMiB: Long): Boolean {
        val r = readiness()
        return !r.lowMemory && r.availableMiB >= minMiB &&
            r.thermalStatus != null && r.thermalStatus < PowerManager.THERMAL_STATUS_SEVERE
    }
    private val executor = Executors.newSingleThreadExecutor()
    private val lock = Any()
    private var closed = false
    private var server: SSLServerSocket? = null
    private var active: SSLSocket? = null

    /** Invoke only after explicit consent. The caller must supply a local interface
     * address, never a wildcard, and keep the foreground service alive during work. */
    fun start(localAddress: InetAddress, port: Int, tls: SSLContext, controllerPin: ByteArray,
        minMiB: Long, adapters: List<BridgePeer.Adapter>,
        descriptors: Set<PipelinePlanner.Adapter> = emptySet(),
        extraDescriptors: (() -> Set<PipelinePlanner.Adapter>)? = null): Int = synchronized(lock) {
        require(!closed && server == null)
        require(localAddress.isSiteLocalAddress || localAddress.isLinkLocalAddress)
        require(controllerPin.size == 32 && minMiB > 0)
        val pin = controllerPin.copyOf()
        require(adapters.none { it.id == BridgeCapabilities.ADAPTER })
        require(descriptors.map { it.id }.toSet().size == descriptors.size && descriptors.all { d -> adapters.any { it.id == d.id } })
        val capabilities = BridgeCapabilities.adapter {
            val r=readiness()
            // Advertise only concrete adapters registered by the service.
            val advertised=descriptors+(extraDescriptors?.invoke() ?: emptySet())
            require(advertised.map { it.id }.toSet().size==advertised.size && advertised.all { d->adapters.any { it.id==d.id } })
            BridgeCapabilities.Snapshot(r.availableMiB,r.totalMiB,ready(minMiB),
                app.filesDir.usableSpace / 1048576L,advertised)
        }
        val worker = BridgePeer.Worker(adapters + capabilities) { ready(minMiB) }
        val listener = BridgeWire.listen(tls, InetSocketAddress(localAddress, port))
        server = listener
        executor.submit {
            try {
                while (!listener.isClosed && !Thread.currentThread().isInterrupted) {
                    try {
                        val client = BridgeWire.accept(listener, pin)
                        synchronized(lock) {
                            if (closed) { client.close(); return@submit }
                            active = client
                        }
                        try { worker.serveOne(client) }
                        finally { synchronized(lock) { active = null }; client.close() }
                    } catch (_: SocketTimeoutException) {
                        // Idle polling; no work submitted.
                    } catch (_: Exception) {
                        // Invalid/authentication-failed connection; do not process it.
                        // A closed listener terminates the outer loop.
                    }
                }
            } finally {
                listener.close()
                synchronized(lock) { if (server === listener) server = null }
            }
        }
        listener.localPort
    }
    /** Stops network I/O and prevents new work. In-flight native inference may
     * require explicit cancellation support from its particular model adapter. */
    override fun close() {
        synchronized(lock) {
            closed = true
            runCatching { server?.close() }
            runCatching { active?.close() }
            executor.shutdownNow()
        }
    }
}
