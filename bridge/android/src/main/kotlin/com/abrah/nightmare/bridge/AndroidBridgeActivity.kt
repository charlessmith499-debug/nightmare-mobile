package com.abrah.nightmare.bridge

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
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
    private var worker: AndroidBridgeWorker?=null
    private val executor=Executors.newSingleThreadExecutor()
    private var generation=0
    private var visible=false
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
                    stopSession()
                    identity.confirmPeer(pin,pin)
                    peerInput.text.clear();showPair();message("Peer saved. Confirm this device on the other device too.")
                }}.show()
        }
        button("Forget peer / disconnect") {
            stopSession();identity.forgetPeer();showPair();message("Peer removed.")
        }
        label("Tablet: enable worker while this screen remains open. Phone: discover the tablet and select it to verify the encrypted connection.")
        button("Enable worker (connection test only)") {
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
        button("Stop connection / discovery") { stopSession();message("Stopped.") }
        devices=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL;root.addView(this) }
        label("Experimental: connection and capability reporting only. No remote AI execution or model uploads.")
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
        val w=AndroidBridgeWorker(this)
        worker=w
        try {
            val pin=requireNotNull(identity.pairedPin())
            val port=w.start(address,0,identity.tls(),pin,256L,emptyList())
            val d=AndroidBridgeDiscovery(this);discovery=d
            d.advertise(port,::message)
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            message("Worker enabled on "+address.hostAddress+". Keep this screen open.")
        } catch(e:Exception) { stopSession();throw e }
    }
    private fun query(address:java.net.InetSocketAddress) {
        val epoch=++generation
        message("Verifying paired worker…")
        executor.submit {
            val result=runCatching { AndroidBridgeController(identity).query(address) }
            runOnUiThread {
                if(!visible || epoch!=generation)return@runOnUiThread
                message(result.fold({ s ->
                    "Verified encrypted connection. Available RAM: "+s.availableMiB+" MiB / "+s.totalMiB+
                    " MiB; free storage: "+s.freeStorageMiB+" MiB; thermal ready: "+s.thermalReady+
                    "; registered AI adapters: "+s.adapters.size
                }, { e -> "Connection failed: "+(e.message ?: e.javaClass.simpleName) }))
            }
        }
    }
    private fun stopSession() {
        generation++
        discovery?.close();discovery=null
        worker?.close();worker=null
        devices.removeAllViews()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
    override fun onStart() { super.onStart();visible=true }
    override fun onStop() { visible=false;stopSession();super.onStop() }
    override fun onDestroy() { executor.shutdownNow();super.onDestroy() }
}
