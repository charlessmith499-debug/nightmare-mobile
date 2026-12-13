package com.abrah.nightmare.bridge

import android.content.Context
import java.io.Closeable
import java.io.File
import java.io.IOException
import javax.net.ssl.SSLSocket
import org.json.JSONObject

/** Transport roles never determine ownership of the workspace or the executing device. */
internal class StudioLink(private val context:Context,self:String,val peer:String):Closeable {
    @Volatile var assistJob: String = ""
    val actor=if(self<peer)0 else 1
    val root=File(context.noBackupFilesDir,"studio/$self/$peer").apply{mkdirs()}
    val media=StudioMedia(context,root)
    private val encoder=StudioEncodeAssist(context,root,media,::fetch){assistJob}
    val assistStatus get()=encoder.status
    private val journal=if(actor==0) StudioJournal(File(root,"journal.json")) else null
    @Volatile private var channel:Duplex?=null
    @Volatile var bytesPerSecond=0L
        private set
    val live get()=channel?.live==true
    fun attach(socket:SSLSocket) {
        channel?.close()
        channel=Duplex(socket) { data ->
            val request=JSONObject(data.decodeToString())
            when(request.getString("op")) {
                "chunk" -> media.chunk(request.getString("hash"),request.getLong("offset"))
                "assist_board" -> StudioAssist.board(context, request, assistJob)
                "assist_encode_start", "assist_encode_status", "assist_encode_cancel" -> encoder.request(request).toString().toByteArray()
                else -> requireNotNull(journal).exchange(1,request).toString().toByteArray()
            }
        }
    }
    private fun remote(msg:JSONObject):ByteArray {
        val pipe=channel?.takeIf{it.live} ?: throw IOException("Peer disconnected")
        return pipe.call(msg.toString().toByteArray())
    }
    fun referenceBoard(job:String,width:Int,height:Int,images:Map<String,ByteArray>):ByteArray {
        val bytes=remote(StudioAssist.request(job,width,height,images))
        check(StudioAssist.validBoard(bytes,width,height)) { "Invalid remote H3 reference board" }
        return bytes
    }
    fun exchange(msg:JSONObject)=journal?.exchange(0,msg) ?: JSONObject(remote(msg).decodeToString())
    fun fetch(hash:String,offset:Long):ByteArray {
        val start=System.nanoTime()
        val bytes=remote(JSONObject().put("op","chunk").put("hash",hash).put("offset",offset))
        bytesPerSecond=bytes.size*1000000000L/(System.nanoTime()-start).coerceAtLeast(1)
        return bytes
    }
    fun encodeRemote(job:String,raw:File,out:File,cancelled:()->Boolean):Boolean {
        val shape=StudioEncodeAssist.inspect(raw)
        val id=java.util.UUID.randomUUID().toString()
        val ref=media.transient(raw)
        val temp=File(out.parentFile,out.name+".remote.tmp")
        fun call(op:String):JSONObject=JSONObject(remote(JSONObject().put("op",op)
            .put("job",job).put("id",id).put("raw",ref)).decodeToString())
        var complete=false
        try {
            val deadline=System.nanoTime()+180_000_000_000L
            var response=call("assist_encode_start")
            while(response.optString("phase") !in setOf("Completed","Failed","Cancelled")) {
                check(!cancelled() && System.nanoTime()<deadline)
                Thread.sleep(400)
                response=call("assist_encode_status")
            }
            if(response.optString("phase")!="Completed" || cancelled())return false
            val result=response.getString("result")
            val fields=result.split(':')
            require(fields.size==3 && fields[0]=="studio" && fields[2].toLong() in 1..StudioEncodeAssist.MAX_RAW)
            val dir=File(root,"return-$id").apply{mkdirs()}
            try {
                val received=File(dir,fields[1])
                // receive checks the hash before opening the file.
                BridgePairing.parse(fields[1])
                receive(received,fields[2].toLong()){offset->
                    check(!cancelled() && System.nanoTime()<deadline)
                    fetch(fields[1],offset)
                }
                check(StudioEncodeAssist.verify(received,shape) && !cancelled())
                received.copyTo(temp,true)
                check(temp.renameTo(out))
                complete=true
                return true
            } finally { dir.deleteRecursively() }
        } finally {
            if(!complete)runCatching{call("assist_encode_cancel")}
            temp.delete()
            media.releaseTransient(ref,raw)
        }
    }
    override fun close() { encoder.cancel();channel?.close() }
}
