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
import com.google.mlkit.vision.pose.PoseDetection
import com.google.mlkit.vision.pose.defaults.PoseDetectorOptions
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
        // Atlas v2: four measured directions, six columns including skin,
        // hair and garment-cut metadata. Older projects keep their v1 atlas.
        const val TILE = 384
        const val COLUMNS = 6
        val DIRECTIONS = listOf("front", "left", "right", "back")
        val VIEWS = DIRECTIONS + "face"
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
        if (role == "character") {
            startViews(id, JSONObject().put("front", path).toString())
            return
        }
        if (!id.matches(Regex("[0-9]{1,24}")) || role !in setOf("object_3d", "object_mask", "pose_reference")) return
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
                    val photo=decodePrivate(app,path)
                    val result=try { if (role=="pose_reference") skeletalPoses(id,photo) else reconstruct(app,id,photo,outputs,role=="object_3d") } finally { photo.recycle() }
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

    // Detect the whole image and candidate grid panels independently. Return
    // source-space landmarks and crop bounds, never infer actor identities.
    private fun skeletalPoses(id: String, photo: Bitmap): JSONObject {
        announce(id,"Detecting body joints locally")
        val detector=PoseDetection.getClient(PoseDetectorOptions.Builder()
            .setDetectorMode(PoseDetectorOptions.SINGLE_IMAGE_MODE).build())
        val candidates=JSONArray()
        try {
            // Use additional overlapping strips and panels. A single ML Kit
            // invocation finds only one body; source-space de-duplication in
            // the editor merges overlapping detections without a fixed cast.
            for (grid in listOf(1 to 1, 2 to 1, 1 to 2, 2 to 2, 3 to 1, 4 to 1, 1 to 3, 3 to 2, 2 to 3)) {
                for (row in 0 until grid.second) for (col in 0 until grid.first) {
                    checkActive()
                    val padX=if(grid.first>1) photo.width/grid.first/8 else 0
                    val padY=if(grid.second>1) photo.height/grid.second/8 else 0
                    val x=(col*photo.width/grid.first-padX).coerceAtLeast(0)
                    val y=(row*photo.height/grid.second-padY).coerceAtLeast(0)
                    val w=((col+1)*photo.width/grid.first+padX).coerceAtMost(photo.width)-x
                    val h=((row+1)*photo.height/grid.second+padY).coerceAtMost(photo.height)-y
                    if (w<64 || h<64) continue
                    val crop=Bitmap.createBitmap(photo,x,y,w,h)
                    try {
                        val pose=Tasks.await(detector.process(InputImage.fromBitmap(crop,0)),30,TimeUnit.SECONDS)
                        val joints=JSONArray()
                        for (joint in pose.allPoseLandmarks) {
                            val p=joint.position
                            if (!p.x.isFinite() || !p.y.isFinite() || joint.inFrameLikelihood<0.5f) continue
                            joints.put(JSONObject().put("type",joint.landmarkType)
                                .put("x",(p.x+x)/photo.width).put("y",(p.y+y)/photo.height)
                                .put("confidence",joint.inFrameLikelihood)
                                .put("z",joint.position3D.z.toDouble().takeIf { it.isFinite() }?.div(photo.height) ?: JSONObject.NULL))
                        }
                        if (joints.length()>=12) candidates.put(JSONObject()
                            .put("crop",JSONArray(listOf(x,y,w,h))).put("joints",joints))
                    } finally { if(crop!==photo)crop.recycle() }
                }
            }
        } finally { detector.close() }
        require(candidates.length()>0) { "No reliable body pose detected" }
        return JSONObject().put("pose_candidates",candidates).put("width",photo.width).put("height",photo.height)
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

    private fun reconstruct(app: Context,id: String,photo: Bitmap,outputs: MutableList<File>,includeDepth: Boolean): JSONObject {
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
        if (!includeDepth) return JSONObject().put("mask",maskPath.path)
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

    private fun decodePrivate(app: Context,path: String): Bitmap {
        val input=File(path).canonicalFile
        require(input.path.startsWith(app.filesDir.canonicalPath + File.separator) ||
            input.path.startsWith(app.cacheDir.canonicalPath + File.separator)) { "Invalid private photo path" }
        require(input.isFile && input.length() in 1..33_554_432L)
        val opts=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        BitmapFactory.decodeFile(input.path,opts)
        require(opts.outWidth in 1..2048 && opts.outHeight in 1..2048) { "Photo must be at most 2048 pixels per side" }
        return requireNotNull(BitmapFactory.decodeFile(input.path)) { "Could not decode photo" }
    }

    fun startViews(id: String, encoded: String) {
        if (!id.matches(Regex("[0-9]{1,24}"))) return
        val views = runCatching {
            require(encoded.length <= 16384)
            val obj = JSONObject(encoded)
            require(obj.length() in 1..5 && obj.has("front"))
            obj.keys().asSequence().associateWith { key ->
                require(key in VIEWS)
                obj.getString(key).also { require(it.length in 1..2048) }
            }
        }.getOrElse { finish(id,JSONObject().put("error","Assign a front photo and up to four optional views.")); return }
        if (closed.get() || !busy.compareAndSet(false,true)) {
            finish(id,JSONObject().put("error","Another photo is being analysed")); return
        }
        val app=context()?.applicationContext
        if (app==null) { busy.set(false);finish(id,JSONObject().put("error","Android activity unavailable"));return }
        try {
            worker.execute {
                val outputs=mutableListOf<File>()
                try {
                    val result=character(app,id,views,outputs)
                    checkActive()
                    finish(id,result)
                } catch (e: Exception) {
                    outputs.forEach { it.delete() }
                    finish(id,JSONObject().put("error",e.message?.take(240) ?: "Character analysis failed"))
                } catch (_: OutOfMemoryError) {
                    outputs.forEach { it.delete() }
                    finish(id,JSONObject().put("error","Not enough memory to analyse the selected photos. Try fewer views."))
                } finally { busy.set(false) }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            busy.set(false);finish(id,JSONObject().put("error","Photo analysis unavailable"))
        }
    }

    private fun character(app: Context,id: String,views: Map<String,String>,outputs: MutableList<File>): JSONObject {
        val errors=JSONArray()
        val result=JSONObject().put("points",JSONArray()).put("views_used",JSONArray())
        val volume = DIRECTIONS.all { views.containsKey(it) }
        val bodyMasks=JSONObject()
        val volumeErrors=JSONArray()
        val atlas=Bitmap.createBitmap(COLUMNS*TILE,DIRECTIONS.size*TILE,Bitmap.Config.ARGB_8888)
        var count=0
        var faceFound=false
        val depthRatios=mutableListOf<Float>()
        val faceRole=if(views.containsKey("face")) "face" else "front"
        try {
            // One decoded image and one inference session at a time; no
            // cross-person averaging and no network access to user photos.
            for(role in VIEWS) {
                val path=views[role] ?: continue
                checkActive()
                announce(id,"Analysing "+role+" photo ("+(VIEWS.filter { views.containsKey(it) }.indexOf(role)+1)+"/"+views.size+")")
                val photo=decodePrivate(app,path)
                try {
                    if(role==faceRole || (volume && role=="front")) {
                        val face=runCatching { landmarks(photo) }.getOrDefault(FaceResult(JSONArray(),0))
                        require(face.count<=1) { "Multiple faces detected. Select photos of one actor only." }
                        if(role=="front") result.put("front_points",face.points)
                        if(role==faceRole) {
                            result.put("points",face.points)
                            faceFound=face.points.length()==6
                        }
                    }
                    try {
                        val parsed=infer(app,id,CLOTHES,photo,512)
                        val map=labels(parsed)
                        val row=if(role=="face") 0 else DIRECTIONS.indexOf(role)
                        val colors=photoPixels(photo)
                        if(volume && role!="face") {
                            if(DirectorCharacterMask.fullBody(map,parsed.w,parsed.h,role)) {
                                // Keep the semantic mask to exclude any other
                                // objects, and refine edges using local matte.
                                try {
                                    val (matte,absolute)=subjectMask(app,id,photo)
                                    val gated=DirectorCharacterMask.gateMatte(map,parsed.w,parsed.h,matte.data,matte.w,matte.h,absolute)
                                    val maskFile=temp(app,outputs,"director-person-mask-")
                                    try { grayscale(Plane(gated,matte.w,matte.h,1),maskFile,true) }
                                    catch(e: Exception) { maskFile.delete();throw e }
                                    bodyMasks.put(role,maskFile.path)
                                } catch (e: Exception) {
                                    checkActive()
                                    val maskFile=temp(app,outputs,"director-person-mask-")
                                    grayscale(Plane(FloatArray(map.size){if(map[it]!=0)1f else 0f},parsed.w,parsed.h,1),maskFile,true)
                                    bodyMasks.put(role,maskFile.path)
                                }
                            } else volumeErrors.put(role+": full body not visible")
                        }
                        if(volume && role==faceRole && faceFound) {
                            // Inverse-depth is relative, not metric. The
                            // tablet uses it only for small facial relief
                            // inside the observed multi-view head contour.
                            try {
                                val faceMask=temp(app,outputs,"director-face-mask-")
                                grayscale(Plane(FloatArray(map.size){if(map[it]==11)1f else 0f},parsed.w,parsed.h,1),faceMask,true)
                                result.put("face_mask",faceMask.path)
                                val faceDepth=temp(app,outputs,"director-face-depth-")
                                grayscale(infer(app,id,DEPTH,photo,518),faceDepth)
                                result.put("face_depth",faceDepth.path)
                            } catch(e: Exception) { checkActive();volumeErrors.put("Face depth unavailable") }
                        }
                        var any=false
                        if(role==faceRole && faceFound) {
                            val metrics=faceMetrics(map,parsed.w,parsed.h,result.getJSONArray("points"))
                            if(metrics!=null) {
                                atlas.setPixel(5*TILE+1,0,Color.rgb(
                                    (metrics.first/3f*255).roundToInt().coerceIn(0,255),
                                    (metrics.second/1.5f*255).roundToInt().coerceIn(0,255),0))
                            }
                        }
                        if(role=="left" || role=="right") {
                            profileRatio(map,parsed.w,parsed.h,photo.width,photo.height)?.let { depthRatios.add(it) }
                        }
                        if(role!="face") {
                            val groups=listOf(setOf(4,7,17),setOf(5,6,8),setOf(9,10))
                            for(slot in groups.indices) {
                                if(fillTile(atlas,row,slot,colors,photo.width,photo.height,map,parsed.w,parsed.h,groups[slot])) {
                                    count++;any=true
                                }
                            }
                            torsoRatio(map,parsed.w,parsed.h,photo.width,photo.height)?.let { ratio ->
                                atlas.setPixel(5*TILE+3,row*TILE,Color.rgb((ratio/1.5f*255).roundToInt().coerceIn(0,255),0,0))
                            }
                            if(role=="front") {
                                val cut=garmentCut(map,parsed.w,parsed.h)
                                atlas.setPixel(5*TILE,0,cut)
                                if(cut==Color.GREEN) result.put("unsupported_clothes",true)
                            }
                        }
                        // Skin and hair swatches are derived from labelled
                        // pixels, not guessed from the mannequin or backdrop.
                        if(fillTile(atlas,row,3,colors,photo.width,photo.height,map,parsed.w,parsed.h,setOf(11,12,13,14,15),swatch=true)) {
                            count++;any=true
                            // A face-only skin swatch is not evidence of
                            // exposed body skin. Mark reliable arm/leg
                            // observations separately from the face tile.
                            if(role!="face" && DirectorCharacterMask.hasBodySkin(map)) {
                                atlas.setPixel(5*TILE+5,row*TILE,Color.WHITE)
                            }
                        }
                        // Hair receives its own observed texture, including
                        // highlights and colour variation. A cropped face
                        // close-up must not replace a complete front view.
                        if(role!="face" || Color.alpha(atlas.getPixel(5*TILE+8,0))==0) {
                            if(fillTile(atlas,row,4,colors,photo.width,photo.height,map,parsed.w,parsed.h,setOf(2),silhouette=true)) {
                                count++;any=true
                                // Preserve the actual segmented hair silhouette and
                                // fit its measured extent relative to facial scale.
                                atlas.setPixel(5*TILE+8,row*TILE,Color.WHITE)
                                DirectorCharacterMask.hairGeometry(map,parsed.w,parsed.h,photo.width,photo.height)?.let { shape ->
                                    atlas.setPixel(5*TILE+6,row*TILE,Color.rgb(
                                        (shape[0]/3f*255).roundToInt().coerceIn(0,255),
                                        (shape[1]/4f*255).roundToInt().coerceIn(0,255),
                                        ((shape[2]+1f)/4f*255).roundToInt().coerceIn(0,255)))
                                    atlas.setPixel(5*TILE+7,row*TILE,Color.rgb(
                                        ((shape[3]+2f)/4f*255).roundToInt().coerceIn(0,255),0,0))
                                }
                                if(role!="face") hairTail(map,parsed.w,parsed.h)?.let { tail ->
                                    atlas.setPixel(5*TILE+4,row*TILE,Color.rgb((tail/2f*255).roundToInt().coerceIn(0,255),0,0))
                                }
                            }
                        }
                        if(any) result.getJSONArray("views_used").put(role)
                    } catch (e: Exception) {
                        checkActive()
                        errors.put(role + ": " + (e.message?.take(100) ?: "Parsing failed"))
                    }
                } finally { photo.recycle() }
            }
            // Store a bounded side-face width/height observation in the
            // atlas metadata, independent of the selected front close-up.
            if(depthRatios.isNotEmpty()) {
                val ratio=depthRatios.average().toFloat()
                atlas.setPixel(5*TILE+2,0,Color.rgb((ratio*255).roundToInt().coerceIn(0,255),0,0))
            }
            if(count>0) {
                val path=temp(app,outputs,"director-clothes-")
                path.outputStream().use { check(atlas.compress(Bitmap.CompressFormat.PNG,100,it)) }
                result.put("atlas",path.path).put("garment_count",count)
            }
            if(errors.length()>0) result.put("clothing_error",errors.join("; "))
            if(volume) {
                result.put("body_masks",bodyMasks)
                if(volumeErrors.length()>0)result.put("volume_error",volumeErrors.join("; "))
            }
            result.put("face_fitted",faceFound)
            return result
        } finally { atlas.recycle() }
    }

    // Measured front-face width relative to eye span and the ratio of
    // lower jaw width to cheek width. Reject tiny/oblique segmentation
    // rather than allowing unreliable contours to warp the rig.
    private fun faceMetrics(map: IntArray,w: Int,h: Int,points: JSONArray): Pair<Float,Float>? {
        if(points.length()!=6) return null
        val eyeSpan=(points.getDouble(2)-points.getDouble(0))*w
        val eyeY=(points.getDouble(1)+points.getDouble(3))*.5*h
        val mouthY=points.getDouble(5)*h
        val delta=mouthY-eyeY
        if(eyeSpan<8 || delta<5) return null
        fun bandWidth(y: Double): Double {
            val widths=mutableListOf<Int>()
            val radius=maxOf(1,(delta*.12).roundToInt())
            for(row in (y.roundToInt()-radius).coerceAtLeast(0)..(y.roundToInt()+radius).coerceAtMost(h-1)) {
                var left=w;var right=-1;var n=0
                for(x in 0 until w)if(map[row*w+x]==11){left=minOf(left,x);right=maxOf(right,x);n++}
                if(right-left>=5 && n>=(right-left)*.65) widths.add(right-left+1)
            }
            return if(widths.isEmpty())0.0 else widths.sorted()[widths.size/2].toDouble()
        }
        val cheek=bandWidth(eyeY+delta*.45)
        val jaw=bandWidth(eyeY+delta*1.12)
        if(cheek/eyeSpan !in 1.35..2.7 || jaw/cheek !in .4..1.12) return null
        return (cheek/eyeSpan).toFloat() to (jaw/cheek).toFloat()
    }
    private fun profileRatio(map: IntArray,w: Int,h: Int,pw: Int,ph: Int): Float? {
        var left=w;var right=-1;var top=h;var bottom=-1;var n=0
        for(y in 0 until h)for(x in 0 until w)if(map[y*w+x]==11) {
            left=minOf(left,x);right=maxOf(right,x);top=minOf(top,y);bottom=maxOf(bottom,y);n++
        }
        if(bottom-top<12 || right-left<5 || n<30)return null
        val ratio=((right-left+1f)/w*pw)/((bottom-top+1f)/h*ph)
        return ratio.takeIf { it in 0.28f..0.95f }
    }

    // Measure the central lower chest of a complete visible top. Reject
    // crops or fragmented regions; this is a bounded shell-fit observation,
    // not an estimate of the person's hidden anatomy under the garment.
    private fun torsoRatio(map: IntArray,w: Int,h: Int,pw: Int,ph: Int): Float? {
        var x0=w;var x1=-1;var y0=h;var y1=-1
        for(y in 0 until h)for(x in 0 until w)if(map[y*w+x]==4) {
            x0=minOf(x0,x);x1=maxOf(x1,x);y0=minOf(y0,y);y1=maxOf(y1,y)
        }
        if(y1-y0<15 || x1-x0<8 || x0==0 || y0==0 || x1==w-1 || y1==h-1)return null
        val widths=mutableListOf<Int>()
        val center=(x0+x1)/2
        for(y in y0+(y1-y0)*5/10..y0+(y1-y0)*7/10) {
            if(map[y*w+center]!=4)continue
            var a=center;var b=center
            while(a>0 && map[y*w+a-1]==4)a--
            while(b<w-1 && map[y*w+b+1]==4)b++
            if(b-a>=5)widths.add(b-a+1)
        }
        if(widths.size<3)return null
        val ratio=((widths.sorted()[widths.size/2]+0f)/w*pw)/((y1-y0+1f)/h*ph)
        return ratio.takeIf { it in 0.25f..1.5f }
    }

    /** Hair hanging below the labelled chin, in face-height units. A
     * cropped/hat-obscured subject cannot establish a reliable length. */
    private fun hairTail(map: IntArray,w: Int,h: Int): Float? {
        var faceTop=h;var faceBottom=-1;var hairTop=h;var hairBottom=-1;var hair=0
        for(y in 0 until h)for(x in 0 until w)when(map[y*w+x]) {
            11 -> { faceTop=minOf(faceTop,y);faceBottom=maxOf(faceBottom,y) }
            2 -> { hairTop=minOf(hairTop,y);hairBottom=maxOf(hairBottom,y);hair++ }
        }
        if(faceBottom-faceTop<10 || hair<20 || hairTop==0 || hairBottom==h-1)return null
        return ((hairBottom-faceBottom).toFloat()/(faceBottom-faceTop)).coerceIn(0f,2f)
    }

    private fun photoPixels(photo: Bitmap): IntArray =
        IntArray(photo.width*photo.height).also { photo.getPixels(it,0,photo.width,0,0,photo.width,photo.height) }

    // A skirt/dress needs a different mesh (report approximation). Short
    // sleeves are inferred only when parsed bare arms reach the upper half
    // of the upper garment; unknown stays neutral long-sleeve geometry.
    private fun garmentCut(map: IntArray,w: Int,h: Int): Int {
        if(map.count { it==5 || it==7 } >= maxOf(20,w*h/200)) return Color.GREEN
        var y0=h;var y1=-1;var top=0
        for(y in 0 until h) for(x in 0 until w) if(map[y*w+x]==4) {
            y0=minOf(y0,y);y1=maxOf(y1,y);top++
        }
        if(top<20 || y1<=y0) return Color.BLUE
        var arm=0
        for(y in y0..(y0+(y1-y0)/2))for(x in 0 until w)if(map[y*w+x] in 14..15)arm++
        return if(arm>maxOf(8,top/14)) Color.RED else Color.BLUE
    }

    /** Sample full-resolution photograph pixels using the semantic mask.
     * Gaps only receive measured region colour, never background or skin
     * stamped onto clothing. Missing observations remain transparent. */
    private fun fillTile(atlas: Bitmap,row: Int,slot: Int,px: IntArray,pw: Int,ph: Int,
                         map: IntArray,w: Int,h: Int,group: Set<Int>,swatch: Boolean=false,silhouette: Boolean=false): Boolean {
        var x0=w;var y0=h;var x1=-1;var y1=-1;var r=0L;var g=0L;var b=0L;var count=0
        fun sample(x: Int,y: Int): Int = px[y.coerceIn(0,ph-1)*pw+x.coerceIn(0,pw-1)]
        for(y in 0 until h)for(x in 0 until w)if(map[y*w+x] in group) {
            x0=minOf(x0,x);x1=maxOf(x1,x);y0=minOf(y0,y);y1=maxOf(y1,y)
            val c=sample(((x+.5f)/w*pw).toInt(),((y+.5f)/h*ph).toInt())
            r+=Color.red(c);g+=Color.green(c);b+=Color.blue(c);count++
        }
        if(count<maxOf(20,w*h/(if(swatch) 1000 else 500)) || x1-x0<3 || y1-y0<3)return false
        val fill=Color.rgb((r/count).toInt(),(g/count).toInt(),(b/count).toInt())
        val tile=IntArray(TILE*TILE)
        for(y in 0 until TILE)for(x in 0 until TILE) {
            val mx=x0+(x.toFloat()/(TILE-1))*(x1-x0)
            val my=y0+(y.toFloat()/(TILE-1))*(y1-y0)
            tile[y*TILE+x]=if(!swatch && map[my.roundToInt()*w+mx.roundToInt()] in group)
                sample(((mx+.5f)/w*pw).toInt(),((my+.5f)/h*ph).toInt()) else if(silhouette) fill and 0x00ffffff else fill
        }
        atlas.setPixels(tile,0,TILE,slot*TILE,row*TILE,TILE,TILE)
        return true
    }

    override fun close() { closed.set(true);worker.shutdownNow() }
}
