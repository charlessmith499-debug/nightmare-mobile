package com.abrah.nightmare.bridge

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.os.Looper
import androidx.compose.runtime.*
import java.io.Closeable
import java.io.IOException
import java.net.*
import java.util.UUID
import kotlinx.coroutines.*

internal enum class Route(val label:String) {
    WIFI("Wi-Fi Direct"), BT("Bluetooth"), USB("USB-C cable"), NETWORK("USB networking or LAN")
}

/** Owned by the ViewModel. Discovery and connection setup are opt-in. Neither the radio
 * host nor the USB host acquires any workspace authority from that transport role. */
@SuppressLint("MissingPermission")
internal class DirectConnections(
    private val app:Context,
    private val scope:CoroutineScope,
    private val identity:AndroidBridgeIdentity,
    private val ready:(StudioLink)->Unit
) {
    var route by mutableStateOf<Route?>(null)
        private set
    var trustedLocal by mutableStateOf(false)
    var message by mutableStateOf("")
    var options by mutableStateOf(listOf<Pair<String,()->Unit>>())
        private set
    var comparison by mutableStateOf("")
        private set
    var host by mutableStateOf("")
    var live by mutableStateOf(false)
        private set
    // Bounded local report, retained after Stop. Never include keys or pairing codes.
    var connectionReport by mutableStateOf("")
        private set
    private fun record(detail:String) {
        val line=java.text.SimpleDateFormat("HH:mm:ss.SSS",java.util.Locale.US).format(java.util.Date())+" "+detail.take(1400)
        connectionReport=(connectionReport.lineSequence().filter{it.isNotBlank()}.toList()+line)
            .takeLast(48).joinToString("\n")
        android.util.Log.i("StudioBridge",line)
    }
    private fun errorChain(error:Throwable):String =
        generateSequence(error){it.cause}.take(6).joinToString(" / "){it.javaClass.simpleName+": "+(it.message ?: "")}
    private val approvals=BridgeApproval()
    private var pendingPeer:String?=null
    private var pendingCode=""
    private var job:Job?=null
    private var p2p:WifiP2pManager.Channel?=null
    private var group:Pair<InetAddress,Boolean>?=null
    private var createdGroup=false
    private var bluetooth:BluetoothDevice?=null
    private var selected=false
    private var lan:Pair<InetAddress,Boolean>?=null
    private val service=UUID.fromString("a736f564-e91f-4afd-88c3-851aa23d99d6")
    private class Resources:Closeable {
        private val items=mutableListOf<Closeable>()
        private var closed=false
        @Synchronized fun track(item:Closeable) {
            if(closed){item.close();throw IOException("Stopped")}
            items.add(item)
        }
        @Synchronized override fun close() {
            closed=true
            items.asReversed().forEach{runCatching{it.close()}}
            items.clear()
        }
    }
    private var attempt:Resources?=null
    private var session:StudioLink?=null
    fun approve(){
        val peer=pendingPeer ?: return
        if(comparison.isNotEmpty() && comparison==pendingCode)approvals.approve(peer,pendingCode)
    }

    fun start(kind:Route) {
        if(job!=null)return
        val localMode=trustedLocal
        route=kind
        message="Starting "+kind.label
        connectionReport=""
        val version=runCatching{app.packageManager.getPackageInfo(app.packageName,0).versionName}.getOrNull()
        record("App $version | ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} | Android API ${android.os.Build.VERSION.SDK_INT} | ${kind.label}")
        job=scope.launch(start=CoroutineStart.LAZY) {
            try {
                val self=withContext(Dispatchers.IO){identity.fingerprint()}
                record("Local Keystore identity loaded")
                var failures=0
                var tls12=false
                while(isActive) {
                    val res=Resources()
                    attempt=res
                    var phase="transport"
                    var role="unknown"
                    record("Connection attempt ${failures+1}; mode=${if(localMode) "authenticated plaintext" else if(tls12) "TLS 1.2" else "TLS"}")
                    try {
                        val (raw,client)=when(kind) {
                            Route.WIFI -> wifi(res)
                            Route.BT -> bluetooth(res)
                            Route.USB -> {
                                message="Connect both unlocked devices with a USB-C data cable. Select USB-C cable on both."
                                withContext(Dispatchers.IO) {
                                    StudioUsb(app).open({ devices ->
                                        withContext(Dispatchers.Main) {
                                            message="Select the other Android device to start accessory mode"
                                            val choice=CompletableDeferred<Int>()
                                            options=devices.mapIndexed { i,d ->
                                                (d.productName ?: "USB device "+d.deviceId) to {choice.complete(i);Unit}
                                            }
                                            devices[choice.await()].also{options=emptyList()}
                                        }
                                    },{text->scope.launch { if(attempt===res)message=text }},res::track)
                                }
                            }
                            Route.NETWORK -> network(res)
                        }
                        res.track(raw)
                        role=if(client)"client" else "server"
                        record("Transport established; TLS role $role")
                        options=emptyList()
                        message="Checking the other Studio device"
                        phase="protocol hello"
                        val peer=withContext(Dispatchers.IO){BridgeWire.hello(raw,self)}
                        record("Protocol hello accepted")
                        val existing=session
                        val saved=identity.pairedPin()?.let(BridgePairing::format)
                        check(saved==null || saved==peer){"Different device. Stop and forget the previous pairing first."}
                        check(existing==null || existing.peer==peer){"Reconnect the original device"}
                        val code=BridgeWire.code(self,peer)
                        phase="approval"
                        if(!approvals.allowed(peer,code,saved)) {
                            pendingPeer=peer
                            pendingCode=code
                            comparison=code
                            message="Compare this code on both screens"
                            while(!approvals.allowed(peer,code,saved))delay(150)
                        }
                        comparison=""
                        pendingPeer=null
                        pendingCode=""
                        record("Peer approved locally; saved pairing=${saved!=null}")
                        phase="security mode agreement"
                        withContext(Dispatchers.IO){BridgeWire.agreeMode(raw,localMode)}
                        message="Authenticating approved device"
                        val pin=BridgePairing.parse(peer)
                        phase=if(localMode)"Local authentication" else "TLS authentication"
                        val auth=if(localMode)withContext(Dispatchers.IO){identity.localAuth(raw,client,pin)} else null
                        val transport=if(localMode)raw else withContext(Dispatchers.IO){
                            BridgeWire.secure(raw,client,identity.tls(pin),pin,tls12).also(res::track)
                        }
                        record(if(localMode)"Mutual identity verified; plaintext with session integrity" else "Mutual TLS verified")
                        phase="paired session setup"
                        val current=withContext(Dispatchers.IO) {
                            if(existing==null && saved==null)identity.confirmPeer(peer,code)
                            (existing ?: StudioLink(app,self,peer)).also { it.attach(transport,auth) }
                        }
                        session=current
                        live=true
                        failures=0
                        message=kind.label+if(localMode)" connected · Trusted local (not encrypted)" else " connected · Encrypted"
                        record("Studio session attached")
                        if(existing==null)ready(current)
                        while(current.live)delay(500)
                        record("Studio session disconnected")
                    } catch(e:CancellationException) { throw e }
                    catch(e:Exception) {
                        val detail=e.message ?: e.javaClass.simpleName
                        record("$phase [$role]: "+errorChain(e))
                        message="$phase: $detail"
                        // Preserve the exact approved fingerprint across transient retries.
                        // Never retry a mismatched protocol or failed certificate check.
                        val certificateFailure=generateSequence<Throwable>(e){it.cause}.any{it is java.security.cert.CertificateException || it is javax.net.ssl.SSLPeerUnverifiedException}
                        if(e is BridgeWire.ProtocolException || certificateFailure || e !is IOException)break
                        if(phase=="TLS authentication")tls12=true
                        failures++
                        if(failures>=3) {
                            message="$phase failed after $failures attempts: $detail. Stop and choose another connection."
                            break
                        }
                    } finally {
                        if(attempt===res) {
                            live=false
                            comparison=""
                            pendingPeer=null
                            pendingCode=""
                            options=emptyList()
                        }
                        withContext(NonCancellable+Dispatchers.IO){res.close()}
                    }
                    if(attempt!==res || !isActive)break
                    message="Reconnecting over "+kind.label+" (${failures}/3 retries)"
                    delay(1800)
                }
            } catch(e:CancellationException){throw e}
            catch(e:Exception){ message=e.message ?: "Connection failed";record("Connection setup: "+errorChain(e)) }
        }.also{it.start()}
    }

    fun stop() {
        if(route!=null)record("Stopped locally")
        job?.cancel()
        job=null
        approvals.clear()
        pendingPeer=null
        pendingCode=""
        val old=attempt
        attempt=null
        val oldLink=session
        session=null
        kotlin.concurrent.thread(isDaemon=true){old?.close();oldLink?.close()}
        p2p?.let { channel ->
            runCatching {
                val manager=app.getSystemService(WifiP2pManager::class.java)
                manager.stopPeerDiscovery(channel,null)
                if(createdGroup || group!=null)manager.removeGroup(channel,null)
            }
            channel.close()
        }
        p2p=null
        group=null
        createdGroup=false
        selected=false
        lan=null
        bluetooth=null
        options=emptyList()
        comparison=""
        message=""
        route=null
        live=false
    }

    private suspend fun tcp(endpoint:Pair<InetAddress,Boolean>,res:Resources):Pair<Socket,Boolean> {
        val (address,client)=endpoint
        val to=InetSocketAddress(address,41372)
        val wifi=route==Route.WIFI
        message=if(client)"Joining Studio at ${address.hostAddress}:41372" else "Preparing Studio listener at ${address.hostAddress}:41372"
        return withContext(Dispatchers.IO) {
            val socket=if(client) {
                // The Android group is often reported before the group owner has
                // bound its socket. Refusal is not a failed pairing. Keep this
                // rendezvous in the same group instead of restarting discovery.
                val deadline=android.os.SystemClock.elapsedRealtime()+if(wifi)45000L else 25000L
                var result:Socket?=null
                var last:IOException?=null
                while(result==null && android.os.SystemClock.elapsedRealtime()<deadline) {
                    ensureActive()
                    val candidate=Socket()
                    res.track(candidate)
                    try {
                        candidate.connect(to,2000)
                        result=candidate
                    } catch(e:IOException) {
                        last=e
                        candidate.close()
                        delay(750)
                    }
                }
                result ?: throw IOException("No Studio listener at ${address.hostAddress}:41372. Check that the other device displays Listening on that address.",last)
            } else {
                // On the owner Android may report the address before it is
                // assigned to an interface. Never bind to a different network.
                val deadline=android.os.SystemClock.elapsedRealtime()+20000L
                while(!address.isAnyLocalAddress && NetworkInterface.getByInetAddress(address)==null) {
                    ensureActive()
                    if(android.os.SystemClock.elapsedRealtime()>=deadline)
                        throw IOException("Group owner address ${address.hostAddress} is not assigned locally")
                    delay(250)
                }
                ServerSocket().use {
                    res.track(it)
                    it.reuseAddress=true
                    it.bind(to)
                    it.soTimeout=60000
                    val shown=if(address.isAnyLocalAddress) privateAddresses().joinToString(", "){entry->entry.second.hostAddress.orEmpty()} else address.hostAddress.orEmpty()
                    withContext(Dispatchers.Main) {
                        if(attempt===res)message=if(shown.isBlank()) "Listening on port 41372; no private IPv4 detected yet. Connect both devices to the same hotspot or LAN and check this device's IP in Android settings."
                            else "Listening on $shown · port 41372; waiting for joining device"
                    }
                    val deadline=android.os.SystemClock.elapsedRealtime()+60000L
                    while(true) {
                        ensureActive()
                        val remaining=deadline-android.os.SystemClock.elapsedRealtime()
                        if(remaining<=0)throw SocketTimeoutException("No joining device reached port 41372")
                        it.soTimeout=remaining.toInt()
                        val incoming=it.accept()
                        // The manual wildcard listener is explicit opt-in and only serves private peers.
                        // Mutual pinned TLS and explicit first pairing remain mandatory.
                        if(!address.isAnyLocalAddress || incoming.inetAddress.isSiteLocalAddress) {
                            res.track(incoming)
                            return@use incoming
                        }
                        incoming.close()
                    }
                    @Suppress("UNREACHABLE_CODE")
                    error("Listener stopped")
                }
            }
            socket.tcpNoDelay=true
            socket to client
        }
    }
    private fun privateAddresses():List<Pair<String,InetAddress>> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().flatMap { n ->
            n.inetAddresses.toList().filter{it.isSiteLocalAddress && it is Inet4Address}.map{n.name to it}
        }
    }.getOrDefault(emptyList())

    private fun enteredAddress():InetAddress? {
        val parts=host.trim().split('.')
        if(parts.size!=4 || parts.any{it.isEmpty() || it.length>3 || !it.all(Char::isDigit) || (it.toIntOrNull() ?: -1) !in 0..255})return null
        return runCatching{InetAddress.getByAddress(parts.map{it.toInt().toByte()}.toByteArray())}.getOrNull()?.takeIf{it.isSiteLocalAddress}
    }

    private suspend fun network(res:Resources):Pair<Socket,Boolean> {
        if(lan==null) {
            // Always make listener and join choices available, even when Android
            // interface enumeration returns no private addresses.
            message="Connect both devices to the same hotspot, Wi-Fi network or USB network. On one device select Listen; on the other enter its private IPv4 address and select Join."
            val basic=listOf<Pair<String,()->Unit>>(
                "Listen on this device (automatic)" to {lan=InetAddress.getByAddress(byteArrayOf(0,0,0,0)) to false},
                "Listen on entered address" to {
                    val ip=enteredAddress()
                    if(ip!=null)lan=ip to false else message="Enter this device's private IPv4 address first."
                },
                "Join address" to {
                    val ip=enteredAddress()
                    if(ip!=null)lan=ip to true else message="Enter the listening device's private IPv4 address."
                }
            )
            options=basic
            val addresses=withContext(Dispatchers.IO){privateAddresses()}
            if(lan==null)options=basic+addresses.map { (name,address) ->
                "Listen · $name ${address.hostAddress}" to {lan=address to false}
            }
            while(lan==null)delay(200)
            options=emptyList()
        }
        return tcp(requireNotNull(lan),res)
    }
    private suspend fun bluetooth(res:Resources):Pair<Socket,Boolean> {
        val adapter=checkNotNull(app.getSystemService(BluetoothManager::class.java)?.adapter){"Bluetooth unavailable"}
        check(adapter.isEnabled){"Turn on Bluetooth and try again"}
        if(!selected) {
            message="Pair in Android Bluetooth settings first. Tap Wait on one device and choose its name on the other."
            options=listOf("Wait for paired device" to {selected=true})+
                adapter.bondedDevices.map { d -> (d.name ?: d.address) to {bluetooth=d;selected=true} }
            while(!selected)delay(200)
            options=emptyList()
        }
        val peer=bluetooth
        message=if(peer==null)"Waiting for Bluetooth connection" else "Connecting over Bluetooth"
        return withContext(Dispatchers.IO) {
            val bt=if(peer==null)adapter.listenUsingRfcommWithServiceRecord("H3 Studio",service).use {
                res.track(it)
                it.accept().also(res::track)
            } else peer.createRfcommSocketToServiceRecord(service).apply {
                res.track(this)
                connect()
            }
            check(bt.remoteDevice.bondState==BluetoothDevice.BOND_BONDED)
            BridgeWire.adapt(bt.inputStream,bt.outputStream,bt) to (peer!=null)
        }
    }
    private suspend fun wifi(res:Resources):Pair<Socket,Boolean> {
        val manager=checkNotNull(app.getSystemService(WifiP2pManager::class.java)){"Wi-Fi Direct unavailable"}
        val channel=p2p ?: checkNotNull(manager.initialize(app,Looper.getMainLooper(),null)).also{p2p=it}
        fun action(success:String)=object:WifiP2pManager.ActionListener {
            override fun onSuccess(){if(attempt===res)message=success}
            override fun onFailure(reason:Int) {
                if(attempt===res)message="Wi-Fi Direct unavailable ($reason). Check Wi-Fi, Nearby devices and Location."
            }
        }
        group=null
        var count=0
        var invitationPending=false
        var invitationStarted=0L
        message="Looking for a Wi-Fi Direct group"
        while(group==null) {
            manager.requestConnectionInfo(channel) { info ->
                if(attempt!==res)return@requestConnectionInfo
                val address=info.groupOwnerAddress
                if(info.groupFormed && address!=null)group=address to !info.isGroupOwner
            }
            delay(450)
            if(group!=null)break
            if(invitationPending && android.os.SystemClock.elapsedRealtime()-invitationStarted>45000L) {
                manager.cancelConnect(channel,null)
                error("Wi-Fi invitation did not form a group. Stop on both devices and select the other device on one screen only.")
            }
            if(count++%20==0 && !invitationPending) {
                manager.discoverPeers(channel,action("Select Wi-Fi Direct on both. Tap the other device on one screen and accept the Android invitation."))
            }
            manager.requestPeers(channel) { peers ->
                if(attempt!==res || group!=null || invitationPending)return@requestPeers
                options=peers.deviceList.map { d ->
                    d.deviceName.ifBlank{d.deviceAddress} to {
                        if(!invitationPending && group==null && attempt===res) {
                            invitationPending=true
                            invitationStarted=android.os.SystemClock.elapsedRealtime()
                            options=emptyList()
                            val config=WifiP2pConfig().apply{deviceAddress=d.deviceAddress}
                            createdGroup=true
                            manager.connect(channel,config,object:WifiP2pManager.ActionListener {
                                override fun onSuccess(){if(attempt===res)message="Accept the Android invitation on the other device"}
                                override fun onFailure(reason:Int){if(attempt===res){invitationPending=false;message="Invitation failed ($reason); select the device again"}}
                            })
                        }
                    }
                }
            }
            delay(1250)
        }
        if(count>0)createdGroup=true
        options=emptyList()
        return tcp(requireNotNull(group),res)
    }
}
