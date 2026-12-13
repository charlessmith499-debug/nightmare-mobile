package com.abrah.nightmare.bridge

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.*
import android.os.ParcelFileDescriptor
import java.io.*
import java.net.Socket
import kotlinx.coroutines.delay

/** Android Open Accessory v1. Only the phone/tablet with the USB host role
 * sends the standard accessory negotiation, after explicit device selection. */
internal class StudioUsb(private val app:Context) {
    private val manager=app.getSystemService(UsbManager::class.java)
    private val permission by lazy {
        PendingIntent.getBroadcast(app,41372,Intent(app.packageName+".STUDIO_USB").setPackage(app.packageName),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
    private fun accessoryMode(d:UsbDevice)=d.vendorId==0x18d1 && d.productId in 0x2d00..0x2d01
    private suspend fun grant(has:()->Boolean,ask:()->Unit) {
        if(has())return
        ask()
        repeat(120) { delay(500);if(has())return }
        error("USB permission missing. Allow Studio to use the connected device.")
    }
    suspend fun open(
        select:suspend (List<UsbDevice>)->UsbDevice,
        notify:(String)->Unit,
        track:(Closeable)->Unit
    ):Pair<Socket,Boolean> {
        var switching=false
        repeat(180) {
            val accessory=manager.accessoryList?.firstOrNull{it.manufacturer=="H3 Studio" && it.model=="Studio Bridge"}
            if(accessory!=null) {
                notify("Allow USB accessory access")
                grant({manager.hasPermission(accessory)},{manager.requestPermission(accessory,permission)})
                val fd=checkNotNull(manager.openAccessory(accessory)){"Could not open USB accessory"}
                track(fd)
                val input=ParcelFileDescriptor.AutoCloseInputStream(fd)
                val output=ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.dup(fd.fileDescriptor))
                val device=Closeable{try{output.close()}finally{input.close()}}
                track(device)
                return BridgeWire.adapt(input,output,device) to true
            }
            val devices=manager.deviceList.values.toList()
            val ready=devices.firstOrNull(::accessoryMode)
            if(ready!=null || (!switching && devices.isNotEmpty())) {
                val chosen=ready ?: select(devices)
                notify("Allow USB device access")
                grant({manager.hasPermission(chosen)},{manager.requestPermission(chosen,permission)})
                val connection=checkNotNull(manager.openDevice(chosen)){"Could not open USB device"}
                val handle=Closeable{connection.close()}
                track(handle)
                if(accessoryMode(chosen)) {
                    val intf=(0 until chosen.interfaceCount).map(chosen::getInterface)
                        .first{it.interfaceClass==255 && it.interfaceSubclass==255 && it.endpointCount>=2}
                    check(connection.claimInterface(intf,true)){"USB interface in use"}
                    fun endpoint(direction:Int)=(0 until intf.endpointCount).map(intf::getEndpoint)
                        .first{it.type==UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction==direction}
                    val rx=endpoint(UsbConstants.USB_DIR_IN)
                    val tx=endpoint(UsbConstants.USB_DIR_OUT)
                    val input=object:InputStream() {
                        override fun read():Int=throw UnsupportedOperationException()
                        override fun read(b:ByteArray,off:Int,len:Int):Int {
                            val n=connection.bulkTransfer(rx,b,off,len,0)
                            if(n<0)throw IOException("USB disconnected")
                            return n
                        }
                    }
                    val output=object:OutputStream() {
                        override fun write(b:Int)=write(byteArrayOf(b.toByte()))
                        override fun write(b:ByteArray,off:Int,len:Int) {
                            var sent=0
                            while(sent<len) {
                                val left=minOf(len-sent,16384)
                                val n=connection.bulkTransfer(tx,b,off+sent,left,15000)
                                if(n<=0)throw IOException("USB transfer stopped")
                                sent+=n
                            }
                        }
                    }
                    return BridgeWire.adapt(input,output,handle) to false
                }
                handle.use {
                    val version=ByteArray(2)
                    check(connection.controlTransfer(0xc0,51,0,0,version,2,3000)==2 && version[0].toInt()>0) {
                        "Accessory mode unavailable. Try reversing USB control or using USB networking."
                    }
                    listOf("H3 Studio","Studio Bridge","Shared H3 workspace","1.0","","H3Studio").forEachIndexed { i,value ->
                        val bytes=(value+'\u0000').toByteArray()
                        check(connection.controlTransfer(0x40,52,0,i,bytes,bytes.size,3000)==bytes.size)
                    }
                    check(connection.controlTransfer(0x40,53,0,0,null,0,3000)>=0)
                }
                switching=true
                notify("Unlock the other device and allow Studio to open the USB accessory")
            }
            delay(500)
        }
        error("No accessory detected. Use a data cable or try USB networking.")
    }
}
