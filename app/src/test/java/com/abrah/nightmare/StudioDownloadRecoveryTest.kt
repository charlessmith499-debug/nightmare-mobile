package com.abrah.nightmare

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import kotlin.io.path.createTempDirectory
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28], manifest=Config.NONE)
class StudioDownloadRecoveryTest {
    @Test fun completeRangeHeaderMustMatchRequestedOffsetsAndObjectSize() {
        assertTrue(ModelInstaller.matchesContentRange("bytes 512-1023/4096",512,1023,4096))
        assertFalse(ModelInstaller.matchesContentRange("bytes 513-1023/4096",512,1023,4096))
        assertFalse(ModelInstaller.matchesContentRange("bytes 512-1022/4096",512,1023,4096))
        assertFalse(ModelInstaller.matchesContentRange("bytes 512-1023/8192",512,1023,4096))
        assertFalse(ModelInstaller.matchesContentRange("bytes 512-1023/*",512,1023,4096))
        assertFalse(ModelInstaller.matchesContentRange(null,512,1023,4096))
    }

    @Test fun storageGateCountsCheckpointNotSparseLength() {
        val root=createTempDirectory("studio-space-").toFile()
        try {
            val dest=File(root,"model")
            val mt=File(dest.path+".mt")
            val side=File(dest.path+".mt.ranges")
            RandomAccessFile(mt,"rw").use { it.setLength(4096) }
            side.writeText("512 512 512 512")
            assertEquals(2048L,ModelInstaller.retainedDownloadBytes(dest,4096))
            side.writeText("1025 0 0 0")
            assertEquals(0L,ModelInstaller.retainedDownloadBytes(dest,4096))
            side.writeText("512 512 512 512")
            File(dest.path+".part").writeBytes(ByteArray(256))
            assertEquals(256L,ModelInstaller.retainedDownloadBytes(dest,4096))
            dest.writeBytes(ByteArray(4096))
            assertEquals(4096L,ModelInstaller.retainedDownloadBytes(dest,4096))
        } finally { root.deleteRecursively() }
    }

    @Test fun resumeRefusalDoesNotEraseSingleStream() {
        val root=createTempDirectory("studio-single-").toFile()
        val dest=File(root,"model")
        val part=File(dest.path+".part")
        val saved=ByteArray(512){it.toByte()}
        part.writeBytes(saved)
        val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
        server.createContext("/model") { e ->
            e.sendResponseHeaders(200,-1)
            e.close()
        }
        server.start()
        try {
            val error=runCatching {
                ModelInstaller.fetch("http://127.0.0.1:${server.address.port}/model",dest,4096L,"test",{})
            }.exceptionOrNull()
            assertTrue(error is IOException)
            assertTrue(part.readBytes().contentEquals(saved))
            assertFalse(dest.exists())
        } finally { server.stop(0);root.deleteRecursively() }
    }

    @Test fun parallelResumeSurvivesRefusalAndFinishesWithCorrectBytes() {
        val root=createTempDirectory("studio-ranges-").toFile()
        val dest=File(root,"model")
        val mt=File(dest.path+".mt")
        val side=File(dest.path+".mt.ranges")
        val data=ByteArray(16384){((it*17+it/37)%251).toByte()}
        val saved=512
        val size=data.size/4
        RandomAccessFile(mt,"rw").use { file ->
            file.setLength(data.size.toLong())
            repeat(4){ i -> file.seek((i*size).toLong());file.write(data,i*size,saved) }
        }
        side.writeText("512 512 512 512")
        val old=ModelInstaller.parallelMinBytes
        ModelInstaller.parallelMinBytes=1L
        val accept=java.util.concurrent.atomic.AtomicBoolean(false)
        val executor=Executors.newFixedThreadPool(4)
        val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
        server.executor=executor
        server.createContext("/model") { e ->
            try {
                if(!accept.get()) e.sendResponseHeaders(200,-1)
                else {
                    val range=e.requestHeaders.getFirst("Range").removePrefix("bytes=").split("-")
                    val start=range[0].toInt()
                    val end=range[1].toInt()
                    e.responseHeaders.set("Content-Range","bytes $start-$end/${data.size}")
                    e.sendResponseHeaders(206,(end-start+1).toLong())
                    e.responseBody.use { it.write(data,start,end-start+1) }
                }
            } finally {e.close()}
        }
        server.start()
        val url="http://127.0.0.1:${server.address.port}/model"
        try {
            val error=runCatching {ModelInstaller.fetch(url,dest,data.size.toLong(),"test",{})}.exceptionOrNull()
            assertTrue(error is IOException)
            assertTrue(mt.exists())
            assertEquals("512 512 512 512",side.readText())
            assertFalse(dest.exists())
            accept.set(true)
            ModelInstaller.fetch(url,dest,data.size.toLong(),"test",{})
            assertArrayEquals(data,dest.readBytes())
            assertFalse(side.exists())
        } finally {
            server.stop(0);executor.shutdownNow()
            ModelInstaller.parallelMinBytes=old
            root.deleteRecursively()
        }
    }
}
