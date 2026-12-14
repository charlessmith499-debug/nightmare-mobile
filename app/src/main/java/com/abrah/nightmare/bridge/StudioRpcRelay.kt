package com.abrah.nightmare.bridge

import android.net.LocalServerSocket
import android.net.LocalSocket
import android.os.Process
import java.io.Closeable
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** One phone-native RPC client, routed through the authenticated Studio link.
 * No TCP listener or Internet endpoint. Android abstract sockets are not
 * filesystem-private, so reject any connecting UID other than our own. */
internal class StudioRpcRelay(private val client:StudioRpcClient,
                              private val cancelled:()->Boolean):Closeable {
    private val name="studio-rpc-"+UUID.randomUUID().toString()
    private val listener=LocalServerSocket(name)
    val endpoint="unix:@"+name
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
                listener.close()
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
                    } catch(_:Exception) {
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
                } finally {
                    close()
                    downstream.join(1000)
                }
                break
            }
        } catch(_:Exception) {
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
        runCatching{listener.close()}
        runCatching{native?.close()}
        runCatching{client.close()}
    }
}
