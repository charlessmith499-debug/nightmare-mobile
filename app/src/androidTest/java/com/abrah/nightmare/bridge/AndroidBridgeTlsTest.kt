package com.abrah.nightmare.bridge

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Run on Android, not the host JVM: production AndroidKeyStore + platform TLS provider. */
@RunWith(AndroidJUnit4::class)
class AndroidBridgeTlsTest {
    @Test fun directTcpWithAndroidKeys() = exercise(false)
    @Test fun twoStreamRelaysWithAndroidKeys() = exercise(true)

    private fun exercise(relay: Boolean) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefix = "studio.test." + UUID.randomUUID()
        val aliases = listOf("$prefix.left", "$prefix.right")
        val identities = aliases.map { AndroidBridgeIdentity(context, it, it) }
        val pool = Executors.newFixedThreadPool(2)
        try {
            val pins = identities.map { it.fingerprint() }
            // Exercise the exact signing operation Conscrypt uses before any socket work.
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            for (alias in aliases) {
                val key = store.getKey(alias, null) as java.security.PrivateKey
                val publicKey = store.getCertificate(alias).publicKey
                val digest = java.security.MessageDigest.getInstance("SHA-256").digest("studio TLS test".toByteArray())
                val signature = java.security.Signature.getInstance("NONEwithECDSA")
                signature.initSign(key)
                signature.update(digest)
                val signed = signature.sign()
                val verifier = java.security.Signature.getInstance("NONEwithECDSA")
                verifier.initVerify(publicKey)
                verifier.update(digest)
                org.junit.Assert.assertTrue("Raw ECDSA signature must verify", verifier.verify(signed))
            }
            for (tls12 in listOf(false, true)) for (reverse in listOf(false, true)) {
                val leftIndex = if (reverse) 1 else 0
                val rightIndex = 1 - leftIndex
                ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { listener ->
                    Socket(listener.inetAddress, listener.localPort).use { leftRaw ->
                        listener.accept().use { rightRaw ->
                            val left = if (relay) BridgeWire.adapt(leftRaw.getInputStream(), leftRaw.getOutputStream(), leftRaw) else leftRaw
                            val right = if (relay) BridgeWire.adapt(rightRaw.getInputStream(), rightRaw.getOutputStream(), rightRaw) else rightRaw
                            left.use { l -> right.use { r ->
                                fun authenticate(socket: Socket, index: Int, client: Boolean): javax.net.ssl.SSLSocket {
                                    val other = 1 - index
                                    assertEquals(pins[other], BridgeWire.hello(socket, pins[index]))
                                    val pin = BridgePairing.parse(pins[other])
                                    return BridgeWire.secure(socket, client, identities[index].tls(pin), pin, tls12)
                                }
                                val client = pool.submit<javax.net.ssl.SSLSocket> { authenticate(l, leftIndex, true) }
                                val server = pool.submit<javax.net.ssl.SSLSocket> { authenticate(r, rightIndex, false) }
                                val c = runCatching { client.get(45, TimeUnit.SECONDS) }
                                val s = runCatching { server.get(45, TimeUnit.SECONDS) }
                                if (c.isFailure || s.isFailure) {
                                    c.getOrNull()?.close()
                                    s.getOrNull()?.close()
                                    val failure = AssertionError("Android TLS relay=$relay tls12=$tls12 reversed=$reverse; client=${c.exceptionOrNull()}; server=${s.exceptionOrNull()}")
                                    c.exceptionOrNull()?.let(failure::addSuppressed)
                                    s.exceptionOrNull()?.let(failure::addSuppressed)
                                    throw failure
                                }
                                c.getOrThrow().use { cs ->
                                    s.getOrThrow().use { ss ->
                                        assertEquals(cs.session.protocol, ss.session.protocol)
                                        if (tls12) assertEquals("TLSv1.2", cs.session.protocol)
                                        Duplex(cs) { it.reversedArray() }.use { dc ->
                                            Duplex(ss) { it }.use { ds ->
                                                val payload = ByteArray(256 * 1024) { (it % 251).toByte() }
                                                assertArrayEquals(payload, dc.call(payload))
                                                assertArrayEquals(payload.reversedArray(), ds.call(payload))
                                            }
                                        }
                                    }
                                }
                            }}
                        }
                    }
                }
            }
        } finally {
            pool.shutdownNow()
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            aliases.forEach {
                store.deleteEntry(it)
                context.deleteSharedPreferences(it)
            }
        }
    }
}
