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
    var message by mutableStateOf("")
    var options by mutableStateOf(listOf<Pair<String,()->Unit>>())
        private set
    var comparison by mutableStateOf("")
        private set
    var host by mutableStateOf("")
    var live by mutableStateOf(false)
        private set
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
        route=kind
        message="Starting "+kind.label
        job=scope.launch(start=CoroutineStart.LAZY) {
            try {
                val self=withContext(Dispatchers.IO){identity.fingerprint()}
                var failures=0
                var tls12=false
                while(isActive) {
                    val res=Resources()
                    attempt=res
                    var phase="transport"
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
                        options=emptyList()
                        message="Checking the other Studio device"
                        phase="protocol hello"
                        val peer=withContext(Dispatchers.IO){BridgeWire.hello(raw,self)}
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
                        phase="TLS authentication"
                        message=if(tls12)"Authenticating approved device (TLS 1.2 retry)" else "Authenticating approved device"
                        val current=withContext(Dispatchers.IO) {
                            val pin=BridgePairing.parse(peer)
                            val secure=BridgeWire.secure(raw,client,identity.tls(pin),pin,tls12)
                            res.track(secure)
                            if(existing==null && saved==null)identity.confirmPeer(peer,code)
                            (existing ?: StudioLink(app,self,peer)).also { it.attach(secure) }
                        }
                        session=current
                        live=true
                        failures=0
                        message=kind.label+" connected"
                        if(existing==null)ready(current)
                        while(current.live)delay(500)
                    } catch(e:CancellationException) { throw e }
                    catch(e:Exception) {
                        val detail=e.message ?: e.javaClass.simpleName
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
            catch(e:Exception){ message=e.message ?: "Connection failed" }
        }.also{it.start()}
    }

    fun stop() {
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
                while(NetworkInterface.getByInetAddress(address)==null) {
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
                    withContext(Dispatchers.Main) {
                        if(attempt===res)message="Listening on ${address.hostAddress}:41372; waiting for joining device"
                    }
                    it.accept().also(res::track)
                }
            }
            socket.tcpNoDelay=true
            socket to client
        }
    }
    private suspend fun network(res:Resources):Pair<Socket,Boolean> {
        if(lan==null) {
            val addresses=withContext(Dispatchers.IO) {
                NetworkInterface.getNetworkInterfaces().toList().flatMap { n ->
                    n.inetAddresses.toList().filter{it.isSiteLocalAddress && it is Inet4Address}.map{n.name to it}
                }
            }
            message="Enable USB tethering on one device. Listen on its USB address, then enter that address on the other device."
            options=addresses.map { (name,address) ->
                "Listen · $name ${address.hostAddress}" to {lan=address to false}
            } + listOf("Join address" to {
                if(host.matches(Regex("[0-9]{1,3}([.][0-9]{1,3}){3}"))) {
                    val ip=runCatching{InetAddress.getByName(host)}.getOrNull()
                    if(ip?.isSiteLocalAddress==true)lan=ip to true else message="Use a private IPv4 address"
                } else message="Enter the listening device’s IPv4 address"
            })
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
