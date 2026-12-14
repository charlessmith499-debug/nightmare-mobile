package com.abrah.nightmare.bridge

import android.content.Context
import java.io.File
import java.util.UUID
import kotlin.concurrent.thread
import org.json.JSONObject

/** Only authenticated, current-job requests can enter this worker. The caller
 * retains the latent until the result is verified and acknowledged. */
internal class StudioVaeAssist(
    private val context:Context, private val root:File, private val media:StudioMedia,
    private val fetch:(String,Long)->ByteArray, private val authorizedJob:()->String,
    private val canStart:()->Boolean,
) {
    private val runtime=StudioVaeRuntime(context)
    private class Work(val id:String,val job:String,val dir:File) {
        @Volatile var cancelled=false
        @Volatile var phase="Receiving H3 latent"
        @Volatile var result=""
        @Volatile var millis=0L
        @Volatile var measurement:StudioVaePolicy.Sample?=null
        @Volatile var backend=""
        @Volatile var receiveMs=0L
        @Volatile var thread:Thread?=null
    }
    @Volatile private var work:Work?=null
    val status get()=work?.let{w->
        if(w.phase=="Completed" && w.measurement!=null)"H3 VAE ${w.backend}: ${w.measurement!!.millis/1000}s" else w.phase
    }.orEmpty()
    val active get()=work?.thread?.isAlive==true
    fun capability():JSONObject? {
        if(!runtime.hasHeadroom() || !canStart() || work!=null)return null
        val local=runtime.installed() ?: return null
        return contractJson(local.contract)
    }

    @Synchronized fun request(msg:JSONObject,policy:StudioHeat?):JSONObject {
        val job=msg.getString("job")
        val id=UUID.fromString(msg.getString("id")).toString()
        val op=msg.getString("op")
        if(op=="assist_vae_start") {
            require(job.isNotEmpty() && job==authorizedJob())
            val previous=work
            if(previous?.id==id && previous.job==job)return response(previous)
            require(previous==null && canStart() && runtime.hasHeadroom())
            val installed=requireNotNull(runtime.installed())
            val contract=parseContract(msg.getJSONObject("contract"))
            require(contract==installed.contract){"H3 VAE contract mismatch"}
            val shape=parseShape(msg.getJSONObject("shape"))
            val ref=msg.getString("latent").split(':')
            require(ref.size==3 && ref[0]=="studio" && ref[2].toLong()==shape.bytes)
            BridgePairing.parse(ref[1])
            val rawBytes=20L+shape.width.toLong()*shape.height*3*shape.frames
            require(rawBytes<=StudioVaeRuntime.MAX_RAW && root.usableSpace>shape.bytes+rawBytes+128L*1024*1024)
            val dir=File(root,"vae-$id")
            require(dir.mkdir())
            val heat=requireNotNull(policy)
            val next=Work(id,job,dir)
            work=next
            next.thread=thread(start=false,isDaemon=true,name="Studio H3 VAE worker") {
                val start=System.nanoTime()
                val latent=File(dir,ref[1])
                val raw=File(dir,"frames.nmv")
                fun stopped()=next.cancelled || authorizedJob()!=job
                try {
                    receiveVerified(latent,ref[1],shape.bytes,::stopped,maxChunk=STAGE_CHUNK){offset->
                        check(!stopped())
                        fetch(ref[1],offset)
                    }
                    next.receiveMs=((System.nanoTime()-start)/1_000_000).coerceAtLeast(1)
                    H3VideoLatent.verify(latent,shape,ref[1],installed.contract,contract,::stopped)
                    check(!stopped())
                    next.phase="Decoding H3 video VAE"
                    runtime.decode(installed,latent,raw,shape,::stopped) {
                        val cooling=heat.cooling(context)
                        next.phase=if(cooling)"Cooling before VAE graph" else "Decoding H3 video VAE"
                        cooling
                    }
                    next.measurement=runtime.lastMeasurement
                    next.backend=runtime.lastBackend
                    check(!stopped())
                    next.result=media.transient(raw)
                    next.millis=(System.nanoTime()-start)/1_000_000
                    next.phase="Completed"
                } catch(_:Exception) {
                    next.phase=if(stopped())"Cancelled" else "Failed"
                } finally {
                    latent.delete()
                    if(next.phase!="Completed")raw.delete()
                    synchronized(this@StudioVaeAssist) {
                        if(next.cancelled || authorizedJob()!=job)cleanup(next)
                    }
                }
            }
            next.thread?.start()
            return response(next)
        }
        val current=requireNotNull(work)
        require(current.id==id && current.job==job)
        when(op) {
            "assist_vae_status" -> require(job==authorizedJob())
            "assist_vae_cancel","assist_vae_ack" -> {
                current.cancelled=true
                if(current.thread?.isAlive!=true)cleanup(current)
            }
            else -> error("Unknown VAE operation")
        }
        return response(current)
    }
    @Synchronized fun reap() {
        val w=work ?: return
        if(w.job!=authorizedJob())w.cancelled=true
        if(w.cancelled && w.thread?.isAlive!=true)cleanup(w)
    }
    @Synchronized fun cancel() {
        val w=work ?: return
        w.cancelled=true
        if(w.thread?.isAlive!=true)cleanup(w)
    }
    private fun cleanup(w:Work) {
        if(w.result.isNotEmpty())media.releaseTransient(w.result,File(w.dir,"frames.nmv"))
        w.dir.deleteRecursively()
        if(work===w)work=null
    }
    private fun response(w:Work)=JSONObject().put("phase",w.phase).put("result",w.result).put("millis",w.millis)
        .put("backend",w.backend).put("receiveMs",w.receiveMs).put("decodeMs",w.measurement?.millis ?: 0L)
        .put("minimumRam",w.measurement?.minimumRamMiB ?: 0L).put("peakThermal",w.measurement?.peakThermal ?: 0)
    companion object {
        fun contractJson(c:H3VideoLatent.Contract)=JSONObject().put("engine",c.engineSha256).put("vae",c.vaeSha256)
        fun parseContract(j:JSONObject)=H3VideoLatent.Contract(j.getString("engine"),j.getString("vae"))
        fun shapeJson(s:H3VideoLatent.Shape)=JSONObject().put("width",s.width).put("height",s.height)
            .put("frames",s.frames).put("fps",s.fps)
        fun parseShape(j:JSONObject)=H3VideoLatent.Shape(j.getInt("width"),j.getInt("height"),j.getInt("frames"),j.getInt("fps"))
    }
}
