package com.abrah.nightmare.bridge

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Build
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.net.InetAddress
import java.util.concurrent.Executors

/** First device-test interface. Explicit bilateral fingerprint verification;
 * no network listener or inference starts without user interaction. */
class AndroidBridgeActivity : Activity() {
    private lateinit var identity: AndroidBridgeIdentity
    private lateinit var status: TextView
    private lateinit var paired: TextView
    private lateinit var peerInput: EditText
    private lateinit var devices: LinearLayout
    private lateinit var fingerprint: TextView
    private var discovery: AndroidBridgeDiscovery?=null
    private var selectedWorker:java.net.InetSocketAddress?=null
    private val executor=Executors.newSingleThreadExecutor()
    private var generation=0
    private var visible=false
    private var renderCancellation:BridgeStreamSession.Cancellation?=null
    private var pendingOutput:java.io.File?=null
    private var pendingKind:BridgeGenerateJob.Kind?=null
    private var importing=false
    private var referencePng:ByteArray?=null
    private var autoCanvas=true
    private val approvalHandler=android.os.Handler(android.os.Looper.getMainLooper())
    private var approvalDialog:AlertDialog?=null
    private var approvalToken:Long?=null
    private fun message(s:String) { status.text=s }
    private fun safe(action:()->Unit) {
        try { action() } catch(e:Exception) { message(e.message ?: e.javaClass.simpleName) }
    }
    private fun showPair() {
        paired.text=if(identity.pairedPin()==null) "No verified peer" else
            "Verified peer: "+BridgePairing.format(identity.pairedPin()!!)
    }
    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        identity=AndroidBridgeIdentity(this)
        val root=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            val p=(16*resources.displayMetrics.density).toInt()
            setPadding(p,p,p,p)
        }
        fun label(s:String)=TextView(this).apply { text=s; textSize=16f; root.addView(this) }
        fun button(s:String, action:()->Unit) {
            root.addView(Button(this).apply { text=s;setOnClickListener { safe(action) } })
        }
        label("Nightmare Duo • Local device bridge")
        label("Pair both devices by copying the complete fingerprint directly from the other device's screen. Never use a fingerprint supplied by a discovered network service.")
        fingerprint=label("Creating local device identity…").apply { setTextIsSelectable(true) }
        paired=label("")
        status=label("No network session active.")
        peerInput=EditText(this).apply {
            hint="Other device's 64-character fingerprint"
            setSingleLine(true)
            root.addView(this)
        }
        button("Confirm verified peer") {
            val pin=peerInput.text.toString().trim()
            BridgePairing.parse(pin)
            AlertDialog.Builder(this)
                .setTitle("Verify the entire fingerprint")
                .setMessage("Compare this value directly with the other device's own screen:\n\n"+pin+"\n\nConfirm only if every character matches.")
                .setNegativeButton("Cancel",null)
                .setPositiveButton("I verified the full fingerprint") { _,_ -> safe {
                    stopSession();stopWorker();AndroidBridgeSession.disable()
                    identity.confirmPeer(pin,pin)
                    peerInput.text.clear();showPair();message("Peer saved. Confirm this device on the other device too.")
                }}.show()
        }
        button("Forget peer / disconnect") {
            stopSession();stopWorker();AndroidBridgeSession.disable();identity.forgetPeer();showPair();message("Peer removed.")
        }
        label("Tablet: enable worker; it can remain active after leaving this screen. Phone: discover and select the tablet.")
        button("Enable local worker") {
            require(identity.pairedPin()!=null) { "Pair both devices first" }
            val addresses=localAddresses()
            require(addresses.isNotEmpty()) { "Connect to a local Wi-Fi or Ethernet network first" }
            if(addresses.size==1)startWorker(addresses.first())
            else AlertDialog.Builder(this).setTitle("Choose local interface")
                .setItems(addresses.map{it.hostAddress ?: ""}.toTypedArray()) { _,i -> safe { startWorker(addresses[i]) } }.show()
        }
        button("Discover local workers") {
            require(identity.pairedPin()!=null) { "Pair both devices first" }
            stopSession()
            val d=AndroidBridgeDiscovery(this);discovery=d
            d.discover({ names ->
                devices.removeAllViews()
                for(name in names) devices.addView(Button(this).apply {
                    text=name;setOnClickListener { safe {
                        d.resolve(name) { address ->
                            if(address==null)message("Unable to resolve selected worker")
                            else query(address)
                        }
                    } }
                })
            },::message)
        }
        button("Stop connection / discovery") { stopSession();stopWorker();AndroidBridgeSession.disable();message("Stopped.") }
        button("Refresh worker status") { message(AndroidBridgeService.status) }
        button("Enable tablet pose offload") {
            val address=requireNotNull(selectedWorker) { "Discover and select your paired worker first" }
            AlertDialog.Builder(this).setTitle("Send pose reference frames to paired tablet?")
                .setMessage("During dynamic pose tracking, eligible frames will be sent only to the paired tablet over encrypted Wi-Fi. Local tracking remains the fallback. No model files are transferred.")
                .setNegativeButton("Cancel",null)
                .setPositiveButton("Enable") { _,_ -> safe {
                    AndroidBridgeSession.enable(this,address)
                    message("Pose offload enabled for this app session. Leave this screen to run tracking.")
                }}.show()
        }
        button("Disable tablet pose offload") { AndroidBridgeSession.disable();message("Pose offload disabled.") }
        button("Test parallel phone + tablet processing") {
            val address=requireNotNull(selectedWorker) { "Discover and select your paired worker first" }
            testResize(address)
        }
        label("Experimental remote generation")
        button("Arm tablet for individual generation requests") {
            require(AndroidBridgeService.running) { "Enable the local worker first" }
            AndroidGenerationApproval.arm()
            message("Individual approvals enabled. Keep this screen open to review requests.")
        }
        button("Allow up to 3 paired-phone renders for 30 minutes") {
            require(AndroidBridgeService.running) { "Enable the local worker first" }
            val peer=requireNotNull(identity.pairedPin()) { "Pair both devices first" }
            AlertDialog.Builder(this)
                .setTitle("Enable a limited automatic generation session?")
                .setMessage("Allow this verified phone to submit up to three supported image or video jobs over encrypted local Wi-Fi without approving each job on the tablet. New jobs are blocked after 30 minutes, three accepted requests, disarming or stopping the worker. An accepted render can finish after expiry. No model uploads, arbitrary code or permanent permission.")
                .setNegativeButton("Cancel",null)
                .setPositiveButton("Enable limited session"){_,_->safe {
                    require(AndroidBridgeService.running && identity.pairedPin()?.contentEquals(peer)==true)
                    AndroidGenerationApproval.armSession(peer)
                    message("Automatic generation session enabled: up to 3 accepted jobs / 30 minutes. Stop worker or disarm to revoke new jobs.")
                }}.show()
        }
        button("Disarm generation approvals") {
            AndroidGenerationApproval.disarm();message("Generation approvals disabled.")
        }
        button("Choose video reference image") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("image/*")
                .addCategory(Intent.CATEGORY_OPENABLE),4912)
        }
        button("Clear video reference") { referencePng=null;message("Reference cleared.") }
        root.addView(android.widget.CheckBox(this).apply {
            text="Automatically add verified result to canvas"
            isChecked=autoCanvas
            setOnCheckedChangeListener{_,checked->autoCanvas=checked}
        })
        button("Submit remote generation job") {
            val address=requireNotNull(selectedWorker) { "Discover and select your paired worker first" }
            generationDialog(address)
        }
        button("Cancel remote generation") {
            renderCancellation?.close();message("Cancellation requested.")
        }
        button("Import verified result") { importResult() }
        button("Add verified result to canvas") { queueCanvasResult() }
        button("Discard verified result") { check(!importing){"Import in progress"};pendingOutput?.delete();pendingOutput=null;pendingKind=null;message("Result discarded.") }
        devices=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL;root.addView(this) }
        label("Experimental: remote text-to-image and Wan text-to-video require individual tablet approval and exact model/runtime fingerprints. No model uploads.")
        setContentView(ScrollView(this).apply { addView(root) })
        safe { fingerprint.text="This device: "+identity.fingerprint();showPair() }
    }
    private fun localAddresses():List<InetAddress> {
        val cm=getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        return cm.allNetworks.flatMap { n ->
            val caps=cm.getNetworkCapabilities(n)
            if(caps==null || !(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) emptyList()
            else cm.getLinkProperties(n)?.linkAddresses?.map{it.address}.orEmpty()
        }.filter { it is java.net.Inet4Address && it.isSiteLocalAddress }.distinct()
    }
    private fun startWorker(address:InetAddress) {
        stopSession()
        val intent=Intent(this,AndroidBridgeService::class.java).setAction(AndroidBridgeService.ACTION_START)
            .putExtra(AndroidBridgeService.EXTRA_ADDRESS,address.hostAddress)
        if(Build.VERSION.SDK_INT>=26)startForegroundService(intent) else startService(intent)
        message("Worker starting. Use Refresh worker status or the stop notification.")
    }
    private fun stopWorker() {
        AndroidGenerationApproval.disarm()
        stopService(Intent(this,AndroidBridgeService::class.java))
    }
    private fun testResize(address:java.net.InetSocketAddress) {
        val epoch=++generation
        message("Running independent local and paired-tablet image tasks…")
        executor.submit {
            val result=runCatching {
                val png=java.io.ByteArrayOutputStream()
                val bitmap=android.graphics.Bitmap.createBitmap(16,16,android.graphics.Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(android.graphics.Color.rgb(42,100,180))
                    check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,png))
                } finally { bitmap.recycle() }
                val start=System.nanoTime()
                val request=BridgeImageResize.Request(64,64,png.toByteArray())
                val adapter=BridgeImageResize.descriptor
                val stages=listOf("local","remote").map { id ->
                    PipelinePlanner.Stage(id,PipelinePlanner.Kind.IMAGE_ENCODE,emptySet(),adapter,64,16384,
                        mapOf("phone" to 1.0,"tablet" to 1.0))
                }
                val plan=listOf(PipelinePlanner.Assignment("local","phone",0.0,1.0),
                    PipelinePlanner.Assignment("remote","tablet",0.0,1.0))
                val done=ParallelPipelineExecutor.execute(stages,plan) { _,device,_ ->
                    val output=if(device=="tablet") AndroidBridgeController(identity).resize(address,request)
                        else AndroidImageResizeAdapter.execute(BridgeImageResize.encode(request))
                    val decoded=requireNotNull(android.graphics.BitmapFactory.decodeByteArray(output,0,output.size))
                    try {
                        check(decoded.width==64 && decoded.height==64)
                        check(decoded.getPixel(32,32)==android.graphics.Color.rgb(42,100,180))
                    } finally { decoded.recycle() }
                    ParallelPipelineExecutor.Artifact(output)
                }
                check(done.size==2)
                (System.nanoTime()-start)/1000000L
            }
            runOnUiThread {
                if(!visible || epoch!=generation)return@runOnUiThread
                message(result.fold({ "Two-device CPU resize results verified: 16×16 → 64×64, combined "+it+" ms including transport." },
                    { "Parallel processing failed: "+(it.message ?: it.javaClass.simpleName) }))
            }
        }
    }
    private fun query(address:java.net.InetSocketAddress) {
        val epoch=++generation
        message("Verifying paired worker…")
        executor.submit {
            val result=runCatching { AndroidBridgeController(identity).query(address) }
            runOnUiThread {
                if(!visible || epoch!=generation)return@runOnUiThread
                message(result.fold({ s ->
                    selectedWorker=address
                    "Verified encrypted connection. Available RAM: "+s.availableMiB+" MiB / "+s.totalMiB+
                    " MiB; free storage: "+s.freeStorageMiB+" MiB; thermal ready: "+s.thermalReady+
                    "; registered processing adapters: "+s.adapters.size
                }, { e -> "Connection failed: "+(e.message ?: e.javaClass.simpleName) }))
            }
        }
    }
    private fun stopSession() {
        generation++
        renderCancellation?.close();renderCancellation=null
        discovery?.close();discovery=null
        selectedWorker=null
        devices.removeAllViews()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
    override fun onStart() { super.onStart();visible=true;approvalHandler.post(approvalPoll);if(AndroidBridgeService.running)message(AndroidBridgeService.status) }
    override fun onStop() {
        visible=false;approvalHandler.removeCallbacks(approvalPoll)
        approvalDialog?.dismiss();approvalDialog=null;approvalToken=null
        AndroidGenerationApproval.leaveScreen()
        // The document picker may temporarily cover this activity during import.
        stopSession();super.onStop()
    }
    override fun onDestroy() { executor.shutdownNow();super.onDestroy() }
    private val approvalPoll=object:Runnable {
        override fun run() {
            if(!visible)return
            val pending=AndroidGenerationApproval.queue.current()
            if(pending==null && approvalDialog!=null) {
                approvalDialog?.dismiss();approvalDialog=null;approvalToken=null
            } else if(pending!=null && pending.token!=approvalToken) {
                approvalDialog?.dismiss();approvalToken=pending.token
                val r=pending.request
                val preview=r.referencePng?.let { png ->
                    val options=android.graphics.BitmapFactory.Options().apply{inSampleSize=4}
                    android.graphics.BitmapFactory.decodeByteArray(png,0,png.size,options)?.let{ bitmap ->
                        android.widget.ImageView(this@AndroidBridgeActivity).apply{setImageBitmap(bitmap);adjustViewBounds=true;maxHeight=400}
                    }
                }
                val builder=AlertDialog.Builder(this@AndroidBridgeActivity)
                    .setTitle("Approve paired generation job?")
                    .setMessage("Peer: "+pending.peer+"\nModel: "+r.modelId+"\nFingerprint: "+r.fingerprint+
                        "\nType: "+r.kind+"\nSize: "+r.width+" × "+r.height+"\nSteps: "+r.steps+
                        "\nSeconds: "+r.seconds+"\nSeed: "+r.seed+"\nPrompt: "+r.prompt+"\nNegative: "+r.negative+
                        (r.referencePng?.let{"\nReference SHA-256: "+BridgePairing.format(BridgeWire.digest(it))} ?: ""))
                    .setPositiveButton("Approve once"){_,_->AndroidGenerationApproval.queue.decide(pending.token,true)}
                    .setNegativeButton("Deny"){_,_->AndroidGenerationApproval.queue.decide(pending.token,false)}
                    .setOnCancelListener{AndroidGenerationApproval.queue.decide(pending.token,false)}
                if(preview!=null)builder.setView(preview)
                approvalDialog=builder.show()
            }
            approvalHandler.postDelayed(this,500)
        }
    }
    private fun generationDialog(address:java.net.InetSocketAddress) {
        val layout=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
        fun field(hint:String,value:String=""):EditText=EditText(this).apply{
            this.hint=hint;setText(value);layout.addView(this)
        }
        val kind=android.widget.Spinner(this).apply {
            adapter=android.widget.ArrayAdapter(this@AndroidBridgeActivity,android.R.layout.simple_spinner_dropdown_item,listOf("Text to image","Wan text to video","Wan image to video"))
            layout.addView(this)
        }
        val model=field("Exact installed model ID")
        val hash=field("64-character model/runtime fingerprint")
        val prompt=field("Prompt")
        val negative=field("Negative prompt")
        val seed=field("Seed","42")
        val width=field("Width","512");val height=field("Height","512")
        val steps=field("Steps","4");val seconds=field("Video seconds","1")
        AlertDialog.Builder(this).setTitle("Remote generation job")
            .setView(ScrollView(this).apply{addView(layout)})
            .setNegativeButton("Cancel",null)
            .setPositiveButton("Submit"){_,_->safe {
                val type=if(kind.selectedItemPosition==0)BridgeGenerateJob.Kind.IMAGE else BridgeGenerateJob.Kind.VIDEO
                val r=BridgeGenerateJob.Request(type,model.text.toString().trim(),hash.text.toString().trim(),
                    prompt.text.toString(),negative.text.toString(),seed.text.toString().toLong(),
                    width.text.toString().toInt(),height.text.toString().toInt(),steps.text.toString().toInt(),
                    if(type==BridgeGenerateJob.Kind.IMAGE)0 else seconds.text.toString().toInt(),
                    if(kind.selectedItemPosition==2)requireNotNull(referencePng){"Choose a reference image first"}.copyOf() else null)
                BridgeGenerateJob.encode(r)
                submitGeneration(address,r)
            }}.show()
    }
    private fun submitGeneration(address:java.net.InetSocketAddress,request:BridgeGenerateJob.Request) {
        check(renderCancellation==null){"A remote generation job is already active"}
        check(pendingOutput==null && !importing){"Import or discard the previous verified result first"}
        val signal=BridgeStreamSession.Cancellation()
        renderCancellation=signal
        val epoch=++generation
        message("Submitting encrypted generation request…")
        executor.submit {
            val result=runCatching {
                val dir=java.io.File(cacheDir,"duo-received").apply{mkdirs()}
                AndroidBridgeController(identity).generate(address,request,dir,signal){phase->
                    runOnUiThread{if(visible && epoch==generation)message(phase)}
                }
            }
            runOnUiThread {
                if(epoch!=generation || !visible || signal.cancelled) {
                    result.getOrNull()?.delete()
                    if(renderCancellation===signal)renderCancellation=null
                    if(visible && epoch==generation)message("Generation cancelled.")
                    return@runOnUiThread
                }
                renderCancellation=null
                result.fold({file->
                    pendingOutput=file;pendingKind=request.kind
                    message("Verified result ready: "+file.length()+" bytes.")
                    if(autoCanvas)queueCanvasResult()
                },{e->message("Remote generation failed: "+(e.message ?: e.javaClass.simpleName))})
            }
        }
    }
    private fun queueCanvasResult() {
        check(!importing){"Import in progress"}
        val file=requireNotNull(pendingOutput){"No verified result available"}
        val kind=requireNotNull(pendingKind)
        importing=true
        message("Copying verified media to canvas inbox…")
        executor.submit {
            val result=runCatching{BridgeCanvasInbox.enqueue(applicationContext,file,kind)}
            runOnUiThread {
                importing=false
                result.fold({
                    message("Added to canvas inbox. Return to Nightmare canvas to open the media source.")
                },{message("Canvas import failed; verified source retained: "+it.message)})
            }
        }
    }
    private fun importResult() {
        check(!importing){"Import in progress"}
        val file=requireNotNull(pendingOutput){"No verified result available"}
        require(file.isFile)
        val kind=requireNotNull(pendingKind)
        val mime=if(kind==BridgeGenerateJob.Kind.IMAGE)"image/png" else "video/mp4"
        val name="Nightmare-Duo-"+System.currentTimeMillis()+if(kind==BridgeGenerateJob.Kind.IMAGE)".png" else ".mp4"
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).setType(mime)
            .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE,name),4911)
    }
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode==4912 && resultCode==RESULT_OK) {
            val uri=data?.data ?: return
            message("Reading selected image…")
            executor.submit {
                val result=runCatching {
                    val source=java.io.ByteArrayOutputStream()
                    requireNotNull(contentResolver.openInputStream(uri)).use{input->
                        val buffer=ByteArray(256*1024);var total=0
                        while(true){val n=input.read(buffer);if(n<0)break;total+=n;require(total<=BridgeImageResize.MAX_ENCODED);source.write(buffer,0,n)}
                    }
                    val bytes=source.toByteArray()
                    val bounds=android.graphics.BitmapFactory.Options().apply{inJustDecodeBounds=true}
                    android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
                    require(BridgeImageResize.validSize(bounds.outWidth,bounds.outHeight))
                    val image=requireNotNull(android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.size))
                    try {
                        val png=java.io.ByteArrayOutputStream();check(image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,png))
                        png.toByteArray().also{require(it.size<=BridgeImageResize.MAX_ENCODED)}
                    } finally {image.recycle()}
                }
                runOnUiThread{result.fold({referencePng=it;message("Reference ready. Discover the paired worker, then choose Wan image to video.")},{message("Reference rejected: "+it.message)})}
            }
            return
        }
        if(requestCode!=4911 || resultCode!=RESULT_OK)return
        val uri=data?.data ?: return
        val file=pendingOutput ?: return
        importing=true
        executor.submit {
            val saved=runCatching {
                val out=requireNotNull(contentResolver.openOutputStream(uri,"w"))
                out.use{dest->file.inputStream().use{it.copyTo(dest,256*1024)}}
            }
            runOnUiThread {
                importing=false
                saved.fold({
                    file.delete();pendingOutput=null;pendingKind=null
                    message("Verified remote result imported to selected destination.")
                },{message("Import failed; verified source retained: "+it.message)})
            }
        }
    }

}
