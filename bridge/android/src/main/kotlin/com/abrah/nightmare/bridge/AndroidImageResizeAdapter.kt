package com.abrah.nightmare.bridge

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream

internal object AndroidImageResizeAdapter : BridgePeer.Adapter {
    override val id=BridgeImageResize.ID
    override fun execute(input:ByteArray):ByteArray {
        check(!Thread.currentThread().isInterrupted)
        val request=BridgeImageResize.decode(input)
        val png=request.png
        val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        BitmapFactory.decodeByteArray(png,0,png.size,bounds)
        require(bounds.outMimeType=="image/png" && BridgeImageResize.validSize(bounds.outWidth,bounds.outHeight)) {
            "Unsupported source image dimensions or format"
        }
        val src=requireNotNull(BitmapFactory.decodeByteArray(png,0,png.size,
            BitmapFactory.Options().apply { inPreferredConfig=Bitmap.Config.ARGB_8888 }))
        var result:Bitmap?=null
        try {
            check(!Thread.currentThread().isInterrupted)
            result=Bitmap.createScaledBitmap(src,request.width,request.height,true)
            val bytes=ByteArrayOutputStream()
            check(result.compress(Bitmap.CompressFormat.PNG,100,bytes))
            check(!Thread.currentThread().isInterrupted)
            return bytes.toByteArray().also { require(it.size<=BridgeWire.MAX_PAYLOAD) }
        } finally {
            if(result!==src)result?.recycle()
            src.recycle()
        }
    }
}
