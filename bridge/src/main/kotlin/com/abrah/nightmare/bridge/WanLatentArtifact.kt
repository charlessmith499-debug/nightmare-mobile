package com.abrah.nightmare.bridge

import java.io.DataInputStream
import java.io.File
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** Validation of the pinned Wan engine's SD_DUMP_LATENT diagnostic format:
 * little-endian int64 rank, int64 ggml-order dimensions, float32 values.
 * Expected shape MUST come from a locally supported decoder contract, never
 * from the peer. No native decoder is invoked by this component.
 * Stream in bounded chunks; do not allocate a full latent on the Java heap. */
internal object WanLatentArtifact {
    data class Verified(val dimensions:List<Long>,val elements:Long,val sha256:String)
    fun verify(file:File,expected:List<Long>,maxBytes:Long=BridgeArtifactStream.MAX_BYTES,
        cancelled:()->Boolean={false}):Verified {
        require(maxBytes in 1..BridgeArtifactStream.MAX_BYTES)
        val shape=expected.toList()
        require(shape.size in 4..5 && shape.all{it>0})
        val headerBytes=(shape.size+1)*8L
        require(maxBytes>headerBytes)
        var elements=1L
        for(d in shape) {
            require(d<=((maxBytes-headerBytes)/4)/elements){"Latent exceeds byte budget"}
            elements*=d
        }
        val size=headerBytes+elements*4
        require(file.isFile && file.length()==size){"Unexpected latent file length"}
        val modified=file.lastModified()
        val digest=MessageDigest.getInstance("SHA-256")
        fun active(){
            if(cancelled() || Thread.currentThread().isInterrupted)
                throw InterruptedIOException("Latent validation cancelled")
        }
        DataInputStream(file.inputStream().buffered()).use{input->
            active()
            val header=ByteArray(headerBytes.toInt())
            input.readFully(header);digest.update(header)
            val h=ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            require(h.long==shape.size.toLong()){"Unexpected latent rank"}
            for(d in shape)require(h.long==d){"Unexpected latent dimension"}
            val buffer=ByteArray(BridgeArtifactStream.CHUNK)
            val values=ByteBuffer.wrap(buffer).order(ByteOrder.LITTLE_ENDIAN)
            var left=elements*4
            while(left>0) {
                active()
                val n=minOf(left,buffer.size.toLong()).toInt()
                input.readFully(buffer,0,n);digest.update(buffer,0,n)
                values.clear();values.limit(n)
                while(values.hasRemaining())require(values.float.isFinite()){"Non-finite latent"}
                left-=n
            }
            active()
            require(input.read()==-1 && file.length()==size && file.lastModified()==modified)
        }
        return Verified(shape,elements,BridgePairing.format(digest.digest()))
    }
}
