package com.abrah.nightmare.bridge

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import com.abrah.nightmare.npu.WanVideoNode
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.concurrent.thread
import org.json.JSONObject

/** Bounded, asynchronous MediaCodec stage. No model, NPU or arbitrary paths
 * are accepted. The phone retains its original raw clip until verification. */
internal class StudioEncodeAssist(
    private val context:Context, private val root:File, private val media:StudioMedia,
    private val fetch:(String,Long)->ByteArray, private val authorizedJob:()->String,
) {
    private class Work(val id:String,val job:String,val dir:File) {
        @Volatile var thread:Thread?=null
        @Volatile var cancelled=false
        @Volatile var phase="Receiving frames"
        @Volatile var result=""
        @Volatile var millis=0L
    }
    @Volatile private var work:Work?=null
    val status get()=work?.phase.orEmpty()
    val active get()=work?.thread?.isAlive==true

    @Synchronized fun request(msg:JSONObject,policy:StudioHeat?):JSONObject {
        val job=msg.getString("job")
        require(job.isNotEmpty() && job==authorizedJob())
        val id=UUID.fromString(msg.getString("id")).toString()
        val op=msg.getString("op")
        if(op=="assist_encode_start") {
            val current=work
            if(current?.id==id && current.job==job)return response(current)
            if(current!=null) {
                require(current.thread?.isAlive!=true)
                cleanup(current)
            }
            require(StudioAssist.ready(context))
            val ref=msg.getString("raw").split(':')
            require(ref.size==3 && ref[0]=="studio")
            BridgePairing.parse(ref[1])
            val size=ref[2].toLong()
            require(size in 21..MAX_RAW && root.usableSpace > size*2+64L*1024*1024)
            val dir=File(root,"assist-$id")
            require(dir.mkdir())
            val heat=requireNotNull(policy)
            val next=Work(id,job,dir)
            work=next
            next.thread=thread(start=false,isDaemon=true,name="Studio media worker") {
                val start=android.os.SystemClock.elapsedRealtime()
                val raw=File(dir,ref[1])
                val out=File(dir,"encoded.mp4")
                fun stopped()=next.cancelled || authorizedJob()!=job ||
                    !StudioAssist.ready(context) || heat.cooling(context)
                try {
                    receive(raw,size){offset ->
                        check(!stopped())
                        fetch(ref[1],offset)
                    }
                    val shape=inspect(raw)
                    check(!stopped())
                    next.phase="Encoding video"
                    val frames=WanVideoNode.encodeClip(raw,out,isCancelled=::stopped)
                    frames.first.recycle()
                    frames.second.recycle()
                    check(!stopped() && verify(out,shape))
                    next.result=media.transient(out)
                    next.millis=android.os.SystemClock.elapsedRealtime()-start
                    next.phase="Completed"
                } catch(_:Exception) {
                    next.phase=if(next.cancelled || authorizedJob()!=job)"Cancelled" else "Failed"
                } finally {
                    raw.delete()
                    synchronized(this@StudioEncodeAssist) {
                        if(next.cancelled || authorizedJob()!=job || next.phase!="Completed")cleanup(next)
                    }
                }
            }
            next.thread?.start()
            return response(next)
        }
        val current=requireNotNull(work)
        require(current.id==id && current.job==job)
        if(op in setOf("assist_encode_cancel","assist_encode_ack")) {
            current.cancelled=true
            if(current.thread?.isAlive!=true)cleanup(current)
        } else require(op=="assist_encode_status")
        return response(current)
    }

    @Synchronized fun cancel() {
        val w=work ?: return
        w.cancelled=true
        if(w.thread?.isAlive!=true)cleanup(w)
    }
    @Synchronized fun reap() {
        val w=work ?: return
        if(w.job!=authorizedJob())w.cancelled=true
        if(w.cancelled && w.thread?.isAlive!=true)cleanup(w)
    }
    private fun cleanup(w:Work) {
        if(w.result.isNotEmpty())media.releaseTransient(w.result,File(w.dir,"encoded.mp4"))
        w.dir.deleteRecursively()
        if(work===w)work=null
    }
    private fun response(w:Work)=JSONObject().put("phase",w.phase).put("result",w.result).put("millis",w.millis)

    data class Shape(val width:Int,val height:Int,val frames:Int,val fps:Int)
    companion object {
        const val MAX_RAW=512L*1024*1024
        fun inspect(raw:File):Shape {
            require(raw.length() in 21..MAX_RAW)
            val head=ByteArray(20)
            RandomAccessFile(raw,"r").use{it.readFully(head)}
            require(String(head,0,4,Charsets.US_ASCII)=="NMV1")
            val b=ByteBuffer.wrap(head,4,16).order(ByteOrder.LITTLE_ENDIAN)
            val s=Shape(b.int,b.int,b.int,b.int)
            require(s.width in 2..2048 && s.height in 2..2048 &&
                s.width%2==0 && s.height%2==0 && s.frames in 1..2400 && s.fps in 1..60)
            require(raw.length()==20L+s.width.toLong()*s.height*3*s.frames)
            return s
        }
        fun verify(file:File,s:Shape):Boolean=runCatching {
            val e=MediaExtractor()
            try {
                e.setDataSource(file.path)
                val track=(0 until e.trackCount).single{e.getTrackFormat(it).getString(MediaFormat.KEY_MIME)=="video/avc"}
                val f=e.getTrackFormat(track)
                require(e.trackCount==1 && f.getInteger(MediaFormat.KEY_WIDTH)==s.width &&
                    f.getInteger(MediaFormat.KEY_HEIGHT)==s.height)
                e.selectTrack(track)
                var count=0
                var last=-1L
                while(e.sampleTime>=0) {
                    require(e.sampleTime>last && count<s.frames)
                    last=e.sampleTime
                    count++
                    e.advance()
                }
                count==s.frames && kotlin.math.abs(last-(s.frames-1)*1000000L/s.fps)<=2000
            } finally { e.release() }
        }.getOrDefault(false)
    }
}
