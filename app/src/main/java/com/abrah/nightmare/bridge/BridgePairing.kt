package com.abrah.nightmare.bridge

import java.security.MessageDigest
import java.security.PrivateKey
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.X509TrustManager

/** Discovery is never authentication. Pairing requires comparing a code derived from both
 * certificate fingerprints and validating the complete pins at the TLS handshake. */
internal object BridgePairing {
    fun format(pin: ByteArray): String {
        require(pin.size == 32)
        return pin.joinToString("") { "%02x".format(it.toInt() and 255) }
    }
    fun parse(value: String): ByteArray {
        require(value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' })
        return ByteArray(32) { i -> value.substring(i*2,i*2+2).toInt(16).toByte() }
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

/** An explicit comparison is retained only in this connection attempt series.
 * Approval never substitutes for mutual TLS or authorizes another fingerprint. */
internal class BridgeApproval {
    private var accepted:Pair<String,String>?=null
    fun approve(peer:String,code:String) {
        BridgePairing.parse(peer)
        require(code.isNotBlank())
        accepted=peer to code
    }
    fun allowed(peer:String,code:String,saved:String?):Boolean =
        if(saved!=null) saved==peer else accepted==peer to code
    fun clear(){accepted=null}
}

/** Shared production TLS context, also exercised using real certificates in host tests. */
internal fun bridgeTls(alias:String,key:java.security.PrivateKey,chain:Array<X509Certificate>,pin:ByteArray):javax.net.ssl.SSLContext {
    require(pin.size==32 && chain.isNotEmpty())
        val manager=object : javax.net.ssl.X509ExtendedKeyManager() {
            private fun compatible(type:String?)=type?.startsWith("EC")==true
            override fun getClientAliases(keyType:String?,issuers:Array<out java.security.Principal>?):Array<String>? =
                if(compatible(keyType)) arrayOf(alias) else null
            override fun getServerAliases(keyType:String?,issuers:Array<out java.security.Principal>?):Array<String>? =
                getClientAliases(keyType,issuers)
            override fun chooseClientAlias(keyType:Array<out String>?,issuers:Array<out java.security.Principal>?,socket:java.net.Socket?):String? =
                if(keyType?.any(::compatible)==true) alias else null
            override fun chooseServerAlias(keyType:String?,issuers:Array<out java.security.Principal>?,socket:java.net.Socket?):String? =
                if(compatible(keyType)) alias else null
            override fun chooseEngineClientAlias(keyType:Array<out String>?,issuers:Array<out java.security.Principal>?,engine:javax.net.ssl.SSLEngine?):String? =
                chooseClientAlias(keyType,issuers,null)
            override fun chooseEngineServerAlias(keyType:String?,issuers:Array<out java.security.Principal>?,engine:javax.net.ssl.SSLEngine?):String? =
                chooseServerAlias(keyType,issuers,null)
            override fun getPrivateKey(requested:String?):PrivateKey?=if(requested==alias) key else null
            override fun getCertificateChain(requested:String?):Array<X509Certificate>?=if(requested==alias) chain.copyOf() else null
        }
        return javax.net.ssl.SSLContext.getInstance("TLS").apply {
            init(arrayOf(manager),arrayOf(BridgePairing.trust(pin)),java.security.SecureRandom())
        }
}
