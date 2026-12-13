package com.abrah.nightmare.bridge

import android.content.Context
import java.io.Closeable
import java.io.File
import java.io.IOException
import javax.net.ssl.SSLSocket
import org.json.JSONObject

/** Transport roles never determine ownership of the workspace or the executing device. */
internal class StudioLink(context:Context,self:String,val peer:String):Closeable {
    val actor=if(self<peer)0 else 1
    val root=File(context.noBackupFilesDir,"studio/$self/$peer").apply{mkdirs()}
    val media=StudioMedia(context,root)
    private val journal=if(actor==0) StudioJournal(File(root,"journal.json")) else null
    @Volatile private var channel:Duplex?=null
    @Volatile var bytesPerSecond=0L
        private set
    val live get()=channel?.live==true
    fun attach(socket:SSLSocket) {
        channel?.close()
        channel=Duplex(socket) { data ->
            val request=JSONObject(data.decodeToString())
            if(request.getString("op")=="chunk")
                media.chunk(request.getString("hash"),request.getLong("offset"))
            else requireNotNull(journal).exchange(1,request).toString().toByteArray()
        }
    }
    private fun remote(msg:JSONObject):ByteArray {
        val pipe=channel?.takeIf{it.live} ?: throw IOException("Peer disconnected")
        return pipe.call(msg.toString().toByteArray())
    }
    fun exchange(msg:JSONObject)=journal?.exchange(0,msg) ?: JSONObject(remote(msg).decodeToString())
    fun fetch(hash:String,offset:Long):ByteArray {
        val start=System.nanoTime()
        val bytes=remote(JSONObject().put("op","chunk").put("hash",hash).put("offset",offset))
        bytesPerSecond=bytes.size*1000000000L/(System.nanoTime()-start).coerceAtLeast(1)
        return bytes
    }
    override fun close() { channel?.close() }
}
