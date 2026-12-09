package com.abrah.nightmare.bridge

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import java.net.InetSocketAddress

/** Discovery is opt-in and untrusted. No prompts, media, keys or device details
 * are broadcast. A discovered endpoint must still pass pinned mutual TLS. */
@Suppress("DEPRECATION")
internal class AndroidBridgeDiscovery(context: Context): AutoCloseable {
    companion object { const val TYPE="_nightmareduo._tcp." }
    private val nsd=context.applicationContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val main=Handler(Looper.getMainLooper())
    private var closed=false
    private var discovery:NsdManager.DiscoveryListener?=null
    private var registration:NsdManager.RegistrationListener?=null
    private var resolving=false
    private val found=linkedMapOf<String,NsdServiceInfo>()
    private fun mainOnly() { check(Looper.myLooper()==Looper.getMainLooper()) }
    private fun deliver(action:()->Unit) { main.post { if(!closed) action() } }

    fun advertise(port:Int, onStatus:(String)->Unit) {
        mainOnly();check(!closed && registration==null);require(port in 1..65535)
        val listener=object:NsdManager.RegistrationListener {
            override fun onServiceRegistered(info:NsdServiceInfo) = deliver { onStatus("Available on local network") }
            override fun onRegistrationFailed(info:NsdServiceInfo,code:Int)=deliver {
                registration=null;onStatus("Registration failed: "+code)
            }
            override fun onServiceUnregistered(info:NsdServiceInfo)=deliver { registration=null }
            override fun onUnregistrationFailed(info:NsdServiceInfo,code:Int)=deliver {
                onStatus("Unregistration failed: "+code)
            }
        }
        registration=listener
        try {
            nsd.registerService(NsdServiceInfo().apply {
                serviceName="Nightmare Duo Worker";serviceType=TYPE;setPort(port)
            },NsdManager.PROTOCOL_DNS_SD,listener)
        } catch(e:Exception) { registration=null;throw e }
    }

    fun discover(onDevices:(List<String>)->Unit,onStatus:(String)->Unit) {
        mainOnly();check(!closed && discovery==null)
        val listener=object:NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type:String)=deliver { onStatus("Searching local network") }
            override fun onServiceFound(info:NsdServiceInfo)=deliver {
                if(info.serviceType.trimEnd('.')!=TYPE.trimEnd('.'))return@deliver
                if(found.size<32 || info.serviceName in found) {
                    found[info.serviceName]=info
                    onDevices(found.keys.sorted())
                }
            }
            override fun onServiceLost(info:NsdServiceInfo)=deliver {
                found.remove(info.serviceName);onDevices(found.keys.sorted())
            }
            override fun onDiscoveryStopped(type:String)=deliver {
                discovery=null;found.clear();onDevices(emptyList())
            }
            override fun onStartDiscoveryFailed(type:String,code:Int)=deliver {
                runCatching { nsd.stopServiceDiscovery(this) }
                discovery=null;found.clear();onDevices(emptyList());onStatus("Discovery failed: "+code)
            }
            override fun onStopDiscoveryFailed(type:String,code:Int)=deliver { onStatus("Stop failed: "+code) }
        }
        discovery=listener
        try { nsd.discoverServices(TYPE,NsdManager.PROTOCOL_DNS_SD,listener) }
        catch(e:Exception) { discovery=null;throw e }
    }

    /** Resolve only the selected service, with one in-flight resolution. */
    fun resolve(name:String,onResult:(InetSocketAddress?)->Unit) {
        mainOnly();check(!closed && !resolving)
        val info=found[name] ?: run { onResult(null);return }
        resolving=true
        try {
            nsd.resolveService(info,object:NsdManager.ResolveListener {
                override fun onResolveFailed(info:NsdServiceInfo,code:Int)=deliver {
                    resolving=false;onResult(null)
                }
                override fun onServiceResolved(info:NsdServiceInfo)=deliver {
                    resolving=false
                    val host=info.host
                    val address=if(name in found && host!=null &&
                        (host.isSiteLocalAddress || host.isLinkLocalAddress) &&
                        info.port in 1..65535) InetSocketAddress(host,info.port) else null
                    onResult(address)
                }
            })
        } catch(e:Exception) { resolving=false;throw e }
    }
    override fun close() {
        mainOnly();if(closed)return;closed=true
        discovery?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        registration?.let { runCatching { nsd.unregisterService(it) } }
        discovery=null;registration=null;found.clear()
    }
}
