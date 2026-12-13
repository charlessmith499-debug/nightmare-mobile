package com.abrah.nightmare.bridge

import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.X509TrustManager

/** Discovery is never authentication. Both devices must independently verify the
 * other device's full SHA-256 certificate fingerprint through a trusted channel. */
internal object BridgePairing {
    fun format(pin: ByteArray): String {
        require(pin.size == 32)
        return pin.joinToString("") { "%02x".format(it.toInt() and 255) }
    }
    fun parse(value: String): ByteArray {
        require(value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' })
        return ByteArray(32) { i -> value.substring(i*2,i*2+2).toInt(16).toByte() }
    }
    fun confirm(observed: String, independentlyVerified: String): ByteArray {
        val candidate=parse(observed)
        require(MessageDigest.isEqual(candidate,parse(independentlyVerified))) { "Pairing fingerprint mismatch" }
        return candidate
    }
    fun trust(pin: ByteArray): X509TrustManager {
        require(pin.size==32)
        val expected=pin.copyOf()
        return object : X509TrustManager {
            private fun check(chain: Array<out X509Certificate>?) {
                val leaf=chain?.firstOrNull() ?: throw CertificateException("Missing peer certificate")
                leaf.checkValidity()
                if(!MessageDigest.isEqual(expected,BridgeWire.digest(leaf.encoded)))
                    throw CertificateException("Unpaired peer")
            }
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?)=check(chain)
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?)=check(chain)
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
    }
}
