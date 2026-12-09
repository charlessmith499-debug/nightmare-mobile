package com.abrah.nightmare.bridge

import java.net.InetSocketAddress
import java.util.UUID

/** Blocking call: caller must dispatch on a background executor owned by the UI.
 * The discovered address is only a routing hint, never a trust decision. */
internal class AndroidBridgeController(private val identity:AndroidBridgeIdentity) {
    private fun exchange(address:InetSocketAddress, adapter:String, payload:ByteArray):ByteArray {
        val host=requireNotNull(address.address)
        require(host.isSiteLocalAddress || host.isLinkLocalAddress)
        require(address.port in 1..65535)
        val pin=requireNotNull(identity.pairedPin()) { "Pair both devices first" }
        val leases=BridgePeer.Leases()
        val request=leases.issue(UUID.randomUUID().toString(),"stage",adapter,payload)
        val reply=BridgePeer.exchange(BridgeWire.connect(identity.tls(),address,pin),request)
        check(reply.type==BridgeWire.Type.RESULT) { "Worker rejected the requested stage" }
        check(leases.commit(reply))
        return reply.payload
    }
    fun query(address:InetSocketAddress):BridgeCapabilities.Snapshot =
        BridgeCapabilities.decode(exchange(address,BridgeCapabilities.ADAPTER,byteArrayOf()))
    fun resize(address:InetSocketAddress,request:BridgeImageResize.Request):ByteArray {
        val capability=query(address)
        require(capability.thermalReady && BridgeImageResize.descriptor in capability.adapters) { "Worker is not ready for compatible image processing" }
        val bytes=exchange(address,BridgeImageResize.ID,BridgeImageResize.encode(request))
        val bounds=android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds=true }
        android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
        require(bounds.outMimeType=="image/png" && bounds.outWidth==request.width && bounds.outHeight==request.height)
        return bytes
    }
    fun pose(address:InetSocketAddress,request:BridgePoseFrame.Request):BridgePoseFrame.Result {
        val bytes=exchange(address,BridgePoseFrame.ID,BridgePoseFrame.encodeRequest(request))
        return BridgePoseFrame.decodeResult(bytes).also { require(it.people.size<=request.limit) }
    }
}
