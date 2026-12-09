package com.abrah.nightmare.bridge

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/** Runs only inside the mutually authenticated TLS channel. No peer-supplied paths.
 * Fixed-size chunks, explicit length, final content digest and private temp file.
 * A caller owns and must delete the completed file when no longer needed. */
internal object BridgeArtifactStream {
    const val MAX_BYTES=512L*1024*1024
    const val CHUNK=256*1024
    private const val MAGIC=0x4e445331
    private fun checkActive(cancelled:()->Boolean) {
        if(cancelled() || Thread.currentThread().isInterrupted)
            throw java.io.InterruptedIOException("Artifact transfer cancelled")
    }
    fun send(out:DataOutputStream,file:File,cancelled:()->Boolean={false}) {
        val size=file.length()
        require(file.isFile && size in 1..MAX_BYTES)
        val modified=file.lastModified()
        val digest=MessageDigest.getInstance("SHA-256")
        out.writeInt(MAGIC);out.writeLong(size)
        var remaining=size
        val buffer=ByteArray(CHUNK)
        DataInputStream(file.inputStream().buffered()).use { input ->
            while(remaining>0) {
                checkActive(cancelled)
                val n=minOf(remaining,CHUNK.toLong()).toInt()
                input.readFully(buffer,0,n)
                digest.update(buffer,0,n);out.writeInt(n);out.write(buffer,0,n)
                remaining-=n
            }
            require(input.read()==-1 && file.length()==size && file.lastModified()==modified)
        }
        checkActive(cancelled)
        out.writeInt(0);out.write(digest.digest());out.flush()
    }
    fun receive(input:DataInputStream,privateDir:File,cancelled:()->Boolean={false},
        maxBytes:Long=MAX_BYTES):File {
        require(maxBytes in 1..MAX_BYTES)
        require(privateDir.isDirectory)
        require(input.readInt()==MAGIC)
        val size=input.readLong()
        require(size in 1..maxBytes && privateDir.usableSpace>=size+16L*1024*1024)
        val temp=File.createTempFile("duo-recv-",".part",privateDir)
        val digest=MessageDigest.getInstance("SHA-256")
        try {
            FileOutputStream(temp).use { out ->
                val buffer=ByteArray(CHUNK)
                var remaining=size
                while(remaining>0) {
                    checkActive(cancelled)
                    val n=input.readInt()
                    require(n in 1..CHUNK && n.toLong()<=remaining)
                    input.readFully(buffer,0,n);digest.update(buffer,0,n);out.write(buffer,0,n)
                    remaining-=n
                }
                require(input.readInt()==0)
                val expected=ByteArray(32).also{input.readFully(it)}
                require(MessageDigest.isEqual(expected,digest.digest())){"Stream checksum mismatch"}
                checkActive(cancelled)
                out.fd.sync()
            }
            val completed=File(temp.parentFile,temp.name.removeSuffix(".part")+".verified")
            check(temp.renameTo(completed)){"Cannot commit verified artifact"}
            return completed
        } finally {temp.delete()}
    }
}
