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
    private val encoder=StudioEncodeAssist(context,root,media,::fetch){if(live)assistJob else ""}
    private val vae=StudioVaeAssist(context,root,media,::fetch,{if(live)assistJob else ""}){!encoder.active && live}
    val assistStatus get()=if(vae.status.isNotEmpty())vae.status else encoder.status
    fun vaeCapability():JSONObject? { encoder.reap();vae.reap();return vae.capability() }
    private val journal=if(actor==0) StudioJournal(File(root,"journal.json")) else null
    @Volatile private var channel:Duplex?=null
    @Volatile var bytesPerSecond=0L
        private set
    @Volatile var lastVaeMeasurement:StudioVaePolicy.Sample?=null
        private set
    @Volatile var lastVaeReport=""
        private set
    val live get()=channel?.live==true
    fun attach(socket:SSLSocket) {
        // A new transport must obtain a fresh job authorization from the journal.
        // Never allow a disconnected worker to keep the preceding connection's lease.
        assistJob=""
        vae.cancel()
        encoder.cancel()
        bytesPerSecond=0L
        channel?.close()
        channel=Duplex(socket) { data ->
            val request=JSONObject(data.decodeToString())
            when(request.getString("op")) {
                "chunk" -> media.chunk(request.getString("hash"),request.getLong("offset"))
                "assist_references" -> StudioAssist.references(context, request, assistJob)
                "assist_encode_start", "assist_encode_status", "assist_encode_cancel", "assist_encode_ack" -> {
                    encoder.reap()
                    check(request.getString("op")!="assist_encode_start" || !vae.active)
                    encoder.request(request).toString().toByteArray()
                }
                "assist_vae_start","assist_vae_status","assist_vae_cancel","assist_vae_ack" -> {
                    vae.reap()
                    vae.request(request).toString().toByteArray()
                }
                else -> requireNotNull(journal).exchange(1,request).toString().toByteArray()
            }
        }
    }
    private fun remote(msg:JSONObject):ByteArray {
        val pipe=channel?.takeIf{it.live} ?: throw IOException("Peer disconnected")
        return pipe.call(msg.toString().toByteArray())
    }
    fun referenceImages(job:String,width:Int,height:Int,images:Map<String,ByteArray>):ByteArray =
        remote(StudioAssist.request(job,width,height,images))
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
        val connection=channel?.takeIf{it.live} ?: return false
        val ref=media.transient(raw)
        val temp=File(out.parentFile,out.name+".remote-$id")
        fun stopped()=cancelled() || channel!==connection || !connection.live
        fun call(op:String):JSONObject=JSONObject(connection.call(JSONObject().put("op",op)
            .put("job",job).put("id",id).put("raw",ref).toString().toByteArray()).decodeToString())
        var complete=false
        try {
            val deadline=System.nanoTime()+180_000_000_000L
            var response=call("assist_encode_start")
            while(response.optString("phase") !in setOf("Completed","Failed","Cancelled")) {
                check(!stopped() && System.nanoTime()<deadline)
                Thread.sleep(400)
                response=call("assist_encode_status")
            }
            if(response.optString("phase")!="Completed" || stopped())return false
            val result=response.getString("result")
            val fields=result.split(':')
            require(fields.size==3 && fields[0]=="studio" && fields[2].toLong() in 1..StudioEncodeAssist.MAX_RAW)
            BridgePairing.parse(fields[1])
            receiveVerified(temp,fields[1],fields[2].toLong(),::stopped){offset->
                check(!stopped() && System.nanoTime()<deadline)
                connection.call(JSONObject().put("op","chunk").put("hash",fields[1]).put("offset",offset).toString().toByteArray())
            }
            check(StudioEncodeAssist.verify(temp,shape) && !stopped())
            check(temp.renameTo(out))
            complete=true
            return true
        } finally {
            if(channel===connection && connection.live)runCatching{call(if(complete)"assist_encode_ack" else "assist_encode_cancel")}
            temp.delete()
            File(temp.path+".part").delete()
            media.releaseTransient(ref,raw)
        }
    }
    /** Returns false on peer failure, leaving the original latent untouched.
     * Only the native sampling integration may invoke this after capability matching. */
    fun decodeRemote(job:String,latent:File,out:File,shape:H3VideoLatent.Shape,
                     contract:H3VideoLatent.Contract,cancelled:()->Boolean):Boolean {
        require(!out.exists() && !cancelled())
        lastVaeMeasurement=null
        lastVaeReport="Remote VAE requested"
        val id=java.util.UUID.randomUUID().toString()
        val connection=channel?.takeIf{it.live} ?: return false
        val ref=media.transient(latent)
        val temp=File(out.parentFile,out.name+".remote-$id")
        fun stopped()=cancelled() || channel!==connection || !connection.live
        fun call(op:String)=JSONObject(connection.call(JSONObject().put("op",op).put("job",job)
            .put("id",id).put("latent",ref).put("contract",StudioVaeAssist.contractJson(contract))
            .put("shape",StudioVaeAssist.shapeJson(shape)).toString().toByteArray()).decodeToString())
        var complete=false
        try {
            H3VideoLatent.verify(latent,shape,ref.split(':')[1],contract,contract,::stopped)
            val deadline=System.nanoTime()+16L*60*1_000_000_000
            var response=call("assist_vae_start")
            while(response.optString("phase") !in setOf("Completed","Failed","Cancelled")) {
                check(!stopped() && System.nanoTime()<deadline)
                Thread.sleep(750)
                response=call("assist_vae_status")
            }
            if(response.optString("phase")!="Completed" || stopped()) {
                lastVaeReport=if(stopped())"Remote VAE interrupted" else if(response.optString("phase")=="Cancelled")"Remote VAE cancelled" else "Remote VAE failed on tablet; see decoder profile"
                return false
            }
            val fields=response.getString("result").split(':')
            val size=20L+shape.width.toLong()*shape.height*3*shape.frames
            require(fields.size==3 && fields[0]=="studio" && fields[2].toLong()==size &&
                size<=StudioVaeRuntime.MAX_RAW)
            BridgePairing.parse(fields[1])
            // Receive directly beside the final native rendezvous file.
            // Hash and shape verification precede publication; no cross-directory
            // copy or second full-size temporary file is required.
            val downloadStart=System.nanoTime()
            receiveVerified(temp,fields[1],size,::stopped){offset->
                check(!stopped() && System.nanoTime()<deadline)
                val start=System.nanoTime()
                val bytes=connection.call(JSONObject().put("op","chunk").put("hash",fields[1])
                    .put("offset",offset).toString().toByteArray())
                bytesPerSecond=bytes.size*1000000000L/(System.nanoTime()-start).coerceAtLeast(1)
                bytes
            }
            val downloadMs=((System.nanoTime()-downloadStart)/1_000_000).coerceAtLeast(1)
            check(StudioEncodeAssist.inspect(temp)==StudioEncodeAssist.Shape(shape.width,shape.height,shape.frames,shape.fps))
            check(!stopped() && !out.exists() && temp.renameTo(out))
            val uploadMs=response.optLong("receiveMs")
            val decodeMs=response.optLong("decodeMs")
            val ram=response.optLong("minimumRam")
            val heat=response.optInt("peakThermal",-1)
            if(uploadMs in 1..3_600_000 && decodeMs in 1..3_600_000 && ram in 1..1_048_576 && heat in 0..6) {
                val rate=(shape.bytes+size)*1000/(uploadMs+downloadMs)
                lastVaeMeasurement=StudioVaePolicy.Sample(decodeMs,ram,heat,rate=rate)
            }
            lastVaeReport="Remote VAE completed: upload ${uploadMs}ms, decode ${decodeMs}ms, download ${downloadMs}ms; minimum free ${ram}MiB, thermal $heat"
            complete=true
            return true
        } finally {
            if(!complete && lastVaeReport=="Remote VAE requested")lastVaeReport="Remote VAE transfer or verification failed; local fallback"
            if(channel===connection && connection.live)runCatching{call(if(complete)"assist_vae_ack" else "assist_vae_cancel")}
            temp.delete()
            File(temp.path+".part").delete()
            media.releaseTransient(ref,latent)
        }
    }
    override fun close() { encoder.cancel();vae.cancel();channel?.close() }
}
