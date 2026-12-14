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
internal class AndroidBridgeIdentity(
    context: Context,
    // Existing AndroidKeyStore authorizations cannot be changed in place.
    // Preserve v1 keys/pairing and require explicit comparison with the v2 identity.
    private val alias: String = "studio.bridge.ec.v2",
    preferenceName: String = "studio_bridge_pair_v2"
) {
    private val prefs=context.applicationContext.getSharedPreferences(preferenceName,Context.MODE_PRIVATE)
    @Synchronized private fun store(): KeyStore {
        val ks=KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if(!ks.containsAlias(alias)) {
            val generator=KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC,"AndroidKeyStore")
            generator.initialize(KeyGenParameterSpec.Builder(alias,
                KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                // Conscrypt can sign an already-computed ECDSA digest during TLS.
                .setDigests(KeyProperties.DIGEST_NONE,KeyProperties.DIGEST_SHA256,
                    KeyProperties.DIGEST_SHA384,KeyProperties.DIGEST_SHA512)
                .setCertificateSubject(X500Principal("CN=H3 Studio device"))
                .build())
            generator.generateKeyPair()
        }
        return ks
    }
    fun fingerprint(): String=BridgePairing.format(BridgeWire.digest(store().getCertificate(alias).encoded))
    fun pairedPin(): ByteArray?=prefs.getString("peer",null)?.let(BridgePairing::parse)
    /** Persist only after the user compares both screens and mutual authentication proves key possession. */
    fun confirmPeer(observed:String,confirmedCode:String) {
        require(confirmedCode==BridgeWire.code(fingerprint(),observed))
        val pin=BridgePairing.parse(observed)
        require(BridgePairing.format(pin)!=fingerprint()) { "Cannot pair this device with itself" }
        check(prefs.edit().putString("peer",BridgePairing.format(pin)).commit())
    }
    /** Owner must close active worker/controller sessions before forgetting a peer. */
    fun forgetPeer() { check(prefs.edit().remove("peer").commit()) }
    fun localAuth(raw:Socket,client:Boolean,pin:ByteArray):LocalFrameAuth {
        val ks=store()
        return LocalBridgeAuth.authenticate(raw,client,ks.getKey(alias,null) as PrivateKey,
            ks.getCertificate(alias) as X509Certificate,pin)
    }
    fun tls(pin:ByteArray): SSLContext {
        require(pin.size==32)
        val ks=store()
        val key=ks.getKey(alias,null) as PrivateKey
        val chain=ks.getCertificateChain(alias).map { it as X509Certificate }.toTypedArray()
        return bridgeTls(alias,key,chain,pin)
    }
}
