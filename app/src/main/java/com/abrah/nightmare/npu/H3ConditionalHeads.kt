package com.abrah.nightmare.npu

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.graphics.Bitmap
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** Optional, isolated post-diffusion evaluator. Not wired into production shot acceptance.
 * Caller must guarantee the diffusion and pose sessions are released, and supply
 * live memory/thermal/cancellation permission. No new runtime dependency.
 */
internal object H3ConditionalHeads {
    private const val SIZE=640
    private const val HASH="e9e89a5620b6e1eef42eaf8379580b8c97ede0f965b77896194010fc1a2d12db"
    fun verified(file: File): Boolean {
        if (!file.isFile || file.length()!=7103728L) return false
        val sha=MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer=ByteArray(65536)
            while(true) { val n=input.read(buffer); if(n<0) break; sha.update(buffer,0,n) }
        }
        return sha.digest().joinToString("") { "%02x".format(it) } == HASH
    }

    /** Caller owns the returned source bitmaps; only one frame is requested at a time.
     * A missing detector or denied permission must leave the evidence unknown.
     */
    fun evaluate(model: File, frames: List<H3HeadTemporal.Frame>, fps: Int,
        safeToRun: () -> Boolean, readFrame: (Int) -> Bitmap): List<H3HeadTemporal.State> {
        val baseline=frames.map { it.copy(heads=null) }
        if (baseline.none { H3HeadTemporal.needsHeads(it) } || !safeToRun() || !verified(model) || !safeToRun())
            return H3HeadTemporal.assess(baseline,fps)
        val env=OrtEnvironment.getEnvironment()
        val updated=OrtSession.SessionOptions().use { opts ->
            opts.setIntraOpNumThreads(1)
            opts.setInterOpNumThreads(1)
            opts.setCPUArenaAllocator(false)
            opts.setMemoryPatternOptimization(false)
            env.createSession(model.absolutePath,opts).use { session ->
                require(session.inputNames==setOf("pixel_values"))
                require(session.outputNames==setOf("scores","boxes"))
                val plane=SIZE*SIZE
                val pixels=IntArray(plane)
                val input=ByteBuffer.allocateDirect(3*plane*4).order(ByteOrder.nativeOrder()).asFloatBuffer()
                baseline.map { f ->
                    if (!H3HeadTemporal.needsHeads(f) || !safeToRun()) f
                    else {
                        val src=readFrame(f.index)
                        val scaled=Bitmap.createScaledBitmap(src,SIZE,SIZE,true)
                        try {
                            scaled.getPixels(pixels,0,SIZE,0,0,SIZE,SIZE)
                            for(i in pixels.indices) {
                                val p=pixels[i]
                                input.put(i,((p shr 16) and 255)/255f)
                                input.put(i+plane,((p shr 8) and 255)/255f)
                                input.put(i+2*plane,(p and 255)/255f)
                            }
                            input.rewind()
                            if(!safeToRun()) f else {
                                val heads=OnnxTensor.createTensor(env,input,longArrayOf(1,3,SIZE.toLong(),SIZE.toLong())).use { tensor ->
                                    session.run(mapOf("pixel_values" to tensor)).use { result ->
                                        val scores=(result.get("scores").get() as OnnxTensor).floatBuffer
                                        val boxes=(result.get("boxes").get() as OnnxTensor).floatBuffer
                                        require(scores.remaining()==300 && boxes.remaining()==1200)
                                        (0 until 300).mapNotNull { i ->
                                            if(!scores.get(i).isFinite() || scores.get(i)<=.4f) null else {
                                                val j=4*i; val x=boxes.get(j); val y=boxes.get(j+1)
                                                val w=boxes.get(j+2); val h=boxes.get(j+3)
                                                H3HeadTemporal.Box(x-w/2,y-h/2,x+w/2,y+h/2).takeIf { it.valid() }
                                            }
                                        }
                                    }
                                }
                                f.copy(heads=heads)
                            }
                        } finally { if(scaled!==src) scaled.recycle() }
                    }
                }
            }
        }
        return H3HeadTemporal.assess(updated,fps)
    }
}
