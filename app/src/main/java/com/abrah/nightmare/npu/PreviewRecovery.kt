package com.abrah.nightmare.npu

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import com.abrah.nightmare.PowerMonitor
import java.io.*
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Recover only cumulative, job-keyed, constant-rate previews. No seeking by approximate time. */
internal object PreviewRecovery {
    private suspend fun decode(source:File, staged:File, count:Int, w:Int, h:Int, fps:Int, guard:suspend ()->Unit) {
        val extractor=MediaExtractor()
        try {
            extractor.setDataSource(source.path)
            val tracks=(0 until extractor.trackCount).filter {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/")==true
            }
            val index=tracks.single()
            val format=extractor.getTrackFormat(index)
            check(format.getInteger(MediaFormat.KEY_WIDTH)==w && format.getInteger(MediaFormat.KEY_HEIGHT)==h){"preview dimensions differ"}
            extractor.selectTrack(index)
            val times=LongArray(count)
            for(i in times.indices){
                check(extractor.sampleTime>=0){"missing sample $i"}
                times[i]=extractor.sampleTime
                extractor.advance()
            }
            check(extractor.sampleTime<0){"extra preview samples"}
            RenderCheckpoint.verifyTimes(times,count,fps)
        } finally { extractor.release() }
        val r=MediaMetadataRetriever()
        try {
            r.setDataSource(source.path)
            check(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toIntOrNull()==count){"decoder frame count mismatch"}
            val params=MediaMetadataRetriever.BitmapParams().apply { preferredConfig=Bitmap.Config.ARGB_8888 }
            val pixels=IntArray(w*h)
            val rgb=ByteArray(w*h*3)
            staged.outputStream().buffered().use { out ->
                out.write(ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
                    .putInt(0x31564d4e).putInt(w).putInt(h).putInt(count).putInt(fps).array())
                var start=0
                while(start<count){
                    guard()
                    val size=minOf(8,count-start)
                    val batch=r.getFramesAtIndex(start,size,params)
                    try {
                        check(batch.size==size){"short decode at frame $start"}
                        for(frame in batch){
                            check(frame.width==w && frame.height==h){"decoded size changed"}
                            frame.getPixels(pixels,0,w,0,0,w,h)
                            var j=0
                            for(p in pixels){
                                rgb[j++]=(p ushr 16).toByte()
                                rgb[j++]=(p ushr 8).toByte()
                                rgb[j++]=p.toByte()
                            }
                            out.write(rgb)
                        }
                    } finally { batch.forEach { it.recycle() } }
                    start+=size
                }
            }
        } finally { r.release() }
    }

    suspend fun recover(ctx:Context, key:String, marker:File, raw:File, parts:Int, frames:Int, seed:Long,
                w:Int,h:Int,fps:Int,external:Boolean,guard:suspend ()->Unit):String? {
        val done=RenderCheckpoint.missingProgress(marker,raw,parts,frames,seed)
        if(done==0)return null
        if(RenderCheckpoint.recoverBackup(marker,raw,done,frames,w,h,fps))return "Found matching raw RGB backup for $done shots."
        val dir=checkNotNull(raw.parentFile)
        val prefs=PowerMonitor.settings(ctx)
        val token="$key/$done/$seed"
        val roots=listOf(ctx.cacheDir,File(ctx.cacheDir,"video"),dir,ctx.filesDir)
        val previews=(done downTo 1).flatMap { shot ->
            roots.map { File(it,"parts_${key}_${shot-1}.mp4") }.filter { it.isFile }.map { shot to it }
        }
        val backups=dir.listFiles()?.filter { it.isDirectory && it.name.startsWith("preview-source-") }.orEmpty()
        val candidates=(previews+backups.flatMap { folder ->
            (done downTo 1).map { it to File(folder,"parts_${key}_${it-1}.mp4") }.filter { it.second.isFile }
        }).sortedByDescending { it.first }
        var reason="no matching cumulative preview in private storage"
        if(external && !File(dir,"wan_$key.audio").exists() && !File(dir,"wan_$key.audio.fmt").exists()){
            for((shot,source) in candidates){
                val count=1+(frames-1)*shot
                val need=20L+3L*w*h*count+source.length()+67108864L
                if(dir.usableSpace<need)throw IOException("Recovery needs $need bytes. Keep app data and cache.")
                val staged=File.createTempFile("decode-", ".tmp",dir)
                try{
                    try { decode(source,staged,count,w,h,fps,guard) }
                    catch(e:java.util.concurrent.CancellationException){throw e}
                    catch(e:Exception){
                        reason="preview $shot failed: ${e.message}"
                        android.util.Log.w("PreviewRecovery",reason,e)
                        continue
                    }
                    guard()
                    RenderCheckpoint.installPreview(marker,raw,staged,source,shot,frames,seed,w,h,fps,parts)
                    prefs.edit().remove("missingJob").remove("rebuildJob").apply()
                    return "Recovered shots 1–$shot from compressed MP4. Pixels may differ. Original soundtrack retained."
                } finally { staged.delete() }
            }
        }else reason="audio boundary requires the original RGB"
        val originals=dir.listFiles()?:throw IOException("Cannot inspect $dir")
        if(originals.any { it.name.startsWith(raw.name+".original-") || it.name.startsWith("prefix-") })
            throw IOException("RGB missing but possible raw backup retained for $key. $reason")
        if(prefs.getString("rebuildJob",null)==token && prefs.getString("missingJob",null)==token){
            check(prefs.edit().remove("rebuildJob").remove("missingJob").commit())
            RenderCheckpoint.archive(dir)
            check(dir.mkdirs()){"Cannot recreate checkpoint directory"}
            return "Archived unavailable checkpoint for $done shots. Regenerating from shot 1 with seed $seed."
        }
        prefs.edit().putString("missingJob",token).remove("rebuildJob").commit()
        throw IOException("Missing RGB for $done shots ($key), $reason. Files preserved. Settings → Battery protection → Rebuild missing video enables a new run from shot 1.")
    }
}
