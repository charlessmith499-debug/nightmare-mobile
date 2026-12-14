package com.abrah.nightmare.bridge

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Socket
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** No payload encryption. Signed ephemeral ECDH authenticates the approved
 * certificate pins, binds the connection roles, and derives directional
 * integrity keys. No secret is transmitted in plaintext. */
internal object LocalBridgeAuth {
    private fun mac(key:ByteArray,data:ByteArray):ByteArray =
        Mac.getInstance("HmacSHA256").apply{init(SecretKeySpec(key,"HmacSHA256"))}.doFinal(data)
    fun authenticate(raw:Socket,client:Boolean,key:PrivateKey,certificate:X509Certificate,pin:ByteArray):LocalFrameAuth {
        raw.soTimeout=120000
        val input=DataInputStream(raw.getInputStream())
        val output=DataOutputStream(raw.getOutputStream())
        fun send(bytes:ByteArray) {
            require(bytes.size in 1..8192)
            output.writeInt(bytes.size);output.write(bytes);output.flush()
        }
        fun read():ByteArray {
            val length=input.readInt()
            if(length !in 1..8192)throw IOException("Invalid local authentication message")
            return ByteArray(length).also(input::readFully)
        }
        val ephemeral=KeyPairGenerator.getInstance("EC").apply{initialize(ECGenParameterSpec("secp256r1"))}.generateKeyPair()
        val ownCert=certificate.encoded
        val ownPub=ephemeral.public.encoded
        send(ownCert);send(ownPub)
        val peerCert=read()
        val peerPub=read()
        val remote=CertificateFactory.getInstance("X.509").generateCertificate(peerCert.inputStream()) as X509Certificate
        BridgePairing.trust(pin).checkServerTrusted(arrayOf(remote),"EC")
        val cCert=if(client)ownCert else peerCert
        val sCert=if(client)peerCert else ownCert
        val cPub=if(client)ownPub else peerPub
        val sPub=if(client)peerPub else ownPub
        // Fixed-size hashes eliminate ambiguous field concatenation.
        val transcript=BridgeWire.digest("Studio trusted local v4".toByteArray()+
            BridgeWire.digest(cCert)+BridgeWire.digest(sCert)+BridgeWire.digest(cPub)+BridgeWire.digest(sPub))
        val ownRole=if(client)1.toByte() else 2.toByte()
        val peerRole=if(client)2.toByte() else 1.toByte()
        val signature=Signature.getInstance("SHA256withECDSA").apply{initSign(key);update(transcript);update(ownRole)}.sign()
        send(signature)
        val peerSignature=read()
        if(!Signature.getInstance("SHA256withECDSA").apply{
                initVerify(remote.publicKey);update(transcript);update(peerRole)
            }.verify(peerSignature))throw javax.net.ssl.SSLPeerUnverifiedException("Local peer signature failed")
        val publicKey=KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(peerPub))
        val secret=KeyAgreement.getInstance("ECDH").apply{init(ephemeral.private);doPhase(publicKey,true)}.generateSecret()
        val prk=mac(transcript,secret)
        secret.fill(0)
        val c2s=mac(prk,"Studio client to server".toByteArray()+byteArrayOf(1))
        val s2c=mac(prk,"Studio server to client".toByteArray()+byteArrayOf(1))
        prk.fill(0)
        val result=if(client)LocalFrameAuth(c2s,s2c) else LocalFrameAuth(s2c,c2s)
        // Confirm both sides derived the same session keys before allowing work.
        val proof=transcript
        send(result.tag(2,proof))
        result.verify(2,proof,read())
        return result
    }
}

/** Directional, sequence-bound tags cover frame type, length and bytes.
 * Duplex serializes writes and reads on separate threads. */
internal class LocalFrameAuth(sendKey:ByteArray,receiveKey:ByteArray) {
    private val sending=Mac.getInstance("HmacSHA256").apply{init(SecretKeySpec(sendKey,"HmacSHA256"))}
    private val receiving=Mac.getInstance("HmacSHA256").apply{init(SecretKeySpec(receiveKey,"HmacSHA256"))}
    private var sent=0L
    private var received=0L
    private fun compute(mac:Mac,sequence:Long,kind:Int,data:ByteArray):ByteArray {
        mac.update(ByteBuffer.allocate(13).putLong(sequence).put(kind.toByte()).putInt(data.size).array())
        mac.update(data)
        return mac.doFinal()
    }
    fun tag(kind:Int,data:ByteArray):ByteArray=compute(sending,sent++,kind,data)
    fun verify(kind:Int,data:ByteArray,tag:ByteArray) {
        if(!MessageDigest.isEqual(compute(receiving,received,kind,data),tag))
            throw IOException("Local bridge frame integrity failed")
        received++
    }
}
