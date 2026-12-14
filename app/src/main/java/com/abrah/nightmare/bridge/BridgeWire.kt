package com.abrah.nightmare.bridge

import java.io.*
import java.net.*
import java.security.MessageDigest
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

/** The only data sent before manual verification is the protocol ID and public certificate hash. */
internal object BridgeWire {
    fun digest(bytes:ByteArray):ByteArray=MessageDigest.getInstance("SHA-256").digest(bytes)

    const val PROTOCOL_MAGIC=0x48334104
    class ProtocolException(message:String):IOException(message)
    fun checkHelloMagic(received:Int) {
        if(received==PROTOCOL_MAGIC)return
        val actual=received.toUInt().toString(16).padStart(8,'0')
        if(received ushr 8 == PROTOCOL_MAGIC ushr 8) {
            throw ProtocolException("Studio bridge protocol mismatch: local ${PROTOCOL_MAGIC and 255}, peer ${received and 255}. Install the same build on both devices.")
        }
        throw ProtocolException("Unexpected bridge stream (header $actual). Stop the connection on both devices and reconnect.")
    }

    fun hello(socket:Socket,self:String):String {
        socket.soTimeout=15000
        val magic=PROTOCOL_MAGIC
        val header=java.nio.ByteBuffer.allocate(36).putInt(magic).put(BridgePairing.parse(self)).array()
        socket.getOutputStream().apply {write(header);flush()}
        val input=DataInputStream(socket.getInputStream())
        checkHelloMagic(input.readInt())
        val peer=BridgePairing.format(ByteArray(32).also(input::readFully))
        require(peer!=self)
        return peer
    }

    fun code(self:String,peer:String):String {
        val pair=listOf(self,peer).sorted().joinToString("")
        return BridgePairing.format(digest(pair.toByteArray())).take(20).chunked(4).joinToString(" ")
    }

    fun agreeMode(raw:Socket,local:Boolean) {
        raw.soTimeout=120000
        val mode=if(local)2 else 1
        raw.getOutputStream().apply{write(mode);flush()}
        if(raw.getInputStream().read()!=mode)
            throw ProtocolException("Bridge security modes differ. Choose the same mode on both devices.")
    }

    fun secure(raw:Socket,client:Boolean,tls:SSLContext,pin:ByteArray,tls12:Boolean=false):SSLSocket {
        raw.soTimeout=120000
        // Wait for both screens to confirm before initiating the TLS handshake.
        raw.getOutputStream().apply{write(1);flush()}
        if(raw.getInputStream().read()!=1)throw IOException("Peer disconnected before TLS approval acknowledgement")
        val socket=tls.socketFactory.createSocket(raw,raw.inetAddress.hostAddress,raw.port,true) as SSLSocket
        socket.useClientMode=client
        if(!client)socket.needClientAuth=true
        socket.soTimeout=30000
        socket.enabledProtocols=socket.supportedProtocols.filter{it=="TLSv1.2" || (!tls12 && it=="TLSv1.3")}.toTypedArray()
        try {socket.startHandshake()} catch(e:IOException) {
            val reason=generateSequence<Throwable>(e){it.cause}.take(5).joinToString(" / "){it.javaClass.simpleName+": "+(it.message ?: "")}
            runCatching{socket.close()}
            throw IOException("TLS ${if(client) "client" else "server"} ${socket.enabledProtocols.joinToString("+")}: $reason",e)
        }
        if(!MessageDigest.isEqual(pin,digest(socket.session.peerCertificates.first().encoded)))
            throw javax.net.ssl.SSLPeerUnverifiedException("Peer certificate changed")
        socket.soTimeout=120000
        return socket
    }

    /** Android SSLSocket requires a TCP descriptor. Carry the same TLS byte stream over
     * USB and secure RFCOMM via an ephemeral, process-local loopback pair. */
    fun adapt(input:InputStream,output:OutputStream,device:Closeable,onFailure:(String)->Unit={}):Socket {
        val address=InetAddress.getLoopbackAddress()
        val local=Socket()
        val pipe=ServerSocket(0,1,address).use { server ->
            local.connect(InetSocketAddress(address,server.localPort),3000)
            server.accept().also {
                if(it.port!=local.localPort) {
                    it.close();local.close();error("Unexpected local connection")
                }
            }
        }
        local.tcpNoDelay=true
        pipe.tcpNoDelay=true
        val closed=AtomicBoolean()
        fun pump(source:InputStream,sink:OutputStream) {
            thread(isDaemon=true,name="Studio stream") {
                try {
                    val buffer=ByteArray(16384)
                    var emptyReads=0
                    while(!closed.get()) {
                        val n=source.read(buffer)
                        if(n<0)break
                        if(n==0) {
                            if(++emptyReads>=100)throw IOException("Transport made no read progress")
                            Thread.sleep(10)
                            continue
                        }
                        emptyReads=0
                        sink.write(buffer,0,n)
                        sink.flush()
                    }
                }
                catch(e:Exception) { if(!closed.get())onFailure(e.message ?: e.javaClass.simpleName) }
                finally {
                    if(closed.compareAndSet(false,true)) {
                        runCatching{pipe.close()}
                        runCatching{device.close()}
                    }
                }
            }
        }
        pump(input,pipe.getOutputStream())
        pump(pipe.getInputStream(),output)
        return local
    }
}

/** One outstanding call per direction. A separate reader allows a device that's
 * downloading a reference to continue answering the other device's polls. */
internal class Duplex(private val socket:Socket,private val auth:LocalFrameAuth?=null,private val respond:(ByteArray)->ByteArray):Closeable {
    private val input=DataInputStream(socket.getInputStream().buffered())
    private val output=DataOutputStream(socket.getOutputStream().buffered())
    private val replies=ArrayBlockingQueue<ByteArray>(1)
    private val requests=ArrayBlockingQueue<ByteArray>(1)
    // Preserve one in-flight call per direction while allowing queued status,
    // cancellation and native read/write callers to take turns.
    private val callLock=ReentrantLock(true)
    private val busy=AtomicBoolean()
    private val closed=AtomicBoolean()
    private val error=byteArrayOf()
    val live get()=!closed.get()
    // Reuse one bounded responder per link instead of creating a Java thread
    // for every RPC fragment. The separate reader still receives replies while
    // a response handler is working.
    private val responder=thread(isDaemon=true,name="Studio response") {
        try {
            while(live) {
                val bytes=requests.take()
                val result=try { respond(bytes) } catch(_:Exception) { error }
                busy.set(false)
                send(1,result)
            }
        } catch(_:Exception) {
        } finally { close() }
    }
    private val reader=thread(isDaemon=true,name="Studio receive") {
        try {
            while(live) {
                val kind=input.readUnsignedByte()
                val n=input.readInt()
                require(n in 0..MAX)
                val bytes=ByteArray(n).also(input::readFully)
                auth?.verify(kind,bytes,ByteArray(32).also(input::readFully))
                when(kind) {
                    0 -> {
                        check(busy.compareAndSet(false,true))
                        check(requests.offer(bytes))
                    }
                    1 -> check(replies.offer(bytes))
                    else -> error("Unknown frame")
                }
            }
        } catch(_:Exception) { /* The connection manager reopens the stream. */ }
        finally { close() }
    }
    private fun send(kind:Int,bytes:ByteArray)=synchronized(output) {
        require(bytes.size<=MAX && live)
        output.writeByte(kind)
        output.writeInt(bytes.size)
        output.write(bytes)
        auth?.let{output.write(it.tag(kind,bytes))}
        output.flush()
    }
    fun call(bytes:ByteArray):ByteArray=callLock.withLock {
        check(live)
        val reply=try {
            send(0,bytes)
            replies.poll(90,TimeUnit.SECONDS) ?: throw SocketTimeoutException()
        } catch(e:Exception) { close();throw e }
        if(reply===error)throw EOFException("Disconnected")
        check(reply.isNotEmpty()){"Peer rejected request"}
        reply
    }
    override fun close() {
        if(closed.compareAndSet(false,true)) {
            replies.offer(error)
            requests.clear()
            runCatching{socket.close()}
            if(Thread.currentThread()!==responder)responder.interrupt()
        }
    }
    private companion object { const val MAX=8*1024*1024 }
}
