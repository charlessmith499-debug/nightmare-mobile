package com.abrah.nightmare.bridge

import java.io.*
import java.nio.file.Files

internal object BridgeStreamSmoke {
    @JvmStatic fun main(args:Array<String>) {
        val root=Files.createTempDirectory("duo-stream").toFile()
        try {
            val source=File(root,"source.bin")
            val wire=File(root,"wire.bin")
            val data=ByteArray(BridgeArtifactStream.CHUNK){i->(i%251).toByte()}
            source.outputStream().use { out->repeat(80){out.write(data)} }
            check(source.length()>BridgeWire.MAX_PAYLOAD)
            DataOutputStream(wire.outputStream().buffered()).use{BridgeArtifactStream.send(it,source)}
            val received=DataInputStream(wire.inputStream().buffered()).use{BridgeArtifactStream.receive(it,root)}
            check(received.length()==source.length())
            check(BridgeModelManifest.fingerprint(listOf("v1"),listOf(BridgeModelManifest.Entry("data",received)))==
                BridgeModelManifest.fingerprint(listOf("v1"),listOf(BridgeModelManifest.Entry("data",source))))
            received.delete()
            fun rejects(cancelled:()->Boolean={false},max:Long=BridgeArtifactStream.MAX_BYTES) {
                check(runCatching{DataInputStream(wire.inputStream().buffered()).use{
                    BridgeArtifactStream.receive(it,root,cancelled,max)
                }}.isFailure)
                check(root.listFiles()!!.none{it.name.endsWith(".part") || it.name.endsWith(".verified")})
            }
            rejects(max=1024)
            var checks=0
            rejects(cancelled={++checks>4})
            RandomAccessFile(wire,"rw").use{f->val last=f.length()-1;f.seek(last);val old=f.read();f.seek(last);f.write(old xor 1)}
            rejects()
            RandomAccessFile(wire,"rw").use{it.setLength(1024)}
            rejects()
        } finally {root.deleteRecursively()}
        println("Large streamed artifact integrity and cleanup tests passed")
    }
}
