package com.abrah.nightmare.bridge

import android.content.Context
import android.app.ActivityManager
import android.graphics.Bitmap
import android.os.Build
import android.os.PowerManager
import com.abrah.nightmare.RunLock
import com.abrah.nightmare.npu.VideoWriter
import java.io.File
import java.io.RandomAccessFile

/** Concrete experimental decoder runtime, deliberately not advertised until
 * its ARM64 executable and local model selection/consent have been validated. */
internal class AppWanDecodeRuntime(private val context:Context,
    private val engine:AndroidWanNativeProcess):WanDecodeStage.Runtime {
    override fun contract()=engine.contract()
    override fun checkReady(request:WanDecodeStage.Request) {
        require(request.fingerprint==contract().fingerprint)
        val memory=ActivityManager.MemoryInfo().also{
            (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(it)
        }
        val pm=context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val need=engine.estimatedRequiredMiB(request)
        require(BridgeGenerationAllocation.resourcesReady(memory.availMem/1048576L,need,
            !memory.lowMemory && Build.VERSION.SDK_INT>=29 &&
            pm.currentThermalStatus<PowerManager.THERMAL_STATUS_SEVERE,context.cacheDir.usableSpace/1048576L))
    }
    override fun decode(request:WanDecodeStage.Request,latent:File,progress:(String)->Unit):File {
        val owner="duo-wan-experimental-decode"
        check(RunLock.tryAcquire(owner)){"Local generation busy"}
        try {
            checkReady(request)
            val raw=engine.decodeRaw(request,latent,progress)
            var out:File?=null
            var success=false
            try {
                val file=File(context.cacheDir,"wan-split-"+java.util.UUID.randomUUID()+".mp4")
                out=file
                val w=request.width;val h=request.height
                val rgb=ByteArray(w*h*3);val argb=IntArray(w*h)
                val bmp=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
                try {
                    progress("Encoding decoded frames")
                    RandomAccessFile(raw,"r").use{input->
                        val rendered=VideoWriter.encode(request.frames,w,h,request.fps,file,
                            isCancelled={Thread.currentThread().isInterrupted}){i->
                            input.seek(i.toLong()*rgb.size);input.readFully(rgb)
                            for(k in argb.indices) {
                                val j=k*3
                                argb[k]=0xff000000.toInt() or ((rgb[j].toInt() and 255) shl 16) or
                                    ((rgb[j+1].toInt() and 255) shl 8) or (rgb[j+2].toInt() and 255)
                            }
                            bmp.setPixels(argb,0,w,0,0,w,h);bmp
                        }
                        check(rendered.canonicalFile==file.canonicalFile && file.isFile && file.length()>0)
                    }
                } finally {bmp.recycle()}
                success=true
                return file
            } finally {engine.dispose(raw);if(!success)out?.delete()}
        } finally {RunLock.release(owner)}
    }
}
