package com.abrah.nightmare.bridge
internal object BridgeImageResizeSmoke {
    @JvmStatic fun main(args:Array<String>) {
        val signature=byteArrayOf(137.toByte(),80,78,71,13,10,26,10)
        val request=BridgeImageResize.Request(64,64,signature)
        val encoded=BridgeImageResize.encode(request)
        val decoded=BridgeImageResize.decode(encoded)
        check(decoded.width==64 && decoded.height==64 && decoded.png.contentEquals(signature))
        check(runCatching{BridgeImageResize.decode(encoded+byteArrayOf(0))}.isFailure)
        check(runCatching{BridgeImageResize.decode(encoded.copyOf(19))}.isFailure)
        check(runCatching{BridgeImageResize.encode(request.copy(width=4096))}.isFailure)
        check(runCatching{BridgeImageResize.encode(request.copy(png=ByteArray(8)))}.isFailure)
        check(BridgeImageResize.descriptor.backend==PipelinePlanner.Backend.CPU)
        println("Image resize wire format and bounds passed; Android bitmap processing needs device validation")
    }
}
