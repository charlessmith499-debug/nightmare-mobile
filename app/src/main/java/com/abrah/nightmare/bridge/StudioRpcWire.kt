package com.abrah.nightmare.bridge

import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.util.UUID

/** Raw binary RPC fragments carried by the already-authenticated Duplex.
 * A zero prefix cannot collide with the existing JSON commands. */
internal object StudioRpcWire {
    const val LIMIT=4*1024*1024
    const val HEADER=18
    const val WRITE=1
    const val READ=2
    const val WAIT=1
    const val DATA=2
    const val EOF=3
    data class Frame(val op:Int,val id:UUID,val bytes:Int)
    /** A late reply from an old worker must never authorize a new RPC session. */
    fun requireReady(reply:org.json.JSONObject, expected:UUID):org.json.JSONObject {
        check(reply.optBoolean("ready") && reply.optString("id")==expected.toString()) {
            "Tablet RPC worker did not acknowledge this session"
        }
        return reply
    }
    fun isFrame(data:ByteArray)=data.isNotEmpty() && data[0]==0.toByte()
    fun parse(data:ByteArray):Frame {
        require(isFrame(data) && data.size in HEADER..HEADER+LIMIT)
        val b=ByteBuffer.wrap(data)
        b.get()
        val op=b.get().toInt()
        val id=UUID(b.long,b.long)
        val size=data.size-HEADER
        require((op==WRITE && size>0) || (op==READ && size==0))
        return Frame(op,id,size)
    }
    fun request(op:Int,id:UUID,data:ByteArray=byteArrayOf(),offset:Int=0,count:Int=data.size):ByteArray {
        require(offset>=0 && count>=0 && offset<=data.size && count<=data.size-offset && count<=LIMIT)
        require((op==WRITE && count>0) || (op==READ && count==0))
        return ByteBuffer.allocate(HEADER+count).put(0.toByte()).put(op.toByte())
            .putLong(id.mostSignificantBits).putLong(id.leastSignificantBits)
            .put(data,offset,count).array()
    }
}

/** No network listener is created by this class. A future native connector
 * drives this stream, which is fenced to one authenticated bridge session. */
internal class StudioRpcClient(private val id:UUID,private val call:(ByteArray)->ByteArray,
                               private val stop:()->Unit):Closeable {
    @Volatile var workerTimes:StudioWorkerTimes?=null
    @Volatile var workerMemory=""
    private val closed=java.util.concurrent.atomic.AtomicBoolean()
    fun write(data:ByteArray,offset:Int,count:Int) {
        check(!closed.get())
        require(count>0)
        val result=call(StudioRpcWire.request(StudioRpcWire.WRITE,id,data,offset,count))
        if(!result.contentEquals(byteArrayOf(StudioRpcWire.WAIT.toByte())))throw IOException("RPC write rejected")
    }
    /** null = end of stream, empty = waiting, otherwise native response bytes. */
    fun read():ByteArray? {
        check(!closed.get())
        val result=call(StudioRpcWire.request(StudioRpcWire.READ,id))
        require(result.size in 1..StudioRpcWire.LIMIT+1)
        return when(result[0].toInt()) {
            StudioRpcWire.WAIT -> {require(result.size==1);byteArrayOf()}
            StudioRpcWire.EOF -> {require(result.size==1);null}
            StudioRpcWire.DATA -> {require(result.size>1);result.copyOfRange(1,result.size)}
            else -> throw IOException("Invalid RPC reply")
        }
    }
    override fun close() {if(closed.compareAndSet(false,true))stop()}
}

/** Called serially by the link responder. A long poll blocks the next write
 * on this same stream. Yield after each upload, back off during native work. */
internal class StudioRpcPoll {
    private var next=0L
    fun activity() { next=0 }
    fun timeoutMs():Long {
        val delay=next
        next=when(delay) {
            0L -> 5L
            5L -> 25L
            25L -> 100L
            else -> 200L
        }
        return delay
    }
}
