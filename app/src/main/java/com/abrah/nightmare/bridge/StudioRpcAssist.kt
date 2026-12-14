package com.abrah.nightmare.bridge

import android.app.ActivityManager
import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.PowerManager
import android.system.Os
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.json.JSONObject

/** Experimental worker lifecycle. Launch only a verified APK-provided native
 * binary. Never execute a peer-supplied program, path, or device selector. */
internal class StudioRpcAssist(private val context:Context,private val authorizedJob:()->String,
                               private val canStart:()->Boolean):Closeable {
    private class Session(val id:UUID,val job:String,val dir:File,val process:Process) {
        @Volatile var socket:LocalSocket?=null
        @Volatile var ended=false
        @Volatile var closed=false
        val replies=ArrayBlockingQueue<ByteArray>(2)
        val poll=StudioRpcPoll()
        private var samples=0L
        private var minimum=Long.MAX_VALUE
        private var maximum=0L
        private var first=0L
        @Volatile var budgetBytes=0L
        @Synchronized fun observe(bytes:Long) {
            if(bytes<0)return
            if(samples==0L)first=bytes
            minimum=minOf(minimum,bytes)
            maximum=maxOf(maximum,bytes)
            samples++
        }
        @Synchronized fun memorySummary():String {
            if(samples==0L)return ""
            val mib=1024L*1024
            return "Peer available RAM: start ${first/mib}, min ${minimum/mib}, max ${maximum/mib} MiB; ${samples} samples; buffer cap ${budgetBytes/mib} MiB"
        }
    }
    @Volatile private var current:Session?=null
    val active get()=current!=null
    private data class Installed(val binary:File,val contract:String)
    private fun installed():Installed {
        val words=context.assets.open("h3-rpc-runtime/manifest.txt").bufferedReader().use{it.readText()}
            .trim().split(Regex("\\s+"))
        require(words.size==3 && words[0]=="v1" && words.drop(1).all{it.matches(Regex("[0-9a-f]{64}"))})
        val binary=File(context.applicationInfo.nativeLibraryDir,"libstudio_h3_rpc.so")
        require(binary.isFile && binary.canExecute() && fingerprint(binary.inputStream()).first==words[2])
        return Installed(binary,words[1])
    }
    private fun resources(start:Boolean):Boolean {
        val info=ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
        return !info.lowMemory && (if(start) StudioRpcBudget.canProbe(info.availMem)
            else info.availMem>StudioRpcBudget.SYSTEM_RESERVE)
    }
    private fun cool()=context.getSystemService(PowerManager::class.java).currentThermalStatus<3
    @Synchronized fun start(msg:JSONObject,heat:StudioHeat):JSONObject {
        val id=UUID.fromString(msg.getString("id"))
        val job=msg.getString("job")
        require(job.isNotEmpty() && job==authorizedJob() && current==null && canStart() && resources(true) && cool())
        val runtime=installed()
        require(runtime.contract==msg.getString("contract"))
        // Keep the filesystem socket below sockaddr_un's path length.
        val dir=File.createTempFile("rpc-","",context.cacheDir)
        require(dir.delete() && dir.mkdir())
        var session:Session?=null
        try {
            Os.chmod(dir.absolutePath,448) // 0700
            val socketPath=File(dir,"rpc.sock").absolutePath
            require(socketPath.toByteArray().size<100)
            val process=ProcessBuilder(runtime.binary.absolutePath,socketPath,"CPU")
                .redirectErrorStream(true).redirectOutput(File(dir,"worker.log")).start()
            val s=Session(id,job,dir,process)
            session=s
            current=s
            val deadline=System.nanoTime()+10_000_000_000L
            while(s.socket==null) {
                check(process.isAlive && job==authorizedJob() && System.nanoTime()<deadline)
                val socket=LocalSocket()
                try {
                    socket.connect(LocalSocketAddress(socketPath,LocalSocketAddress.Namespace.FILESYSTEM))
                    s.socket=socket
                } catch(e:IOException) {
                    socket.close()
                    Thread.sleep(50)
                }
            }
            thread(isDaemon=true,name="Studio RPC native replies") {
                try {
                    val input=requireNotNull(s.socket).inputStream
                    while(!s.closed) {
                        val bytes=ByteArray(256*1024+1)
                        val count=input.read(bytes,1,bytes.size-1)
                        if(count<0)break
                        if(count==0)continue
                        bytes[0]=StudioRpcWire.DATA.toByte()
                        val packet=if(count+1==bytes.size)bytes else bytes.copyOf(count+1)
                        while(!s.closed && !s.replies.offer(packet,200,TimeUnit.MILLISECONDS)) {}
                    }
                } catch(_:Exception) {
                } finally {s.ended=true}
            }
            thread(isDaemon=true,name="Studio RPC resource guard") {
                try {
                    val until=System.nanoTime()+30L*60*1_000_000_000L
                    while(!s.closed && !s.ended && job==authorizedJob() && resources(false) && cool() &&
                        process.isAlive && File(dir,"worker.log").length()<4L*1024*1024 && System.nanoTime()<until) {
                        Thread.sleep(250)
                    }
                } finally {
                    synchronized(this@StudioRpcAssist) {if(current===s)terminate(s)}
                }
            }
            return JSONObject().put("ready",true).put("id",id.toString())
        } catch(e:Exception) {
            android.util.Log.w("StudioRPC", "Tablet worker startup failed", e)
            session?.let(::terminate) ?: dir.deleteRecursively()
            throw e
        }
    }
    fun frame(data:ByteArray):ByteArray {
        val f=StudioRpcWire.parse(data)
        val s=current ?: throw IOException("RPC session unavailable")
        require(!s.closed && s.id==f.id && s.job==authorizedJob())
        return if(f.op==StudioRpcWire.WRITE) {
            require(!s.ended)
            requireNotNull(s.socket).outputStream.apply{
                write(data,StudioRpcWire.HEADER,f.bytes);flush()
                s.poll.activity()
            }
            byteArrayOf(StudioRpcWire.WAIT.toByte())
        } else {
            s.replies.poll(s.poll.timeoutMs(),TimeUnit.MILLISECONDS)?.also { s.poll.activity() }
                ?: byteArrayOf((if(s.ended || s.closed)StudioRpcWire.EOF else StudioRpcWire.WAIT).toByte())
        }
    }
    private var lastTimes:Triple<UUID,String,String>?=null
    private var lastMemory:Triple<UUID,String,String>?=null
    @Synchronized fun stop(msg:JSONObject):JSONObject {
        val id=UUID.fromString(msg.getString("id"))
        current?.let {
            require(it.id==id && it.job==msg.getString("job"))
            terminate(it)
            check(current !== it) { "Tablet RPC worker is still terminating" }
        }
        val times=lastTimes?.takeIf{it.first==id && it.second==msg.getString("job")}?.third
        val memory=lastMemory?.takeIf{it.first==id && it.second==msg.getString("job")}?.third
        return JSONObject().put("stopped",true).put("times",times).put("memory",memory)
    }
    private fun terminate(s:Session) {
        s.closed=true
        runCatching{s.socket?.close()}
        s.process.destroy()
        if(!s.process.waitFor(1,TimeUnit.SECONDS)){
            s.process.destroyForcibly()
            s.process.waitFor(2,TimeUnit.SECONDS)
        }
        if(!s.process.isAlive) {
            val file=File(s.dir,"cooling.times")
            lastTimes=runCatching {
                if(file.length() in 5..80)Triple(s.id,s.job,file.readText()) else null
            }.getOrNull()
            runCatching {
                val info=ActivityManager.MemoryInfo()
                context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
                s.observe(info.availMem)
            }
            val rejected=runCatching {
                val log=File(s.dir,"worker.log")
                java.io.RandomAccessFile(log,"r").use { reader ->
                    val length=minOf(reader.length(),8192L).toInt()
                    val bytes=ByteArray(length)
                    reader.seek(reader.length()-length)
                    reader.readFully(bytes)
                    bytes.decodeToString().lineSequence().filter{
                        it.startsWith("Studio RPC allocation refused:") ||
                            it.startsWith("Studio RPC buffer ceiling reached:")
                    }.lastOrNull()?.take(200)
                }
            }.getOrNull()
            val summary=listOfNotNull(s.memorySummary().takeIf{it.isNotEmpty()},rejected).joinToString(". ")
            lastMemory=Triple(s.id,s.job,summary)
            s.dir.deleteRecursively()
            if(current===s)current=null
        }
    }
    @Synchronized override fun close() {current?.let(::terminate)}
}
