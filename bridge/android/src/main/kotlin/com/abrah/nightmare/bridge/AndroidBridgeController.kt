package com.abrah.nightmare.bridge

import java.net.InetSocketAddress
import java.util.UUID

/** Blocking call: caller must dispatch on a background executor owned by the UI.
 * The discovered address is only a routing hint, never a trust decision. */
internal class AndroidBridgeController(private val identity:AndroidBridgeIdentity) {
    private fun exchange(address:InetSocketAddress, adapter:String, payload:ByteArray,cancellation:BridgeStreamSession.Cancellation?=null):ByteArray {
        val host=requireNotNull(address.address)
        require(host.isSiteLocalAddress || host.isLinkLocalAddress)
        require(address.port in 1..65535)
        val pin=requireNotNull(identity.pairedPin()) { "Pair both devices first" }
        val leases=BridgePeer.Leases()
        val request=leases.issue(UUID.randomUUID().toString(),"stage",adapter,payload)
        val socket=BridgeWire.connect(identity.tls(),address,pin)
        cancellation?.attach(socket)
        val reply=try { BridgePeer.exchange(socket,request) } finally { cancellation?.detach(socket);socket.close() }
        check(reply.type==BridgeWire.Type.RESULT) { "Worker rejected the requested stage" }
        check(leases.commit(reply))
        return reply.payload
    }
    fun query(address:InetSocketAddress,cancellation:BridgeStreamSession.Cancellation?=null):BridgeCapabilities.Snapshot =
        BridgeCapabilities.decode(exchange(address,BridgeCapabilities.ADAPTER,byteArrayOf(),cancellation))
    fun generationOffer(address:InetSocketAddress,request:BridgeGenerationAllocation.Query,
        cancellation:BridgeStreamSession.Cancellation?=null):BridgeGenerationAllocation.Offer =
        BridgeGenerationAllocation.decodeOffer(exchange(address,BridgeGenerationAllocation.ADAPTER,
            BridgeGenerationAllocation.encode(request),cancellation))
    fun resize(address:InetSocketAddress,request:BridgeImageResize.Request):ByteArray {
        val capability=query(address)
        require(capability.thermalReady && BridgeImageResize.descriptor in capability.adapters) { "Worker is not ready for compatible image processing" }
        val bytes=exchange(address,BridgeImageResize.ID,BridgeImageResize.encode(request))
        val bounds=android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds=true }
        android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
        require(bounds.outMimeType=="image/png" && bounds.outWidth==request.width && bounds.outHeight==request.height)
        return bytes
    }
    fun pose(address:InetSocketAddress,request:BridgePoseFrame.Request,cancellation:BridgeStreamSession.Cancellation?=null):BridgePoseFrame.Result {
        val bytes=exchange(address,BridgePoseFrame.ID,BridgePoseFrame.encodeRequest(request),cancellation)
        return BridgePoseFrame.decodeResult(bytes).also { require(it.people.size<=request.limit) }
    }
    /** Internal only: no remote generation UI until device validation and
     * local approval flow are implemented. Caller owns the returned file. */
    fun generate(address:InetSocketAddress,request:BridgeGenerateJob.Request,privateDir:java.io.File,
        cancellation:BridgeStreamSession.Cancellation,onProgress:(String)->Unit={}):java.io.File {
        val host=requireNotNull(address.address)
        require(host.isSiteLocalAddress || host.isLinkLocalAddress)
        require(address.port in 1..65535)
        val pin=requireNotNull(identity.pairedPin())
        val job=BridgeWire.Message(BridgeWire.Type.STREAM_REQUEST,UUID.randomUUID().toString(),
            "generate",1,request.kind.adapterId,BridgeGenerateJob.encode(request))
        val output=BridgeStreamSession.exchange(BridgeWire.connect(identity.tls(),address,pin),job,privateDir,cancellation,onProgress=onProgress)
        try {
            require(!cancellation.cancelled)
            onProgress("Verifying returned media")
            when(request.kind) {
                BridgeGenerateJob.Kind.IMAGE -> {
                    val b=android.graphics.BitmapFactory.Options().apply{inJustDecodeBounds=true}
                    android.graphics.BitmapFactory.decodeFile(output.absolutePath,b)
                    require(b.outMimeType=="image/png" && b.outWidth==request.width && b.outHeight==request.height)
                }
                BridgeGenerateJob.Kind.VIDEO -> {
                    val m=android.media.MediaMetadataRetriever()
                    try {
                        m.setDataSource(output.absolutePath)
                        require(m.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()==request.width)
                        require(m.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()==request.height)
                        val duration=m.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: error("Missing duration")
                        require(kotlin.math.abs(duration-request.seconds*1000L)<=250)
                    } finally {m.release()}
                }
            }
            return output
        } catch(e:Throwable) { output.delete();throw e }
    }
}
