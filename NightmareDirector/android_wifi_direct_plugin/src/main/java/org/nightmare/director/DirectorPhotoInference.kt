package org.nightmare.director

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.PointF
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.face.FaceLandmark
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URL
import java.nio.FloatBuffer
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HttpsURLConnection
import kotlin.math.roundToInt

/** Private, tablet-local image analysis. Network I/O only fetches public
 * model weights; no user photo, landmarks or generated texture is uploaded.
 * Models run one at a time on the CPU and sessions are closed immediately. */
internal class DirectorPhotoInference(
    private val context: () -> Context?,
    private val progress: (String, String) -> Unit,
    private val completion: (String, String) -> Unit,
) : AutoCloseable {
    private data class Model(val name: String, val url: String, val sha: String, val max: Long)
    private companion object {
        val DEPTH = Model("depth-v2-small",
            "https://huggingface.co/onnx-community/depth-anything-v2-small/resolve/709283e53fbd1183571e606f5cb37beae681336d/onnx/model.onnx",
            "afb6a5c28f3b6bf1618c6e43f02073ef9dfdc70e937502d51603e57b0a1df10c", 100_000_000)
        val MASK = Model("u2netp",
            "https://github.com/danielgatis/rembg/releases/download/v0.0.0/u2netp.onnx",
            "309c8469258dda742793dce0ebea8e6dd393174f89934733ecc8b14c76f4ddd8", 5_000_000)
        // Original Nightmare Mobile v1.6.489's CPU cutout model. Pin the
        // upstream revision and LFS SHA-256, not an unversioned download.
        val BIREFNET = Model("birefnet-lite-512",
            "https://huggingface.co/studioludens/birefnet-lite-512/resolve/962e67969ec6acec9c19fab76acee4f5e22e990c/onnx/model.onnx",
            "1cb0fb360dadd15af77c639085d77a9df67db0c64315560c3de005f676345ac2", DirectorMaskPolicy.MODEL_BYTES)
        val CLOTHES = Model("atr-clothes",
            "https://huggingface.co/Xenova/segformer_b2_clothes/resolve/b8b2954822bb860d731403ef2c0ccfdda45ec7b1/onnx/model_quantized.onnx",
            "2b18fbdd196a7ee12702c2fceaa6f812fe70d1154573a43bd62667b9157ee48d", 35_000_000)
        const val TILE = 128
        val MEAN = floatArrayOf(.485f,.456f,.406f)
        val STD = floatArrayOf(.229f,.224f,.225f)
    }
    private val worker = Executors.newSingleThreadExecutor()
    private val busy = AtomicBoolean()
    private val closed = AtomicBoolean()
    private val main = Handler(Looper.getMainLooper())

    private fun announce(id: String, message: String) = main.post { if (!closed.get()) progress(id,message) }
    private fun finish(id: String, result: JSONObject) = main.post {
        if (!closed.get()) completion(id,result.toString())
    }
    private fun checkActive() { check(!closed.get() && !Thread.currentThread().isInterrupted) { "Photo analysis cancelled" } }

    fun start(id: String, role: String, path: String) {
        if (!id.matches(Regex("[0-9]{1,24}")) || role !in setOf("character","object_3d")) return
        if (closed.get() || !busy.compareAndSet(false,true)) {
            finish(id,JSONObject().put("error","Another photo is being analysed"))
            return
        }
        val app = context()?.applicationContext
        if (app == null) { busy.set(false); finish(id,JSONObject().put("error","Android activity unavailable")); return }
        try {
            worker.execute {
                val outputs = mutableListOf<File>()
                try {
                    checkActive()
                    val input=File(path).canonicalFile
                    require(input.path.startsWith(app.filesDir.canonicalPath + File.separator) ||
                        input.path.startsWith(app.cacheDir.canonicalPath + File.separator)) { "Invalid private photo path" }
                    require(input.isFile && input.length() in 1..33_554_432L)
                    val opts=BitmapFactory.Options().apply { inJustDecodeBounds=true }
                    BitmapFactory.decodeFile(input.path,opts)
                    require(opts.outWidth in 1..2048 && opts.outHeight in 1..2048) { "Photo must be at most 2048 pixels per side" }
                    val photo=requireNotNull(BitmapFactory.decodeFile(input.path)) { "Could not decode photo" }
                    val result=try {
                        if(role=="character") character(app,id,photo,outputs) else reconstruct(app,id,photo,outputs)
                    } finally { photo.recycle() }
                    checkActive()
                    finish(id,result)
                } catch (e: Exception) {
                    outputs.forEach { it.delete() }
                    finish(id,JSONObject().put("error",e.message?.take(240) ?: "Photo analysis failed"))
                } catch (_: OutOfMemoryError) {
                    outputs.forEach { it.delete() }
                    finish(id,JSONObject().put("error","Not enough memory to analyse this photo. Close other apps and retry."))
                } finally { busy.set(false) }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            busy.set(false);finish(id,JSONObject().put("error","Photo analysis unavailable"))
        }
    }

    private fun digest(file: File): String {
        val md=MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { stream ->
            val b=ByteArray(64*1024)
            while(true) { checkActive();val n=stream.read(b);if(n<0)break;md.update(b,0,n) }
        }
        return md.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
    private fun model(app: Context,id: String,spec: Model): File {
        val dir=File(app.filesDir,"director_photo_models").apply { mkdirs() }
        val target=File(dir,spec.name+".onnx")
        if(target.isFile && target.length() in 1..spec.max && digest(target)==spec.sha)return target
        announce(id,"Downloading local "+spec.name+" model (first use only)")
        val part=File(dir,spec.name+".part")
        val conn=URL(spec.url).openConnection() as HttpsURLConnection
        conn.connectTimeout=20_000;conn.readTimeout=60_000;conn.instanceFollowRedirects=true
        try {
            require(conn.responseCode==200) { "Model download unavailable ("+conn.responseCode+")" }
            conn.inputStream.buffered().use { source ->
                part.outputStream().buffered().use { dest ->
                    val buf=ByteArray(64*1024);var total=0L
                    while(true) {
                        checkActive()
                        val n=source.read(buf);if(n<0)break
                        total+=n;require(total<=spec.max) { "Model download exceeds expected size" }
                        dest.write(buf,0,n)
                    }
                }
            }
            require(digest(part)==spec.sha) { "Model checksum did not match; import stopped" }
            if(target.exists())target.delete()
            check(part.renameTo(target)) { "Unable to retain local photo model" }
            return target
        } finally { conn.disconnect();part.delete() }
    }
    private data class Plane(val data: FloatArray,val w: Int,val h: Int,val classes: Int)
    private fun infer(app: Context,id: String,spec: Model,photo: Bitmap,edge: Int,maskNormalization: Boolean=false): Plane {
        val file=model(app,id,spec)
        val biref = spec == BIREFNET
        if (biref) {
            require(file.length() == DirectorMaskPolicy.MODEL_BYTES) { "Unexpected BiRefNet model size" }
            require(canUseBiref(app)) { "Available memory changed before segmentation" }
        }
        announce(id,"Analysing photo locally: "+spec.name)
        val env=OrtEnvironment.getEnvironment()
        val bmp=Bitmap.createScaledBitmap(photo,edge,edge,true)
        val px=IntArray(edge*edge)
        bmp.getPixels(px,0,edge,0,0,edge,edge)
        if(bmp!==photo)bmp.recycle()
        val n=px.size
        val maxChannel=if(maskNormalization) px.maxOf { maxOf(Color.red(it),Color.green(it),Color.blue(it)) }.coerceAtLeast(1).toFloat() else 255f
        val tensor=FloatArray(3*n)
        for(i in px.indices) {
            val v=px[i]
            tensor[i]=(Color.red(v)/maxChannel-MEAN[0])/STD[0]
            tensor[n+i]=(Color.green(v)/maxChannel-MEAN[1])/STD[1]
            tensor[2*n+i]=(Color.blue(v)/maxChannel-MEAN[2])/STD[2]
        }
        return OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(4)
            if (biref) options.setCPUArenaAllocator(false)
            options.addConfigEntry("session.intra_op.allow_spinning","0")
            env.createSession(file.path,options).use { session ->
                OnnxTensor.createTensor(env,FloatBuffer.wrap(tensor),longArrayOf(1,3,edge.toLong(),edge.toLong())).use { input ->
                    session.run(mapOf(session.inputNames.first() to input)).use { results ->
                        // BiRefNet exposes the final full-size matte as its
                        // last output, not any intermediate side prediction.
                        val output=results.get(if (biref) results.size()-1 else 0) as OnnxTensor
                        val shape=(output.info as TensorInfo).shape
                        require(shape.size in 3..4 && shape[0]==1L)
                        val w=shape.last().toInt();val h=shape[shape.size-2].toInt()
                        val classes=if(shape.size==4)shape[1].toInt() else 1
                        require(w in 1..1024 && h in 1..1024 && classes in 1..32)
                        val data=FloatArray(w*h*classes).also { output.floatBuffer.get(it) }
                        require(data.all { it.isFinite() }) { "Photo model returned invalid values" }
                        if (biref) {
                            require(w==512 && h==512 && classes==1) { "Unexpected BiRefNet matte shape" }
                            for (i in data.indices) data[i]=DirectorMaskPolicy.probability(data[i])
                            require(DirectorMaskPolicy.usable(data)) { "BiRefNet returned no usable subject silhouette" }
                        }
                        Plane(data,w,h,classes)
                    }
                }
            }
        }
    }
    private fun grayscale(p: Plane, output: File, absolute: Boolean = false) {
        require(p.classes==1)
        val lo=p.data.minOrNull()!!;val hi=p.data.maxOrNull()!!
        require(hi-lo>1e-6f) { "Photo analysis produced no usable silhouette or depth" }
        val pixels=IntArray(p.w*p.h) { i ->
            val probability = if (absolute) p.data[i] else (p.data[i]-lo)/(hi-lo)
            val g=(probability*255).roundToInt().coerceIn(0,255);Color.rgb(g,g,g)
        }
        val bmp=Bitmap.createBitmap(pixels,p.w,p.h,Bitmap.Config.ARGB_8888)
        try { output.outputStream().use { check(bmp.compress(Bitmap.CompressFormat.PNG,100,it)) } }
        finally { bmp.recycle() }
    }
    private fun temp(app: Context,outputs: MutableList<File>,prefix: String): File =
        File.createTempFile(prefix,".png",app.cacheDir).also { outputs+=it }

    private fun canUseBiref(app: Context): Boolean = runCatching {
        val mem=ActivityManager.MemoryInfo()
        val manager=app.getSystemService(ActivityManager::class.java) ?: return false
        manager.getMemoryInfo(mem)
        val cached=File(app.filesDir,"director_photo_models/"+BIREFNET.name+".onnx")
        DirectorMaskPolicy.canUse(mem.availMem,mem.lowMemory,
            StatFs(app.filesDir.path).availableBytes,cached.isFile && cached.length()==DirectorMaskPolicy.MODEL_BYTES)
    }.getOrDefault(false)

    private fun subjectMask(app: Context,id: String,photo: Bitmap): Pair<Plane,Boolean> {
        if (canUseBiref(app)) {
            try {
                return infer(app,id,BIREFNET,photo,512) to true
            } catch (e: Exception) {
                checkActive()
                announce(id,"High-detail segmentation unavailable; using the lightweight local model")
                android.util.Log.w("DirectorPhoto","BiRefNet unavailable: "+e.javaClass.simpleName)
            }
        }
        // Keep the existing low-memory path, including when a tablet has
        // less free RAM than the larger model needs.
        return infer(app,id,MASK,photo,320,true) to false
    }

    private fun reconstruct(app: Context,id: String,photo: Bitmap,outputs: MutableList<File>): JSONObject {
        // Preserve an existing transparent cutout. Otherwise segment the salient subject.
        var transparent=false;var visible=false
        val sampled=Bitmap.createScaledBitmap(photo,128,128,true)
        val pixels=IntArray(128*128);sampled.getPixels(pixels,0,128,0,0,128,128)
        if(sampled!==photo)sampled.recycle()
        for(p in pixels) { if(Color.alpha(p)<32)transparent=true;if(Color.alpha(p)>220)visible=true }
        val (mask,absolute)=if(transparent && visible)
            Plane(FloatArray(pixels.size){Color.alpha(pixels[it])/255f},128,128,1) to true
            else subjectMask(app,id,photo)
        val maskPath=temp(app,outputs,"director-mask-");grayscale(mask,maskPath,absolute)
        checkActive()
        val depth=infer(app,id,DEPTH,photo,518)
        val depthPath=temp(app,outputs,"director-depth-");grayscale(depth,depthPath)
        return JSONObject().put("mask",maskPath.path).put("depth",depthPath.path)
    }

    private data class FaceResult(val points: JSONArray,val count: Int)
    private fun landmarks(photo: Bitmap): FaceResult {
        val detector=FaceDetection.getClient(FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
            .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
            .setMinFaceSize(.05f).build())
        try {
            val faces=Tasks.await(detector.process(InputImage.fromBitmap(photo,0)),45,TimeUnit.SECONDS)
            if(faces.size!=1)return FaceResult(JSONArray(),faces.size)
            val face=faces.single()
            if(kotlin.math.abs(face.headEulerAngleY)>35f)return FaceResult(JSONArray(),1)
            fun point(type: Int): PointF? = face.getLandmark(type)?.position
            val a=point(FaceLandmark.LEFT_EYE) ?: return FaceResult(JSONArray(),1)
            val b=point(FaceLandmark.RIGHT_EYE) ?: return FaceResult(JSONArray(),1)
            val ml=point(FaceLandmark.MOUTH_LEFT) ?: return FaceResult(JSONArray(),1)
            val mr=point(FaceLandmark.MOUTH_RIGHT) ?: return FaceResult(JSONArray(),1)
            val eyes=listOf(a,b).sortedBy { it.x }
            return FaceResult(JSONArray().apply {
                for(p in eyes+PointF((ml.x+mr.x)/2,(ml.y+mr.y)/2)) {
                    put((p.x/photo.width).toDouble());put((p.y/photo.height).toDouble())
                }
            },1)
        } finally { detector.close() }
    }
    private fun labels(p: Plane): IntArray {
        require(p.classes==18) { "Unexpected human parsing model labels" }
        val n=p.w*p.h
        return IntArray(n) { i ->
            var winner=0
            for(c in 1 until p.classes)if(p.data[c*n+i]>p.data[winner*n+i])winner=c
            winner
        }
    }

    private fun character(app: Context,id: String,photo: Bitmap,outputs: MutableList<File>): JSONObject {
        announce(id,"Finding face landmarks")
        val face=runCatching { landmarks(photo) }.getOrDefault(FaceResult(JSONArray(),0))
        require(face.count<=1) { "Multiple faces detected. Choose a photo containing only the selected actor." }
        val points=face.points
        // If a face is too small or turned away, retain the original identity
        // but don't guess or stamp a bogus face onto a different person.
        val result=JSONObject().put("points",points)
        try {
            val parsed=infer(app,id,CLOTHES,photo,512)
            val map=labels(parsed)
            val atlas=Bitmap.createBitmap(3*TILE,TILE,Bitmap.Config.ARGB_8888)
            var count=0
            try {
                val groups=listOf(setOf(4,7,17),setOf(5,6,8),setOf(9,10))
                for(slot in groups.indices) {
                    if(fillTile(atlas,slot,photo,map,parsed.w,parsed.h,groups[slot]))count++
                }
                if(count>0) {
                    val path=temp(app,outputs,"director-clothes-")
                    path.outputStream().use { check(atlas.compress(Bitmap.CompressFormat.PNG,100,it)) }
                    result.put("atlas",path.path).put("garment_count",count)
                }
            } finally { atlas.recycle() }
        } catch (e: Exception) {
            result.put("clothing_error",e.message?.take(200) ?: "Clothing analysis failed")
        }
        return result
    }

    /** Extract visible clothing, filling occluded areas only with the garment's
     * measured median-like mean colour. No skin or background pixels are copied. */
    private fun fillTile(atlas: Bitmap,slot: Int,photo: Bitmap,map: IntArray,w: Int,h: Int,group: Set<Int>): Boolean {
        var x0=w;var y0=h;var x1=-1;var y1=-1;var r=0L;var g=0L;var b=0L;var count=0
        fun sample(x: Int,y: Int): Int = photo.getPixel(((x+.5f)/w*photo.width).toInt().coerceIn(0,photo.width-1),
            ((y+.5f)/h*photo.height).toInt().coerceIn(0,photo.height-1))
        for(y in 0 until h)for(x in 0 until w)if(map[y*w+x] in group) {
            x0=minOf(x0,x);x1=maxOf(x1,x);y0=minOf(y0,y);y1=maxOf(y1,y)
            val c=sample(x,y);r+=Color.red(c);g+=Color.green(c);b+=Color.blue(c);count++
        }
        if(count<maxOf(20,w*h/500) || x1-x0<3 || y1-y0<3)return false
        val fill=Color.rgb((r/count).toInt(),(g/count).toInt(),(b/count).toInt())
        for(y in 0 until TILE)for(x in 0 until TILE) {
            val sx=x0+(x*(x1-x0)/(TILE-1));val sy=y0+(y*(y1-y0)/(TILE-1))
            atlas.setPixel(slot*TILE+x,y,if(map[sy*w+sx] in group)sample(sx,sy) else fill)
        }
        return true
    }

    override fun close() { closed.set(true);worker.shutdownNow() }
}
