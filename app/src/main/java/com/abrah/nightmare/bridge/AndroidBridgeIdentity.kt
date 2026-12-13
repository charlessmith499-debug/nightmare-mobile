package com.abrah.nightmare.bridge

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.net.Socket
import javax.net.ssl.SSLContext
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.SSLEngine
import javax.security.auth.x500.X500Principal

/** A single explicitly paired counterpart. Private key remains in Android Keystore.
 * Never provision a peer pin from an unauthenticated network advertisement. */
internal class AndroidBridgeIdentity(context: Context) {
    private val prefs=context.applicationContext.getSharedPreferences("studio_bridge_pair_v1",Context.MODE_PRIVATE)
    private val alias="studio.bridge.ec.v1"
    @Synchronized private fun store(): KeyStore {
        val ks=KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if(!ks.containsAlias(alias)) {
            val generator=KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC,"AndroidKeyStore")
            generator.initialize(KeyGenParameterSpec.Builder(alias,
                KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256,KeyProperties.DIGEST_SHA384,KeyProperties.DIGEST_SHA512)
                .setCertificateSubject(X500Principal("CN=H3 Studio device"))
                .build())
            generator.generateKeyPair()
        }
        return ks
    }
    fun fingerprint(): String=BridgePairing.format(BridgeWire.digest(store().getCertificate(alias).encoded))
    fun pairedPin(): ByteArray?=prefs.getString("peer",null)?.let(BridgePairing::parse)
    /** Persist only after the user compares both screens and mutual TLS proves key possession. */
    fun confirmPeer(observed:String,confirmedCode:String) {
        require(confirmedCode==BridgeWire.code(fingerprint(),observed))
        val pin=BridgePairing.parse(observed)
        require(BridgePairing.format(pin)!=fingerprint()) { "Cannot pair this device with itself" }
        check(prefs.edit().putString("peer",BridgePairing.format(pin)).commit())
    }
    /** Owner must close active worker/controller sessions before forgetting a peer. */
    fun forgetPeer() { check(prefs.edit().remove("peer").commit()) }
    fun tls(pin:ByteArray): SSLContext {
        require(pin.size==32)
        val ks=store()
        val key=ks.getKey(alias,null) as PrivateKey
        val chain=ks.getCertificateChain(alias).map { it as X509Certificate }.toTypedArray()
        val manager=object : X509ExtendedKeyManager() {
            private fun compatible(type:String?)=type?.startsWith("EC")==true
            override fun getClientAliases(keyType:String?,issuers:Array<out Principal>?):Array<String>? =
                if(compatible(keyType)) arrayOf(alias) else null
            override fun getServerAliases(keyType:String?,issuers:Array<out Principal>?):Array<String>? =
                getClientAliases(keyType,issuers)
            override fun chooseClientAlias(keyType:Array<out String>?,issuers:Array<out Principal>?,socket:Socket?):String? =
                if(keyType?.any(::compatible)==true) alias else null
            override fun chooseServerAlias(keyType:String?,issuers:Array<out Principal>?,socket:Socket?):String? =
                if(compatible(keyType)) alias else null
            override fun chooseEngineClientAlias(keyType:Array<out String>?,issuers:Array<out Principal>?,engine:SSLEngine?):String? =
                chooseClientAlias(keyType,issuers,null)
            override fun chooseEngineServerAlias(keyType:String?,issuers:Array<out Principal>?,engine:SSLEngine?):String? =
                chooseServerAlias(keyType,issuers,null)
            override fun getPrivateKey(requested:String?):PrivateKey?=if(requested==alias) key else null
            override fun getCertificateChain(requested:String?):Array<X509Certificate>?=if(requested==alias) chain.copyOf() else null
        }
        return SSLContext.getInstance("TLS").apply {
            init(arrayOf(manager),arrayOf(BridgePairing.trust(pin)),SecureRandom())
        }
    }
}
