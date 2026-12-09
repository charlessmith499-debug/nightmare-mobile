package com.abrah.nightmare.bridge

import android.content.Context
import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** One prefetched frame at most. Encode before leaving the decoder thread;
 * the worker never retains or reads a recycled DriverFrames bitmap.
 * All identity/temporal state stays on the ordered controller thread. */
internal class AppPoseOffload(private val context:Context):AutoCloseable {
    private val selected=AndroidBridgeSession.selected(context)
    private val allocator=BridgeAdaptiveAllocator()
    private val controller by lazy { AndroidBridgeController(AndroidBridgeIdentity(context)) }
    private val executor=Executors.newSingleThreadExecutor()
    @Volatile private var failed=false
    private var descriptor:PipelinePlanner.Adapter?=null
    private var pending:Future<BridgePoseFrame.Result?>?=null
    private var pendingIndex=-1
    private var signal:BridgeStreamSession.Cancellation?=null
    private var overlaps=0
    private var consumed=0
    private var waitFallbacks=0
    fun localMeasurement(nanos:Long){allocator.observe(BridgeAdaptiveAllocator.Lane.LOCAL,nanos)}
    fun allocationReport():String=allocator.summary()+";prefetches="+overlaps+";prefetch_consumed="+consumed+";remote_wait_fallbacks="+waitFallbacks

    fun frame(index:Int,bitmap:Bitmap,limit:Int,next:Bitmap?,isCancelled:()->Boolean):BridgePoseFrame.Result? {
        if(selected==null || failed || AndroidBridgeSession.selected(context)!=selected) {
            cancelPending();return null
        }
        val future=pending
        if(future!=null) {
            if(pendingIndex!=index){cancelPending();return null}
            try {
                val started=System.nanoTime()
                val waitNs=TimeUnit.MILLISECONDS.toNanos(allocator.overlapWaitMillis())
                while(true) {
                    if(isCancelled() || Thread.currentThread().isInterrupted) {
                        cancelPending();throw java.io.IOException("cancelled")
                    }
                    try {
                        val remaining=waitNs-(System.nanoTime()-started)
                        if(remaining<=0 && !future.isDone) {
                            waitFallbacks++
                            failed=true
                            allocator.disableRemote()
                            cancelPending()
                            android.util.Log.w("DuoBridge","Remote pose wait exceeded local recovery budget; remaining frames stay local")
                            return null
                        }
                        val result=future.get(minOf(100L,TimeUnit.NANOSECONDS.toMillis(remaining).coerceAtLeast(1L)),TimeUnit.MILLISECONDS)
                        if(result!=null && result.width==bitmap.width && result.height==bitmap.height) {
                            consumed++;return result
                        }
                        return null
                    } catch(_:TimeoutException) { /* poll cancellation */ }
                }
            } catch(e:java.io.IOException) { throw e }
            catch(e:Exception) { failed=true;allocator.disableRemote();return null }
            finally {pending=null;pendingIndex=-1;signal=null}
        }
        if(next==null || !BridgeImageResize.validSize(next.width,next.height) ||
            !allocator.shouldOverlap())return null
        val start=System.nanoTime()
        val out=ByteArrayOutputStream()
        if(!next.compress(Bitmap.CompressFormat.PNG,100,out) || out.size()>BridgeImageResize.MAX_ENCODED)return null
        val bytes=out.toByteArray()
        val w=next.width;val h=next.height
        val cancellation=BridgeStreamSession.Cancellation()
        signal=cancellation;pendingIndex=index+1
        pending=executor.submit<BridgePoseFrame.Result?> {
            try {
                check(!cancellation.cancelled && AndroidBridgeSession.selected(context)==selected)
                if(descriptor==null) {
                    val local=requireNotNull(AppPoseFrameAdapter.descriptor(context))
                    val peer=controller.query(selected.address,cancellation)
                    require(peer.thermalReady && local in peer.adapters)
                    descriptor=local
                }
                val result=controller.pose(selected.address,BridgePoseFrame.Request(limit,requireNotNull(descriptor).fingerprint,bytes),cancellation)
                require(result.width==w && result.height==h && !cancellation.cancelled)
                allocator.observe(BridgeAdaptiveAllocator.Lane.REMOTE,System.nanoTime()-start)
                result
            } catch(e:Exception) {
                failed=true;allocator.disableRemote()
                android.util.Log.w("DuoBridge","Parallel pose offload failed; local fallback",e)
                null
            }
        }
        overlaps++
        return null // current frame always uses the local detector/pose lane
    }
    private fun cancelPending(){
        signal?.close();pending?.cancel(true);pending=null;pendingIndex=-1;signal=null
    }
    override fun close(){cancelPending();executor.shutdownNow()}
}
