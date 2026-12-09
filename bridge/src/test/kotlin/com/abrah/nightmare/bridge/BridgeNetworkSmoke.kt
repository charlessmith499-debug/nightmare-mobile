package com.abrah.nightmare.bridge

import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.KeyStore
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

/** CI-only synthetic adapter. Does not claim AI model execution or device benchmarks. */
internal object BridgeNetworkSmoke {
    private val password = "bridge-test-only".toCharArray()
    private fun store(path: String): KeyStore = KeyStore.getInstance("PKCS12").apply {
        File(path).inputStream().use { load(it, password) }
    }
    private fun context(keys: KeyStore, trust: KeyStore): SSLContext {
        val km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        km.init(keys, password)
        val tm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tm.init(trust)
        return SSLContext.getInstance("TLS").apply { init(km.keyManagers, tm.trustManagers, null) }
    }
    private fun pinnedContext(keys: KeyStore, pin: ByteArray): SSLContext {
        val km=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        km.init(keys,password)
        return SSLContext.getInstance("TLS").apply {
            init(km.keyManagers,arrayOf(BridgePairing.trust(pin)),null)
        }
    }
    @JvmStatic fun main(args: Array<String>) {
        val phone = store(args[0]); val tablet = store(args[1]); val trust = store(args[2])
        val phonePin = BridgeWire.digest(phone.getCertificate("phone").encoded)
        val tabletPin = BridgeWire.digest(tablet.getCertificate("tablet").encoded)
        val phoneText=BridgePairing.format(phonePin)
        val tabletText=BridgePairing.format(tabletPin)
        check(BridgePairing.confirm(phoneText,phoneText.uppercase()).contentEquals(phonePin))
        check(runCatching { BridgePairing.confirm(phoneText,tabletText) }.isFailure)
        check(runCatching { BridgePairing.parse("123456") }.isFailure)
        val phoneContext = context(phone, trust); val tabletContext = context(tablet, trust)
        val loop = InetAddress.getLoopbackAddress()
        val pool = Executors.newSingleThreadExecutor()
        try {
            BridgeWire.listen(tabletContext, InetSocketAddress(loop, 0)).use { server ->
                val address = InetSocketAddress(loop, server.localPort)
                val adapter = object : BridgePeer.Adapter {
                    override val id = "test-v1"
                    override fun execute(input: ByteArray) = input.reversedArray()
                }
                val worker = BridgePeer.Worker(listOf(adapter)) { true }
                val leases = BridgePeer.Leases()
                val old = leases.issue("job", "stage", adapter.id, byteArrayOf(1, 2, 3))
                val req = leases.issue("job", "stage", adapter.id, old.payload)
                check(!leases.commit(old.copy(type = BridgeWire.Type.RESULT)))
                val serving = pool.submit { worker.serveOne(BridgeWire.accept(server, phonePin)) }
                val result = BridgePeer.exchange(BridgeWire.connect(phoneContext, address, tabletPin), req)
                serving.get(15, TimeUnit.SECONDS)
                check(result.payload.contentEquals(byteArrayOf(3, 2, 1)))
                check(leases.commit(result)); check(!leases.commit(result))
                val second = pool.submit { worker.serveOne(BridgeWire.accept(server, phonePin)) }
                val refused = BridgePeer.exchange(BridgeWire.connect(phoneContext, address, tabletPin),
                    leases.issue("job", "unknown", "unregistered", byteArrayOf(4)))
                second.get(15, TimeUnit.SECONDS)
                check(refused.type == BridgeWire.Type.ERROR && !leases.commit(refused))
                val third = pool.submit { BridgeWire.accept(server, phonePin).close() }
                check(runCatching { BridgeWire.connect(phoneContext, address, ByteArray(32)).close() }.isFailure)
                third.get(15, TimeUnit.SECONDS)
                val fourth = pool.submit {
                    check(runCatching { BridgeWire.accept(server, ByteArray(32)).close() }.isFailure)
                }
                runCatching { BridgeWire.connect(phoneContext, address, tabletPin).close() }
                fourth.get(15, TimeUnit.SECONDS)
            }
            BridgeWire.listen(pinnedContext(tablet,phonePin), InetSocketAddress(loop,0)).use { server ->
                val address=InetSocketAddress(loop,server.localPort)
                val accepted=pool.submit { BridgeWire.accept(server,phonePin).close() }
                BridgeWire.connect(pinnedContext(phone,tabletPin),address,tabletPin).close()
                accepted.get(15,TimeUnit.SECONDS)
                val rejected=pool.submit {
                    check(runCatching { BridgeWire.accept(server,phonePin).close() }.isFailure)
                }
                check(runCatching { BridgeWire.connect(pinnedContext(phone,phonePin),address,tabletPin).close() }.isFailure)
                rejected.get(15,TimeUnit.SECONDS)
            }
        } finally { pool.shutdownNow() }
        println("Bridge mutual TLS, job round trip, retries and pin rejection passed")
    }
}
