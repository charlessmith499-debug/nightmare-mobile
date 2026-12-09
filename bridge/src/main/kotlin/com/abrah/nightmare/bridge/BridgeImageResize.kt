package com.abrah.nightmare.bridge

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/** Independent media stage, not generative AI. Versioned wire format; bound
 * encoded size and target dimensions before Android allocates any bitmap. */
internal object BridgeImageResize {
    const val ID="duo.image.resize.v1"
    const val MAX_DIMENSION=2048
    const val MAX_PIXELS=4194304L
    const val MAX_ENCODED=8*1024*1024
    val descriptor=PipelinePlanner.Adapter(ID,"android-bitmap-bilinear-png-v1",PipelinePlanner.Backend.CPU)
    data class Request(val width:Int,val height:Int,val png:ByteArray)
    fun validSize(w:Int,h:Int)=w in 1..MAX_DIMENSION && h in 1..MAX_DIMENSION && w.toLong()*h<=MAX_PIXELS
    fun isPng(bytes:ByteArray)=bytes.size>=8 && bytes.copyOfRange(0,8).contentEquals(
        byteArrayOf(137.toByte(),80,78,71,13,10,26,10))
    fun encode(request:Request):ByteArray {
        require(validSize(request.width,request.height) && request.png.size in 8..MAX_ENCODED && isPng(request.png))
        return ByteArrayOutputStream().also { bytes ->
            DataOutputStream(bytes).use { out ->
                out.writeInt(request.width);out.writeInt(request.height)
                out.writeInt(request.png.size);out.write(request.png)
            }
        }.toByteArray()
    }
    fun decode(bytes:ByteArray):Request {
        require(bytes.size in 20..MAX_ENCODED+12)
        return DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            val w=input.readInt();val h=input.readInt();val n=input.readInt()
            require(validSize(w,h) && n in 8..MAX_ENCODED && n==bytes.size-12)
            val png=ByteArray(n).also { input.readFully(it) }
            require(isPng(png))
            Request(w,h,png)
        }
    }
}
