package com.abrah.nightmare.bridge

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.app.ActivityManager
import android.os.Build
import android.os.PowerManager
import com.abrah.nightmare.pose.PoseDetector
import com.abrah.nightmare.pose.WholeBodyPose
import java.io.File
import java.security.MessageDigest

/** Built only with the real Nightmare app. Does not install or upload any model. */
internal class AppPoseFrameAdapter(private val context:Context):BridgePeer.Adapter {
    override val id=BridgePoseFrame.ID
    companion object {
        private fun sha(file:File):String {
            val digest=MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use { input ->
                val buffer=ByteArray(256*1024)
                while(true) {
                    check(!Thread.currentThread().isInterrupted)
                    val n=input.read(buffer)
                    if(n<0)break
                    digest.update(buffer,0,n)
                }
            }
            return BridgePairing.format(digest.digest())
        }
        fun descriptor(context:Context):PipelinePlanner.Adapter? {
            if(!PoseDetector.isInstalled(context) || !WholeBodyPose.isInstalled(context))return null
            val combined=sha(PoseDetector.file(context))+sha(WholeBodyPose.file(context))
            val fingerprint=BridgePairing.format(BridgeWire.digest(combined.toByteArray(Charsets.US_ASCII)))
            return PipelinePlanner.Adapter(BridgePoseFrame.ID,fingerprint,PipelinePlanner.Backend.CPU)
        }
    }
    private var cached:Pair<List<Long>,PipelinePlanner.Adapter>?=null
    @Synchronized fun installedDescriptor():PipelinePlanner.Adapter? {
        if(!PoseDetector.isInstalled(context) || !WholeBodyPose.isInstalled(context)){cached=null;return null}
        val a=PoseDetector.file(context);val b=WholeBodyPose.file(context)
        val stamp=listOf(a.length(),a.lastModified(),b.length(),b.lastModified())
        cached?.let { if(it.first==stamp)return it.second }
        val d=descriptor(context) ?: return null
        cached=stamp to d
        return d
    }
    override fun execute(input:ByteArray):ByteArray {
        check(!Thread.currentThread().isInterrupted)
        check(PoseDetector.isInstalled(context) && WholeBodyPose.isInstalled(context))
        val am=context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memory=ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val pm=context.getSystemService(Context.POWER_SERVICE) as PowerManager
        require(!memory.lowMemory && memory.availMem>=1024L*1024*1024 &&
            (Build.VERSION.SDK_INT<29 || pm.currentThermalStatus<PowerManager.THERMAL_STATUS_SEVERE))
        val r=BridgePoseFrame.decodeRequest(input)
        require(installedDescriptor()?.fingerprint==r.fingerprint) { "Pose model fingerprints differ" }
        val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        BitmapFactory.decodeByteArray(r.png,0,r.png.size,bounds)
        require(bounds.outMimeType=="image/png" && BridgeImageResize.validSize(bounds.outWidth,bounds.outHeight))
        val bitmap=requireNotNull(BitmapFactory.decodeByteArray(r.png,0,r.png.size,
            BitmapFactory.Options().apply { inPreferredConfig=Bitmap.Config.ARGB_8888 }))
        try {
            val people=PoseDetector.personScoredBoxes(context,bitmap,r.limit).map { b->
                check(!Thread.currentThread().isInterrupted)
                require(b.size==5)
                val pose=WholeBodyPose.points(context,bitmap,b.copyOf(4))
                BridgePoseFrame.Person(b,pose)
            }
            return BridgePoseFrame.encodeResult(BridgePoseFrame.Result(bitmap.width,bitmap.height,people))
        } finally { bitmap.recycle() }
    }
}
