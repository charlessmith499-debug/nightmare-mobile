package com.abrah.nightmare.bridge

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLSocket

/** A streamed request uses the existing authenticated envelope for small job
 * parameters and a bounded, disk-backed result. Closing the controller socket
 * cancels the worker's execution; it never starts another job before this one exits. */
internal object BridgeStreamSession {
    interface Adapter : BridgePeer.Adapter {
        /** Return an owned temporary output file, deleted by the session. */
        fun executeFile(input:ByteArray):File
        fun executeFile(input:ByteArray, progress:(String)->Unit):File = executeFile(input)
        override fun execute(input:ByteArray):ByteArray =
            throw UnsupportedOperationException("Streaming required")
    }
    /** An explicitly registered, versioned adapter for a disk-backed input.
     * prepare must authorize the request and bound its input before any bytes arrive.
     * executeUploaded owns only its output; the session always deletes the input. */
    interface UploadAdapter: BridgePeer.Adapter {
        data class Intake(val privateDir:File,val maxBytes:Long)
        fun prepare(metadata:ByteArray):Intake
        fun executeUploaded(metadata:ByteArray,source:File,progress:(String)->Unit):File
        override fun execute(input:ByteArray):ByteArray = throw UnsupportedOperationException("Upload required")
    }
    class Cancellation : Closeable {
        private var socket:SSLSocket?=null
        private var localThread:Thread?=null
        @Volatile var cancelled=false
            private set
        @Synchronized fun attach(s:SSLSocket) {
            check(socket==null)
            if(cancelled){s.close();throw java.io.InterruptedIOException("Cancelled")}
            socket=s
        }
        @Synchronized fun detach(s:SSLSocket) { if(socket===s)socket=null }
        @Synchronized fun attachLocalThread() {
            check(localThread==null)
            if(cancelled)throw java.io.InterruptedIOException("Cancelled")
            localThread=Thread.currentThread()
        }
        @Synchronized fun detachLocalThread(){if(localThread===Thread.currentThread())localThread=null}
        @Synchronized override fun close() {
            cancelled=true
            localThread?.interrupt()
            runCatching{socket?.close()}
        }
    }
    fun exchange(socket:SSLSocket,request:BridgeWire.Message,dir:File,
        cancellation:Cancellation,maxBytes:Long=BridgeArtifactStream.MAX_BYTES,
        onProgress:(String)->Unit={}):File =
        exchangeInternal(socket,request,dir,cancellation,maxBytes,null,onProgress)

    fun exchangeUpload(socket:SSLSocket,request:BridgeWire.Message,source:File,dir:File,
        cancellation:Cancellation,maxBytes:Long=BridgeArtifactStream.MAX_BYTES,
        onProgress:(String)->Unit={}):File =
        exchangeInternal(socket,request,dir,cancellation,maxBytes,source,onProgress)

    private fun exchangeInternal(socket:SSLSocket,request:BridgeWire.Message,dir:File,
        cancellation:Cancellation,maxBytes:Long,source:File?,onProgress:(String)->Unit):File = socket.use {
        require(request.type==if(source==null) BridgeWire.Type.STREAM_REQUEST else BridgeWire.Type.UPLOAD_REQUEST)
        cancellation.attach(socket)
        try {
            // Long inference may produce no response for several minutes.
            socket.soTimeout=30*60*1000
            val out=DataOutputStream(socket.outputStream)
            val input=DataInputStream(socket.inputStream)
            BridgeWire.write(out,request)
            fun matches(m:BridgeWire.Message)=m.job==request.job && m.stage==request.stage &&
                m.attempt==request.attempt && m.adapter==request.adapter
            if(source!=null) {
                val ready=BridgeWire.read(input)
                require(matches(ready) && ready.type==BridgeWire.Type.UPLOAD_READY && ready.payload.size==8) {
                    "Worker refused artifact upload"
                }
                val limit=java.nio.ByteBuffer.wrap(ready.payload).long
                require(limit in 1..BridgeArtifactStream.MAX_BYTES && source.isFile && source.length() in 1..limit)
                onProgress("Sending verified stage input")
                BridgeArtifactStream.send(out,source,{cancellation.cancelled})
            }
            var response=BridgeWire.read(input)
            var updates=0
            while(response.type==BridgeWire.Type.STREAM_PROGRESS) {
                require(matches(response) && response.payload.size in 1..256 && ++updates<=10000)
                onProgress(response.payload.toString(Charsets.UTF_8))
                response=BridgeWire.read(input)
            }
            require(matches(response))
            require(response.type==BridgeWire.Type.STREAM_RESULT && response.payload.isEmpty()) {
                "Worker refused or failed generation"
            }
            onProgress("Receiving verified result")
            BridgeArtifactStream.receive(input,dir,{cancellation.cancelled},maxBytes)
        } finally { cancellation.detach(socket) }
    }

    /** Only call on an already authenticated socket. Upload is authorized before
     * receiving and resource readiness rechecked before starting the adapter.
     * No cancellation monitor races the upload reader: start it after receive. */
    fun serveUpload(socket:SSLSocket,request:BridgeWire.Message,adapter:UploadAdapter,ready:()->Boolean) {
        require(request.type==BridgeWire.Type.UPLOAD_REQUEST && request.adapter==adapter.id)
        var source:File?=null
        var handedOff=false
        try {
            check(ready())
            val intake=adapter.prepare(request.payload)
            require(intake.maxBytes in 1..BridgeArtifactStream.MAX_BYTES && intake.privateDir.isDirectory)
            socket.soTimeout=30_000
            val output=DataOutputStream(socket.outputStream)
            BridgeWire.write(output,request.copy(type=BridgeWire.Type.UPLOAD_READY,
                payload=java.nio.ByteBuffer.allocate(8).putLong(intake.maxBytes).array()))
            val received=BridgeArtifactStream.receive(DataInputStream(socket.inputStream),intake.privateDir,
                maxBytes=intake.maxBytes)
            source=received
            check(ready())
            val wrapped=object:Adapter {
                override val id=adapter.id
                override fun executeFile(input:ByteArray):File=executeFile(input){}
                override fun executeFile(input:ByteArray,progress:(String)->Unit):File {
                    val outputFile=adapter.executeUploaded(input,received,progress)
                    require(outputFile.canonicalFile!=received.canonicalFile){"Output must be independently owned"}
                    return outputFile
                }
            }
            handedOff=true
            serve(socket,request.copy(type=BridgeWire.Type.STREAM_REQUEST),wrapped)
        } catch(e:Exception) {
            if(!handedOff)runCatching{BridgeWire.write(DataOutputStream(socket.outputStream),
                request.copy(type=BridgeWire.Type.ERROR,payload=byteArrayOf()))}
        } finally {source?.delete()}
    }

    fun serve(socket:SSLSocket,request:BridgeWire.Message,adapter:Adapter) {
        require(request.type==BridgeWire.Type.STREAM_REQUEST && request.adapter==adapter.id)
        val out=DataOutputStream(socket.outputStream)
        val jobThread=Thread.currentThread()
        val done=AtomicBoolean(false)
        val cancelled=AtomicBoolean(false)
        socket.soTimeout=0
        // The controller sends no further bytes. EOF/disconnect or unexpected
        // input revokes this job; interrupt the actual adapter execution thread.
        val monitor=Thread({
            try { socket.inputStream.read() } catch(_:Exception) {}
            synchronized(done) {
                if(!done.get()){cancelled.set(true);jobThread.interrupt()}
            }
        },"duo-stream-cancel").apply{isDaemon=true;start()}
        var file:File?=null
        var started=false
        try {
            var updates=0
            val progressLock=Any()
            var lastProgress=0L
            var lastPhase=""
            file=adapter.executeFile(request.payload) { phase ->
                synchronized(progressLock) {
                    check(!cancelled.get() && !jobThread.isInterrupted)
                    val now=System.nanoTime()
                    val isStep=phase.startsWith("Inference: ")
                    if(phase!=lastPhase && (!isStep || now-lastProgress>=250_000_000L)) {
                        val bytes=phase.toByteArray(Charsets.UTF_8)
                        require(bytes.size in 1..256 && ++updates<=10000)
                        BridgeWire.write(out,request.copy(type=BridgeWire.Type.STREAM_PROGRESS,payload=bytes))
                        lastPhase=phase;lastProgress=now
                    }
                }
            }
            check(!cancelled.get() && !jobThread.isInterrupted)
            require(file.isFile && file.length() in 1..BridgeArtifactStream.MAX_BYTES)
            BridgeWire.write(out,request.copy(type=BridgeWire.Type.STREAM_RESULT,payload=byteArrayOf()))
            started=true
            BridgeArtifactStream.send(out,file,{cancelled.get()})
        } catch(e:Exception) {
            if(!started && !cancelled.get() && !jobThread.isInterrupted)
                runCatching{BridgeWire.write(out,request.copy(type=BridgeWire.Type.ERROR,payload=byteArrayOf()))}
        } finally {
            synchronized(done){done.set(true)}
            file?.delete()
            runCatching{socket.close()}
            // Only the peer-induced interrupt is consumed; service shutdown
            // also closes its listener, which prevents accepting new work.
            if(cancelled.get())Thread.interrupted()
            runCatching{monitor.join(1000)}
        }
    }
}
