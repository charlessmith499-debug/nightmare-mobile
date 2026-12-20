package com.abrah.nightmare.npu

import ai.onnxruntime.*
import android.app.ActivityManager
import android.content.Context
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.*
import kotlinx.coroutines.CancellationException

/** One lazy CPU session and one reusable planar buffer per shot scan. */
internal class H3YuNet(private val context: Context, private val cancelled: () -> Boolean) : AutoCloseable {
    private var session: OrtSession? = null
    private var engine: Engine? = null
    private var failed = false

    fun pair(rgb: ByteArray, w: Int, h: Int, merged: Boolean = false, wrists: List<Pair<Float,Float>> = emptyList()): List<Face>? {
        if (failed) return null
        checkActive()
        val info = ActivityManager.MemoryInfo()
        (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(info)
        if (info.lowMemory || !fits(w,h,info.availMem-info.threshold)) return null
        return try {
            val runner = engine ?: run {
                val bytes = context.assets.open("yunet/face_detection_yunet_2026may.onnx").use { it.readBytes() }
                verify(bytes)
                val env = OrtEnvironment.getEnvironment()
                val opened = OrtSession.SessionOptions().use {
                    it.setIntraOpNumThreads(1)
                    it.setInterOpNumThreads(1)
                    env.createSession(bytes,it)
                }
                session = opened
                Engine(env,opened,w,h).also { engine = it }
            }
            val first = runner.detect(rgb,1,merged)
            checkActive()
            val result = if (merged) {
                if (first.none { it.score >= .65f } || first.size < 2) null
                else mergedMatch(first,runner.detect(rgb,2,true),wrists,w,h)
            } else if (first.size == 2) match(first,runner.detect(rgb,2),w,h) else null
            checkActive()
            result
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed = true
            android.util.Log.w("H3YuNet","Face corroboration unavailable",e)
            null
        }
    }

    private fun checkActive() {
        if (cancelled()) throw CancellationException("YuNet cancelled")
    }

    override fun close() { session?.close() }

    data class Face(val left: Float, val top: Float, val width: Float, val height: Float, val score: Float) {
        val x get() = left + width/2
        val y get() = top + height/2
        fun overlaps(b: Face): Boolean {
            // FaceDetectorYN truncates to Rect2i before NMS.
            fun span(a: Int, size: Int, c: Int, other: Int) =
                (min(a+size,c+other)-max(a,c)).coerceAtLeast(0)
            val shared = span(left.toInt(),width.toInt(),b.left.toInt(),b.width.toInt()) *
                span(top.toInt(),height.toInt(),b.top.toInt(),b.height.toInt())
            return shared > .3f * (width.toInt()*height.toInt()+b.width.toInt()*b.height.toInt()-shared)
        }
    }

    internal class Engine(private val env: OrtEnvironment, private val session: OrtSession,
        private val w: Int, private val h: Int) {
        private val input = ByteBuffer.allocateDirect(12*pad(2*w)*pad(2*h))
            .order(ByteOrder.nativeOrder()).asFloatBuffer()

        fun detect(rgb: ByteArray, scale: Int, merged: Boolean = false): List<Face> {
            val cols = pad(w*scale)
            val rows = pad(h*scale)
            input.clear()
            input.limit(rows*cols*3)
            // Half-pixel bilinear 2x resize with replicated borders, then black padding.
            for (channel in 2 downTo 0) for (y in 0 until rows) for (x in 0 until cols) {
                if (x >= w*scale || y >= h*scale) {
                    input.put(0f)
                    continue
                }
                val i = x/scale
                val j = y/scale
                val a = (j*w+i)*3+channel
                val v = rgb[a].toInt() and 255
                if (scale == 1) input.put(v.toFloat()) else {
                    val dx = ((i+2*(x%2)-1).coerceIn(0,w-1)-i)*3
                    val dy = ((j+2*(y%2)-1).coerceIn(0,h-1)-j)*w*3
                    val sum = 9*v + 3*(rgb[a+dx].toInt() and 255) +
                        3*(rgb[a+dy].toInt() and 255) + (rgb[a+dx+dy].toInt() and 255)
                    input.put(((sum+8)/16).toFloat())
                }
            }
            input.rewind()
            return OnnxTensor.createTensor(env,input,longArrayOf(1,3,rows.toLong(),cols.toLong())).use { tensor ->
                session.run(mapOf(session.inputNames.single() to tensor)).use { out ->
                    fun values(name: String) = (out.get(name).get() as OnnxTensor).floatBuffer
                    val faces = mutableListOf<Face>()
                    // Experimental contact-sheet thresholds, pending device/video validation.
                    val threshold = when {
                        scale == 2 -> .70f
                        merged -> .35f // proposals only, never standalone evidence
                        else -> .65f
                    }
                    for (stride in listOf(8,16,32)) {
                        val cls = values("cls_$stride")
                        val obj = values("obj_$stride")
                        val box = values("bbox_$stride")
                        val grid = cols/stride
                        for (i in 0 until grid*(rows/stride)) {
                            val score = sqrt(cls[i].coerceIn(0f,1f)*obj[i].coerceIn(0f,1f))
                            if (!score.isFinite() || score < threshold) continue
                            val cx = (i%grid+box[4*i])*stride
                            val cy = (i/grid+box[4*i+1])*stride
                            val bw = exp(box[4*i+2])*stride
                            val bh = exp(box[4*i+3])*stride
                            faces.add(Face(cx-bw/2,cy-bh/2,bw,bh,score))
                        }
                    }
                    val kept = mutableListOf<Face>()
                    for (f in faces.sortedByDescending { it.score }.take(5000)) {
                        if (faces.size > 1 && f.score <= threshold) continue
                        if (kept.none { it.overlaps(f) }) kept.add(f)
                        if (kept.size > (if (merged) 8 else 2)) break
                    }
                    kept.map { Face(it.left/scale,it.top/scale,it.width/scale,it.height/scale,it.score) }
                }
            }
        }
    }

    companion object {
        private fun pad(x: Int) = (x+31)/32*32
        // Provisional ceiling and native working reserve. Never downscale to fit.
        fun fits(w: Int,h: Int,available: Long): Boolean {
            val pixels = pad(2*w).toLong()*pad(2*h)
            return pixels <= 4194304 && available >= 64L*1024*1024 + 96*pixels
        }
        fun verify(bytes: ByteArray) {
            val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            check(bytes.size == 229738 && hash == "ebafce4e3c118d6554634be5c27ab333b4c047a9a8c3faf1d7cf93101c22f0f0")
        }
        // In a joined pose a small raised hand can survive NMS at both scales.
        // Require a confident wrist and a size deficit relative to the largest face.
        fun mergedMatch(a: List<Face>, b: List<Face>, wrists: List<Pair<Float,Float>>,
            w: Int, h: Int): List<Face>? {
            if (a.size !in 2..8 || b.size !in 2..4) return null
            fun withoutHands(list: List<Face>): List<Face> {
                val largest = list.maxOf { it.height }
                return list.filterNot { f -> f.height < .8f*largest &&
                    wrists.any { (x,y) -> hypot(x-f.x,y-f.y) < .85f*f.height } }
            }
            val original = withoutHands(a)
            val enlarged = withoutHands(b)
            if (enlarged.size != 2 || enlarged.any { it.score < .70f }) return null
            // Only a high-confidence 2x face may select a lower scoring 1x proposal.
            val matched = enlarged.map { f ->
                original.filter { g -> g.score >= .35f && f.width/g.width in .6f..1.6f &&
                    f.height/g.height in .6f..1.6f &&
                    hypot(f.x-g.x,f.y-g.y) <= .45f*min(f.width,g.width) }
                    .minByOrNull { g -> hypot(f.x-g.x,f.y-g.y) } ?: return null
            }
            if (matched.none { it.score >= .65f } || original.any { it.score >= .65f && it !in matched }) return null
            if (matched[0] == matched[1]) return null
            return match(enlarged,matched,w,h,merged=true)
        }

        fun match(a: List<Face>, b: List<Face>, w: Int,h: Int, merged: Boolean = false): List<Face>? {
            val tolerance = if (merged) .45f else .3f
            val ratio = if (merged) .6f..1.6f else .65f..1.55f
            for (pair in listOf(a,b)) {
                if (pair.size != 2 || pair.any {
                    it.width < 6 || it.width/it.height !in .5f..1.35f ||
                        it.left < .01f*w || it.top < .01f*h ||
                        it.left+it.width > .99f*w || it.top+it.height > .99f*h
                }) return null
                val (p,q) = pair
                // Coarse cells can overestimate widths. Only permit closer centres in
                // the original proposals when the 2x boxes are a full width apart.
                val distinctFine = merged && pair === b &&
                    hypot(a[0].x-a[1].x,a[0].y-a[1].y) >= max(a[0].width,a[1].width)
                val separation = if (distinctFine) .5f else .6f
                if (hypot(p.x-q.x,p.y-q.y) < separation*max(p.width,q.width) ||
                    p.width/q.width !in .5f..2f) return null
            }
            val matches = a.map { f ->
                b.singleOrNull { g -> hypot(f.x-g.x,f.y-g.y) <= tolerance*min(f.width,g.width) &&
                    f.width/g.width in ratio && f.height/g.height in ratio } ?: return null
            }
            return a.takeIf { matches[0] != matches[1] }
        }
    }
}
