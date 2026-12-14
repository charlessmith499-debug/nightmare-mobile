package com.abrah.nightmare.bridge

import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.system.Os
import java.io.File
import android.os.Process
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Filesystem rendezvous uses the same Unix address convention as the
 * native tablet worker. Owner-only directory, no TCP or abstract namespace. */
internal class StudioRpcListener(cache:File):Closeable {
    private val dir=File.createTempFile("rpc-","",cache)
    private val owner=LocalSocket()
    private val closed=AtomicBoolean()
    val name=File(dir,"rpc.sock").absolutePath
    val server:LocalServerSocket
    init {
        try {
            check(dir.delete() && dir.mkdir())
            Os.chmod(dir.absolutePath,448) // 0700
            require(name.toByteArray().size<100) {"RPC socket path too long"}
            owner.bind(LocalSocketAddress(name,LocalSocketAddress.Namespace.FILESYSTEM))
            server=LocalServerSocket(owner.fileDescriptor)
            check(File(name).exists()) { "RPC filesystem socket was not created" }
        } catch(e:Exception) {
            runCatching{owner.close()}
            dir.deleteRecursively()
            throw e
        }
    }
    override fun close() {
        if(!closed.compareAndSet(false,true))return
        runCatching{server.close()}
        runCatching{owner.close()}
        dir.deleteRecursively()
    }
}

/** One phone-native RPC client, routed through the authenticated Studio link.
 * The local rendezvous is private and still checks the peer UID. */
internal class StudioRpcRelay(cache:File,private val client:StudioRpcClient,
                              private val cancelled:()->Boolean):Closeable {
    private val local=StudioRpcListener(cache)
    private val name=local.name
    private val listener=local.server
    val endpoint="unix:"+name
    val workerTimes get()=client.workerTimes
    val workerMemory get()=client.workerMemory
    private val closed=AtomicBoolean()
    @Volatile private var native:LocalSocket?=null
    private val accepting=thread(isDaemon=true,name="Studio native RPC relay") {
        try {
            while(!closed.get() && !cancelled()) {
                val candidate=listener.accept()
                if(candidate.peerCredentials.uid!=Process.myUid()) {
                    candidate.close()
                    continue
                }
                native=candidate
                // Keep the private rendezvous alive until job teardown. Native
                // discovery and initialization share one retained dispatcher.
                if(closed.get() || cancelled()) {
                    candidate.close()
                    break
                }
                val downstream=thread(isDaemon=true,name="Studio RPC response pump") {
                    try {
                        val output=candidate.outputStream
                        while(!closed.get() && !cancelled()) {
                            val data=client.read() ?: break
                            if(data.isNotEmpty()) {
                                output.write(data)
                                output.flush()
                            }
                        }
                    } catch(e:Exception) {
                        if(!closed.get() && !cancelled()) android.util.Log.w("StudioRPC","Tablet RPC response pump failed",e)
                    } finally {close()}
                }
                try {
                    val input=candidate.inputStream
                    // Reuse a bounded buffer rather than allocating a full tensor.
                    val buffer=ByteArray(256*1024)
                    while(!closed.get() && !cancelled()) {
                        val count=input.read(buffer)
                        if(count<0)break
                        if(count>0)client.write(buffer,0,count)
                    }
                } catch(e:Exception) {
                    if(!closed.get() && !cancelled()) android.util.Log.w("StudioRPC","Native RPC request pump failed",e)
                    throw e
                } finally {
                    close()
                    downstream.join(1000)
                }
                break
            }
        } catch(e:Exception) {
            if(!closed.get())android.util.Log.w("StudioRPC","Native RPC relay failed",e)
        } finally {close()}
    }
    private val guard=thread(isDaemon=true,name="Studio RPC relay guard") {
        try {
            val deadline=System.nanoTime()+30L*60*1_000_000_000L
            while(!closed.get() && !cancelled() && System.nanoTime()<deadline)Thread.sleep(200)
        } finally {close()}
    }
    @Synchronized override fun close() {
        if(!closed.compareAndSet(false,true))return
        android.util.Log.i("StudioRPC","Closing relay $name; native attached=${native!=null}")
        runCatching{local.close()}
        runCatching{native?.close()}
        runCatching{client.close()}
    }
}
