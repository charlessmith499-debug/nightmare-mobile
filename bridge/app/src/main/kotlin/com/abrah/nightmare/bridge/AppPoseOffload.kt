package com.abrah.nightmare.bridge

import android.content.Context
import android.graphics.Bitmap
import java.io.ByteArrayOutputStream

/** Clip-local offload client. One bounded request at a time; no identity state
 * leaves the phone. A failed peer is disabled for the remainder of this clip. */
internal class AppPoseOffload(private val context:Context) {
    private val selected=AndroidBridgeSession.selected(context)
    private var failed=false
    private var descriptor:PipelinePlanner.Adapter?=null
    private var verified=false
    private val controller by lazy { AndroidBridgeController(AndroidBridgeIdentity(context)) }
    fun frame(bitmap:Bitmap,limit:Int):BridgePoseFrame.Result? {
        if(selected==null || failed || !BridgeImageResize.validSize(bitmap.width,bitmap.height))return null
        if(AndroidBridgeSession.selected(context)!=selected)return null
        return try {
            check(!Thread.currentThread().isInterrupted)
            if(!verified) {
                val local=AppPoseFrameAdapter.descriptor(context) ?: return null
                val peer=controller.query(selected.address)
                require(peer.thermalReady && local in peer.adapters) { "Worker not ready with matching pose models" }
                descriptor=local;verified=true
            }
            val out=ByteArrayOutputStream()
            check(bitmap.compress(Bitmap.CompressFormat.PNG,100,out))
            if(out.size()>BridgeImageResize.MAX_ENCODED)return null
            val result=controller.pose(selected.address,BridgePoseFrame.Request(limit,requireNotNull(descriptor).fingerprint,out.toByteArray()))
            require(result.width==bitmap.width && result.height==bitmap.height)
            result
        } catch(e:Exception) {
            failed=true
            android.util.Log.w("DuoBridge","Pose offload failed; using local inference",e)
            null
        }
    }
}
