package com.abrah.nightmare.npu

import android.content.Context
import android.graphics.*
import androidx.compose.runtime.mutableStateOf
import com.abrah.nightmare.*
import java.io.*
import java.security.MessageDigest
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONObject

/** Review is explicit and fail-closed. A planned state alone is never proof of an observation. */
internal object H3Review {
    val nextRun = java.util.concurrent.atomic.AtomicBoolean(false)
    data class Question(val title:String,val detail:String,val image:File?,val result:CompletableDeferred<Boolean>)
    data class Import(val choices:List<H3Sequence.Legacy>,val pose:Boolean,
                      val result:CompletableDeferred<H3Sequence.Plan> = CompletableDeferred())
    val pendingImport=mutableStateOf<Import?>(null)
    suspend fun resolve(master:String,manual:String?,count:Int,frames:Int,fps:Int,pose:Boolean):H3Sequence.Plan?{
        val choices=H3Sequence.legacy(master,manual,count,frames,fps)
        if(choices.isEmpty())return H3Sequence.resolve(master,manual,count,frames,fps)
        val pending=Import(choices,pose)
        synchronized(this){check(pendingImport.value==null);pendingImport.value=pending}
        try{return pending.result.await()}finally{pendingImport.value=null}
    }
    val question=mutableStateOf<Question?>(null)
    private suspend fun ask(title:String,detail:String,image:File?=null){
        val q=Question(title,detail,image,CompletableDeferred())
        synchronized(this){check(question.value==null);question.value=q}
        try { check(q.result.await()){"Review declined. Accepted prefix unchanged."} }
        finally { question.value=null }
    }
    fun hash(data:ByteArray)=MessageDigest.getInstance("SHA-256").digest(data).joinToString(""){"%02x".format(it)}
    fun hash(s:String)=hash(s.toByteArray())
    fun home(ctx:Context)=File(ctx.noBackupFilesDir,"h3-reviews")
    private var root:File?=null
    private var expected=""
    private var target=""
    private var wire=""
    private var request=""
    private var sequence=0
    @Volatile private var holds=""
    private var began=0L
    @Synchronized fun power(reason:String){
        if(root!=null && reason!=holds){
            holds=reason
            runCatching { event("HOLD CHANGE: $reason") }
        }
    }
    private var current:H3Sequence.Plan?=null
    @Synchronized fun finishForPlan(plan:H3Sequence.Plan){
        if(current===plan){
            current=null
            runCatching { event("END wall_ms="+(android.os.SystemClock.elapsedRealtime()-began)) }
            root=null;target=""
        }
    }
    @Synchronized fun event(message:String){
        val dir=root?:return
        val now=System.currentTimeMillis()
        RenderCheckpoint.atomic(File(dir,"%06d.txt".format(java.util.Locale.ROOT,++sequence)),"utc_ms=$now elapsed_ms=${android.os.SystemClock.elapsedRealtime()-began} $message")
    }
    suspend fun preflight(ctx:Context,key:String,plan:H3Sequence.Plan,prompts:List<String>,roles:List<String>,
                          refs:List<Ops.AvReference>,seed:Long,strategy:String,audio:String?,negative:String,settings:String){
        val dir=File(home(ctx),key+"/"+System.currentTimeMillis())
        check(dir.mkdirs())
        synchronized(this){current=plan;root=dir;sequence=0;target="";holds="";began=android.os.SystemClock.elapsedRealtime()}
        val hashes=refs.map { "${it.width}x${it.height} "+hash(it.rgb) }
        check(hashes.size==roles.size)
        val report=buildString{
            appendLine("Diagnostic ${BuildConfig.VERSION_NAME} key=$key ${H3Sequence.VERSION} ${plan.source}")
            appendLine("${plan.shots.size} shots, ${plan.total} unique frames @ ${plan.fps} fps. Test ${plan.range}.")
            appendLine("Only the selected range will run. First test shot has no verified prior endpoint. Confirm initial state and identities. Pose is guidance. Inspect identity photos for conflicting props.")
            if(plan.source==H3Sequence.Source.CONTROL702)appendLine("CONTROL ONLY. Shared narrative and static pose may repeat actions. Compare only a short range.")
            appendLine("Seed $seed $strategy | $settings | soundtrack=$audio")
            appendLine("Negative (wire field, effect unverified): $negative")
            appendLine("Native tokens, truncation and tensor activation unmeasured.")
            plan.shots.forEachIndexed { i,s ->
                if(i+1 !in plan.range)return@forEachIndexed
                val text=if(audio!=null)H3AudioPrompt.apply(prompts[i]) else prompts[i]
                val mapping=plan.indices(roles,i).mapIndexed { j,k->"Picture ${j+1}=${roles[k]} ${hashes[k]}" }
                appendLine("\nShot ${i+1} frames ${s.firstFrame}..${s.firstFrame+s.frames-1} seed=${H3ShotSeeds.seed(seed,i,strategy)}")
                appendLine("Planned ${s.before} -> ${s.after} event=${s.event} $mapping")
                appendLine("UTF8=${text.toByteArray().size} SHA256=${hash(text)}\n$text")
            }
            appendLine("Original input (private)\n${plan.original}")
        }
        event(report)
        ask("Check plan • ${plan.source} • test ${plan.range}",report.substringBefore("Original input (private)"))
        event("Preflight approved. No action accepted yet.")
    }
    @Synchronized fun dispatch(out:String,shot:Int,prompt:String,negative:String,seed:Long,start:ByteArray?,
                               roles:List<String>,audio:H3Soundtrack.Window?,retry:Boolean){
        target=out;expected=hash(prompt);wire=""
        request="shot=$shot retry=$retry seed=$seed roles=$roles start=${start?.let{hash(it)}} audio=${audio?.let{hash(it.pcmS16le)}} UTF8=${prompt.toByteArray().size} SHA256=$expected negative=$negative\n$prompt"
        event("DISPATCH $request")
    }
    @Synchronized fun serialized(out:String,json:String){
        if(out!=target || target.isEmpty())return
        val obj=JSONObject(json)
        val ordered=obj.optJSONArray("av_references")
        val refs=(0 until (ordered?.length()?:0)).map { i ->
            hash(android.util.Base64.decode(ordered!!.getJSONObject(i).getString("rgb8"),android.util.Base64.DEFAULT))
        }
        event("WIRE reference RGB hashes in order $refs")
        check(hash(obj.getString("prompt"))==expected){"Serialized H3 prompt changed"}
        wire=hash(json)
        obj.remove("image");obj.remove("reference_audio");obj.remove("av_references");obj.remove("ref_image")
        event("POST /video sha256=$wire (media omitted) $obj")
    }
    private fun sheet(raw:File,w:Int,h:Int,frames:Int):File {
        val tw=288
        val th=(tw*h/w).coerceIn(1,512)
        val sheet=Bitmap.createBitmap(tw*3,th*4,Bitmap.Config.ARGB_8888)
        val canvas=Canvas(sheet)
        val rgb=ByteArray(w*h*3)
        val pixels=IntArray(w*h)
        val frame=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
        try{
            RandomAccessFile(raw,"r").use { input ->
                check(input.length()==20L+frames.toLong()*rgb.size)
                for(i in 0..11){
                    input.seek(20L+(i*(frames-1)/11).toLong()*rgb.size)
                    input.readFully(rgb)
                    for(p in pixels.indices){
                        val j=3*p
                        pixels[p]=Color.rgb(rgb[j].toInt() and 255,rgb[j+1].toInt() and 255,rgb[j+2].toInt() and 255)
                    }
                    frame.setPixels(pixels,0,w,0,0,w,h)
                    val x=i%3*tw;val y=i/3*th
                    canvas.drawBitmap(frame,null,Rect(x,y,x+tw,y+th),Paint(Paint.FILTER_BITMAP_FLAG))
                }
            }
            val file=File(checkNotNull(root),"review-${System.nanoTime()}.jpg")
            file.outputStream().use { check(sheet.compress(Bitmap.CompressFormat.JPEG,93,it)) }
            return file
        }finally{sheet.recycle();frame.recycle()}
    }
    suspend fun approve(shot:H3Sequence.Shot,raw:File,w:Int,h:Int,elapsed:Long,dir:File,pi:Int){
        check(wire.isNotEmpty()){"Missing serialized request evidence"}
        val image=sheet(raw,w,h,shot.frames)
        val detail="${shot.action}\nExpected: ${shot.before} → ${shot.after}\nCheck movement, contacts, framing and endpoint. Reject if uncertain. These are 12 samples.\n$request"
        event("PENDING ${shot.number} serverMs=$elapsed ${image.name} $detail")
        try { ask("Review shot ${shot.number}",detail,image) }
        catch(e:Throwable){event("NOT ACCEPTED ${shot.number} ${e.javaClass.simpleName}");throw e}
        RenderCheckpoint.atomic(File(dir,"approval-$pi"),"${hash(shot.toString())}\n$wire\n$request")
        event("OWNER APPROVED ${shot.number}. Awaiting durable checkpoint.")
    }
    fun verify(dir:File,plan:H3Sequence.Plan,done:Int){
        repeat(done){i ->
            val shot=plan.shots[plan.range.first-1+i]
            val receipt=File(dir,"approval-$i")
            check(receipt.isFile && receipt.useLines { it.firstOrNull()==hash(shot.toString()) }){"Approval missing for shot ${shot.number}"}
        }
        event("Verified prefix $done")
    }
}
