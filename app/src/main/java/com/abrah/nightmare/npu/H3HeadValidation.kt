package com.abrah.nightmare.npu

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import com.abrah.nightmare.BackendProcess
import com.abrah.nightmare.BatteryHeat
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CancellationException

/** Second pass, only after the pose session has closed. No extra model on the hot generation path. */
internal object H3HeadValidation {
    data class Summary(val status: String, val pairs: Int = 0, val occlusions: Int = 0, val unknown: Int = 0, val decision: String = "BASELINE")
    fun run(context: Context, raw: File, frames: List<H3HeadTemporal.Frame>, fps: Int,
        bridgeReleased: () -> Boolean, cancelled: () -> Boolean, bodyVerified: List<Boolean>,
        baselineRejected: Boolean, endpointVerified: Boolean): Summary {
        if (cancelled()) throw CancellationException("H3 head validation cancelled")
        if (frames.none(H3HeadTemporal::needsHeads)) return Summary("NOT_NEEDED")
        if (!bridgeReleased()) return Summary("BRIDGE_UNVERIFIED")
        return BackendProcess.withReleasedBackendForHeadCheck {
            runReleased(context, raw, frames, fps, bridgeReleased, cancelled, bodyVerified, baselineRejected, endpointVerified)
        } ?: Summary("BACKEND_RESIDENT_OR_BUSY")
    }

    private fun runReleased(context: Context, raw: File, frames: List<H3HeadTemporal.Frame>, fps: Int,
        bridgeReleased: () -> Boolean, cancelled: () -> Boolean, bodyVerified: List<Boolean>, baselineRejected: Boolean,
        endpointVerified: Boolean): Summary {
        fun guard(): H3HeadGuard.Reason {
            if (cancelled()) throw CancellationException("H3 head validation cancelled")
            // Do not assume completion of a video request releases native generation weights.
            if (BackendProcess.processId != null) return H3HeadGuard.Reason.BACKEND_RESIDENT
            if (!bridgeReleased()) return H3HeadGuard.Reason.BRIDGE_UNVERIFIED
            val memory = ActivityManager.MemoryInfo()
            val manager = context.getSystemService(ActivityManager::class.java)
                ?: return H3HeadGuard.Reason.LOW_MEMORY
            manager.getMemoryInfo(memory)
            return H3HeadGuard.check(false, true, true, memory.availMem, memory.lowMemory, BatteryHeat.celsius(context))
        }
        val first = guard()
        if (first != H3HeadGuard.Reason.READY) return Summary(first.name)
        val model = File(BackendProcess.modelsDir(context), "h3_head_detector/model_quantized.onnx")
        if (!model.isFile) return Summary("MODEL_MISSING")
        if (!H3ConditionalHeads.verified(model)) return Summary("MODEL_INVALID")
        return RandomAccessFile(raw,"r").use { file ->
            val header = ByteArray(20).also { file.readFully(it) }
            check(String(header,0,4,Charsets.US_ASCII)=="NMV1")
            val ints=ByteBuffer.wrap(header,4,16).order(ByteOrder.LITTLE_ENDIAN)
            val w=ints.int; val h=ints.int; val count=ints.int; val actualFps=ints.int
            check(w in 1..1280 && h in 1..1280 && count>0 && fps==actualFps)
            val bytes=w*h*3
            check(file.length()>=20L+count.toLong()*bytes)
            val second=guard()
            if(second!=H3HeadGuard.Reason.READY) return@use Summary(second.name)
            val rgb=ByteArray(bytes); val pixels=IntArray(w*h)
            val bitmap=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
            try {
                var stopped: H3HeadGuard.Reason? = null
                val states=H3ConditionalHeads.evaluate(model,frames,fps,{
                    val reason=guard()
                    if(reason!=H3HeadGuard.Reason.READY) stopped=reason
                    stopped==null
                }) { k ->
                    val reason=guard()
                    if(reason!=H3HeadGuard.Reason.READY) throw IllegalStateException("Head pass guard changed: $reason")
                    check(k in 0 until count)
                    file.seek(20L+k.toLong()*bytes)
                    file.readFully(rgb)
                    for(i in pixels.indices) {
                        val j=i*3
                        pixels[i]=0xff000000.toInt() or ((rgb[j].toInt() and 255) shl 16) or
                            ((rgb[j+1].toInt() and 255) shl 8) or (rgb[j+2].toInt() and 255)
                    }
                    bitmap.setPixels(pixels,0,w,0,0,w,h)
                    bitmap
                }
                val finalGuard = guard()
                val complete = stopped == null && finalGuard == H3HeadGuard.Reason.READY && states.size == bodyVerified.size
                val decision = H3HeadAcceptance.decide(states.zip(bodyVerified).map { (state, verified) ->
                    H3HeadAcceptance.Evidence(state, verified)
                }, complete, false, baselineRejected, endpointVerified)
                Summary(stopped?.name ?: if (finalGuard == H3HeadGuard.Reason.READY) "EVALUATED" else finalGuard.name,
                    states.count { it==H3HeadTemporal.State.HEAD_PAIR },
                    states.count { it==H3HeadTemporal.State.POSSIBLE_OCCLUSION },
                    states.count { it==H3HeadTemporal.State.UNKNOWN }, decision.name)
            } finally { bitmap.recycle() }
        }
    }
}
