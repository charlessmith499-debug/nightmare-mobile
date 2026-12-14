package com.abrah.nightmare.bridge

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.PowerManager
import android.util.Base64
import com.abrah.nightmare.DeviceProbe
import com.abrah.nightmare.npu.H3ReferenceSheet
import com.abrah.nightmare.npu.H3ReferenceBudget
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.json.JSONObject

/** Heterogeneous reference adapter: ordinary Android bitmap work, no Qualcomm runtime.
 * Requests are accepted only for the active paired job on the non-inference peer.
 * Keep the request and decoded pixels bounded even on a malicious or broken peer.
 */
internal object StudioAssist {
    const val VERSION = 2
    const val MAX_INPUT = 4 * 1024 * 1024
    const val MAX_PIXELS = 8L * 1024 * 1024

    fun ready(context: Context): Boolean {
        val memory = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(memory)
        return !DeviceProbe.caps().qualcomm && !memory.lowMemory &&
            memory.availMem >= 768L * 1024 * 1024 &&
            context.getSystemService(PowerManager::class.java).currentThermalStatus < 3
    }

    fun validateShape(width: Int, height: Int, roles: Set<String>) {
        require(width in 32..2048 && height in 32..2048)
        require(roles.size in 1..4 && roles.all { it in H3ReferenceSheet.ports })
    }

    fun request(job: String, width: Int, height: Int, images: Map<String, ByteArray>): JSONObject {
        validateShape(width, height, images.keys)
        require(images.values.sumOf { it.size.toLong() } in 1..MAX_INPUT.toLong())
        val data = JSONObject()
        for ((role, bytes) in images) {
            require(bytes.isNotEmpty())
            data.put(role, Base64.encodeToString(bytes, Base64.NO_WRAP))
        }
        return JSONObject().put("op", "assist_references").put("version", VERSION)
            .put("job", job).put("width", width).put("height", height).put("images", data)
    }

    fun references(context: Context, request: JSONObject, authorizedJob: String, cooling:()->Boolean): ByteArray {
        require(authorizedJob.isNotBlank() && request.getString("job") == authorizedJob)
        require(request.getInt("version") == VERSION && ready(context))
        val width = request.getInt("width")
        val height = request.getInt("height")
        val data = request.getJSONObject("images")
        val roles = data.keys().asSequence().toSet()
        validateShape(width, height, roles)
        require(roles.sumOf { data.getString(it).length.toLong() } <= 4L * MAX_INPUT / 3 + 16)
        // Plan from headers only. Keep the bounded compressed inputs, then
        // decode and release each source before allocating the next bitmap.
        val ordered=H3ReferenceSheet.ports.filter { it in roles }
        val encoded=mutableMapOf<String,ByteArray>()
        var bytesTotal=0L
        var pixels=0L
        val sources=ordered.map { role ->
            check(!cooling())
            val bytes=Base64.decode(data.getString(role),Base64.NO_WRAP)
            bytesTotal+=bytes.size
            require(bytesTotal<=MAX_INPUT)
            val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
            BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
            require(bounds.outWidth>0 && bounds.outHeight>0)
            pixels+=bounds.outWidth.toLong()*bounds.outHeight
            require(pixels<=MAX_PIXELS)
            encoded[role]=bytes
            H3ReferenceBudget.Shape(bounds.outWidth,bounds.outHeight)
        }
        val shapes=H3ReferenceBudget.allocate(width,height,ordered.map {
            it==H3ReferenceSheet.CHARACTER_1 || it==H3ReferenceSheet.CHARACTER_2
        },sources)
        val result=ByteBuffer.allocate(4+shapes.sumOf { 8+it.width*it.height*3 })
            .order(ByteOrder.LITTLE_ENDIAN)
        result.putInt(shapes.size)
        for((i,role) in ordered.withIndex()) {
            check(!cooling() && ready(context))
            val bytes=requireNotNull(encoded.remove(role))
            val opts=BitmapFactory.Options().apply { inPreferredConfig=Bitmap.Config.ARGB_8888 }
            val src=requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size,opts))
            try {
                require(src.width==sources[i].width && src.height==sources[i].height)
                val (w,h)=shapes[i]
                val scaled=Bitmap.createScaledBitmap(src,w,h,true)
                try {
                    val bmp=if(scaled.config==Bitmap.Config.HARDWARE)
                        requireNotNull(scaled.copy(Bitmap.Config.ARGB_8888,false)) else scaled
                    try {
                        result.putInt(w).putInt(h)
                        val row=IntArray(w)
                        for(y in 0 until h) {
                            bmp.getPixels(row,0,w,0,y,w,1)
                            for(pixel in row)result.put((pixel shr 16).toByte()).put((pixel shr 8).toByte()).put(pixel.toByte())
                        }
                    } finally { if(bmp!==scaled)bmp.recycle() }
                } finally { if(scaled!==src)scaled.recycle() }
            } finally { src.recycle() }
        }
        return result.array()
    }

    data class Reference(val width:Int,val height:Int,val rgb:ByteArray)

    fun decodeReferences(bytes:ByteArray,width:Int,height:Int,roles:List<String>,
                         sources:List<H3ReferenceBudget.Shape>):List<Reference> {
        validateShape(width,height,roles.toSet())
        require(roles==H3ReferenceSheet.ports.filter{it in roles})
        val expected=H3ReferenceBudget.allocate(width,height,roles.map {
            it==H3ReferenceSheet.CHARACTER_1 || it==H3ReferenceSheet.CHARACTER_2
        },sources)
        require(bytes.size==4+expected.sumOf{8+it.width*it.height*3})
        val data=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(data.int==expected.size)
        return expected.map { shape ->
            require(data.int==shape.width && data.int==shape.height)
            Reference(shape.width,shape.height,ByteArray(shape.width*shape.height*3).also{data.get(it)})
        }
    }
}
