package com.abrah.nightmare.bridge

import java.io.BufferedInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** Host-testable preflight for the experimental native H3VLAT01 format.
 * The decoder contract must be selected from locally verified weights and
 * runtime, not inferred from untrusted artifact metadata.
 */
internal object H3VideoLatent {
    const val HEADER_BYTES = 80
    const val MAX_BYTES = 128L * 1024 * 1024
    const val CHANNELS = 24
    const val SCALE = 16
    data class Shape(val width:Int,val height:Int,val frames:Int,val fps:Int=24) {
        init {
            require(width in 32..2048 && height in 32..2048 && width%SCALE==0 && height%SCALE==0)
            require(frames in 22..243 && (frames-5)%17==0 && fps==24)
            require(bytes<=MAX_BYTES)
        }
        val dimensions get()=longArrayOf((width/SCALE).toLong(),(height/SCALE).toLong(),
            (5*((frames-5)/17)+2).toLong(),CHANNELS.toLong(),1)
        val bytes get()=HEADER_BYTES+4L*dimensions.fold(1L){a,b->a*b}
    }
    data class Contract(val engineSha256:String,val vaeSha256:String) {
        init {
            require(engineSha256.matches(Regex("[0-9a-f]{64}")))
            require(vaeSha256.matches(Regex("[0-9a-f]{64}")))
        }
    }

    fun verify(file:File,shape:Shape,expectedHash:String,local:Contract,offered:Contract,
               cancelled:()->Boolean={false}) {
        require(local==offered) { "H3 VAE engine or weight mismatch" }
        require(expectedHash.matches(Regex("[0-9a-f]{64}")))
        require(file.isFile && file.length()==shape.bytes)
        val digest=MessageDigest.getInstance("SHA-256")
        BufferedInputStream(file.inputStream()).use { input ->
            fun readExactly(buf:ByteArray,n:Int) {
                var offset=0
                while(offset<n) {
                    check(!cancelled()) { "H3 latent verification cancelled" }
                    val got=input.read(buf,offset,n-offset)
                    require(got>0) { "Truncated H3 latent" }
                    offset+=got
                }
                digest.update(buf,0,n)
            }
            val header=ByteArray(HEADER_BYTES)
            readExactly(header,header.size)
            require(String(header,0,8,Charsets.US_ASCII)=="H3VLAT01")
            val data=ByteBuffer.wrap(header,8,72).order(ByteOrder.LITTLE_ENDIAN)
            require(data.long==shape.width.toLong() && data.long==shape.height.toLong() &&
                data.long==shape.frames.toLong() && data.long==shape.fps.toLong())
            for(d in shape.dimensions)require(data.long==d)
            var left=shape.bytes-HEADER_BYTES
            val buf=ByteArray(64*1024)
            while(left>0) {
                val n=minOf(left,buf.size.toLong()).toInt()
                readExactly(buf,n)
                val floats=ByteBuffer.wrap(buf,0,n).order(ByteOrder.LITTLE_ENDIAN)
                while(floats.remaining()>0)require(floats.float.isFinite()) { "Non-finite H3 latent" }
                left-=n
            }
            require(input.read()==-1)
        }
        val hash=digest.digest().joinToString("") { "%02x".format(it) }
        require(hash==expectedHash) { "H3 latent SHA-256 mismatch" }
    }
}
