package com.abrah.nightmare.bridge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.IBinder
import java.net.Inet4Address

/** Explicit user-started, non-sticky worker. Remains active when setup screen
 * closes; notification exposes stop. No boot receiver or automatic restart. */
class AndroidBridgeService : Service() {
    companion object {
        const val ACTION_START="com.abrah.nightmare.bridge.START_WORKER"
        const val ACTION_STOP="com.abrah.nightmare.bridge.STOP_WORKER"
        const val EXTRA_ADDRESS="address"
        private const val CHANNEL="duo_bridge_worker"
        private const val NOTIFICATION=11031
        @Volatile var status="Worker stopped."
            private set
        @Volatile var running=false
            private set
    }
    private var worker:AndroidBridgeWorker?=null
    private var discovery:AndroidBridgeDiscovery?=null
    private var selectedAddress:String?=null
    private val handler=android.os.Handler(android.os.Looper.getMainLooper())
    private val watch=object:Runnable {
        override fun run() {
            if(!running)return
            if(localAddresses().none { it.hostAddress==selectedAddress }) {
                status="Worker stopped: local network disconnected."
                stopSelf()
            } else handler.postDelayed(this,5000)
        }
    }
    override fun onBind(intent:Intent?):IBinder?=null
    private fun localAddresses():List<Inet4Address> {
        val cm=getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        return cm.allNetworks.flatMap { n ->
            val caps=cm.getNetworkCapabilities(n)
            if(caps==null || !(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) emptyList()
            else cm.getLinkProperties(n)?.linkAddresses?.map { it.address }.orEmpty()
        }.filterIsInstance<Inet4Address>().filter { it.isSiteLocalAddress }.distinct()
    }
    private fun notification():Notification {
        val nm=getSystemService(NotificationManager::class.java)
        if(Build.VERSION.SDK_INT>=26)nm.createNotificationChannel(
            NotificationChannel(CHANNEL,"Nightmare Duo worker",NotificationManager.IMPORTANCE_LOW))
        val stop=PendingIntent.getService(this,1,Intent(this,AndroidBridgeService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val open=PendingIntent.getActivity(this,2,Intent(this,AndroidBridgeActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder=if(Build.VERSION.SDK_INT>=26)Notification.Builder(this,CHANNEL) else Notification.Builder(this)
        return builder.setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Nightmare Duo local worker")
            .setContentText("Paired local device processing enabled")
            .setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel,"Stop worker",stop).build())
            .build()
    }
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        if(intent?.action==ACTION_STOP){stopSelf();return START_NOT_STICKY}
        if(intent?.action!=ACTION_START){stopSelf();return START_NOT_STICKY}
        if(running)return START_NOT_STICKY
        try {
            if(Build.VERSION.SDK_INT>=29)startForeground(NOTIFICATION,notification(),ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            else startForeground(NOTIFICATION,notification())
            val address=localAddresses().firstOrNull { it.hostAddress==intent.getStringExtra(EXTRA_ADDRESS) }
                ?: error("Selected local network is unavailable")
            val identity=AndroidBridgeIdentity(this)
            val pin=requireNotNull(identity.pairedPin()) { "Pair both devices first" }
            val w=AndroidBridgeWorker(this);worker=w
            val port=w.start(address,0,identity.tls(),pin,256L,listOf(AndroidImageResizeAdapter),setOf(BridgeImageResize.descriptor))
            val d=AndroidBridgeDiscovery(this);discovery=d
            selectedAddress=address.hostAddress
            running=true
            status="Worker active on "+selectedAddress
            d.advertise(port) { status=it }
            handler.postDelayed(watch,5000)
        } catch(e:Exception) {
            status="Worker failed: "+(e.message ?: e.javaClass.simpleName)
            stopSelf()
        }
        return START_NOT_STICKY
    }
    override fun onDestroy() {
        handler.removeCallbacks(watch)
        discovery?.close();discovery=null
        worker?.close();worker=null
        selectedAddress=null
        running=false
        if(!status.startsWith("Worker failed") && !status.startsWith("Worker stopped:"))status="Worker stopped."
        if(Build.VERSION.SDK_INT>=24)stopForeground(STOP_FOREGROUND_REMOVE) else stopForeground(true)
        super.onDestroy()
    }
}
