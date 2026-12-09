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
        onProgress:(String)->Unit={}):File = socket.use {
        require(request.type==BridgeWire.Type.STREAM_REQUEST)
        cancellation.attach(socket)
        try {
            // Long inference may produce no response for several minutes.
            socket.soTimeout=30*60*1000
            val out=DataOutputStream(socket.outputStream)
            val input=DataInputStream(socket.inputStream)
            BridgeWire.write(out,request)
            var response=BridgeWire.read(input)
            fun matches(m:BridgeWire.Message)=m.job==request.job && m.stage==request.stage &&
                m.attempt==request.attempt && m.adapter==request.adapter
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
