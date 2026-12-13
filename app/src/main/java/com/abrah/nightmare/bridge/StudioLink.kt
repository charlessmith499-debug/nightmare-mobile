package com.abrah.nightmare.bridge

import android.content.Context
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import org.json.JSONObject
import kotlin.concurrent.thread

internal class StudioLink(context:Context,identity:AndroidBridgeIdentity,host:String):Closeable {
    private val pin=requireNotNull(identity.pairedPin())
    private val peer=BridgePairing.format(pin)
    private val self=identity.fingerprint()
    val actor=if(self<peer)0 else 1
    val root=File(context.noBackupFilesDir,"studio/$self/$peer").apply{mkdirs()}
    val media=StudioMedia(context,root)
    private val tls=identity.tls()
    private val destination=InetSocketAddress(InetAddress.getByName(host).also{
        require(it.isSiteLocalAddress && host==it.hostAddress)
    },PORT)
    private val journal=if(actor==0) StudioJournal(File(root,"journal.json")) else null
    private val listener=BridgeWire.listen(tls,InetSocketAddress(localAddress(),PORT))
    @Volatile private var active:javax.net.ssl.SSLSocket?=null
    @Volatile var bytesPerSecond=0L
        private set
    init {
        thread(name="Studio bridge",isDaemon=true) {
            while(!listener.isClosed) {
                try {
                    BridgeWire.accept(listener,pin).use { socket ->
                        active=socket
                        if(listener.isClosed)return@thread
                        val request=JSONObject(BridgeWire.read(socket).decodeToString())
                        val bytes=if(request.getString("op")=="chunk")
                            media.chunk(request.getString("hash"),request.getLong("offset"))
                        else requireNotNull(journal).exchange(1,request).toString().toByteArray()
                        BridgeWire.write(socket,bytes)
                    }
                } catch(_:Exception) {
                    // Bad pins, failed frames and idle timeouts affect this connection only.
                } finally { active=null }
            }
        }
    }
    private fun remote(msg:JSONObject):ByteArray {
        check(!listener.isClosed)
        return BridgeWire.connect(tls,destination,pin).use {
            BridgeWire.write(it,msg.toString().toByteArray())
            BridgeWire.read(it)
        }
    }
    fun exchange(msg:JSONObject)=journal?.exchange(0,msg) ?: JSONObject(remote(msg).decodeToString())
    fun fetch(hash:String,offset:Long):ByteArray {
        val start=System.nanoTime()
        val bytes=remote(JSONObject().put("op","chunk").put("hash",hash).put("offset",offset))
        bytesPerSecond=bytes.size*1000000000L/(System.nanoTime()-start).coerceAtLeast(1)
        return bytes
    }
    override fun close() {
        listener.close()
        active?.close()
    }
    companion object {
        private const val PORT=41372
        fun localAddress():InetAddress=NetworkInterface.getNetworkInterfaces().toList()
            .flatMap{it.inetAddresses.toList()}.first{it.isSiteLocalAddress && it is java.net.Inet4Address}
    }
}
