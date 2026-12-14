package com.abrah.nightmare

import java.net.ServerSocket
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.InetAddress
import java.util.concurrent.Executors
import kotlin.io.path.createTempDirectory
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35], application=android.app.Application::class)
class StudioDownloadRecoveryTest {
    // Keep the fixture on Android's standard java.net API instead of jdk.httpserver.
    private class RangeServer(private val data:ByteArray=ByteArray(0)):java.io.Closeable {
        private val listener=ServerSocket(0,16,InetAddress.getByName("127.0.0.1"))
        private val pool=Executors.newFixedThreadPool(4)
        val accept=java.util.concurrent.atomic.AtomicBoolean(false)
        val requests=java.util.concurrent.atomic.AtomicInteger()
        val url="http://127.0.0.1:${listener.localPort}/model"
        private val thread=kotlin.concurrent.thread(isDaemon=true,name="test range listener") {
            while(!listener.isClosed) {
                val socket=try {listener.accept()} catch(e:IOException) {break}
                try {
                    pool.execute {
                        socket.use { s ->
                            s.soTimeout=5000
                            val reader=s.getInputStream().bufferedReader(Charsets.US_ASCII)
                            reader.readLine() ?: return@use
                            var range:String?=null
                            while(true) {
                                val line=reader.readLine() ?: break
                                if(line.isEmpty())break
                                if(line.startsWith("Range:",ignoreCase=true))range=line.substringAfter(':').trim()
                            }
                            requests.incrementAndGet()
                            val out=s.getOutputStream()
                            if(!accept.get()) {
                                out.write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                            } else {
                                val parts=requireNotNull(range).removePrefix("bytes=").split("-")
                                val start=parts[0].toInt()
                                val end=parts[1].toInt()
                                require(start in data.indices && end in start until data.size)
                                val length=end-start+1
                                out.write(("HTTP/1.1 206 Partial Content\r\nContent-Range: bytes $start-$end/${data.size}\r\n"+
                                    "Content-Length: $length\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                                out.write(data,start,length)
                            }
                            out.flush()
                        }
                    }
                } catch(e:java.util.concurrent.RejectedExecutionException) {socket.close()}
            }
        }
        override fun close() {
            listener.close()
            thread.join(5000)
            pool.shutdownNow()
            pool.awaitTermination(5,java.util.concurrent.TimeUnit.SECONDS)
        }
    }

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
        val server=RangeServer()
        try {
            val error=runCatching {
                ModelInstaller.fetch(server.url,dest,4096L,"test",{})
            }.exceptionOrNull()
            assertTrue(error is IOException)
            assertTrue(server.requests.get()>0)
            assertTrue(part.readBytes().contentEquals(saved))
            assertFalse(dest.exists())
        } finally { server.close();root.deleteRecursively() }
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
        val server=RangeServer(data)
        val url=server.url
        try {
            val error=runCatching {ModelInstaller.fetch(url,dest,data.size.toLong(),"test",{})}.exceptionOrNull()
            assertTrue(error is IOException)
            assertTrue(mt.exists())
            assertEquals("512 512 512 512",side.readText())
            assertFalse(dest.exists())
            assertTrue(server.requests.get()>0)
            server.accept.set(true)
            ModelInstaller.fetch(url,dest,data.size.toLong(),"test",{})
            assertArrayEquals(data,dest.readBytes())
            assertFalse(side.exists())
        } finally {
            server.close()
            ModelInstaller.parallelMinBytes=old
            root.deleteRecursively()
        }
    }
}
