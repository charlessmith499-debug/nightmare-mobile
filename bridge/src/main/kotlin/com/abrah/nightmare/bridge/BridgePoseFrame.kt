package com.abrah.nightmare.bridge

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/** Independent frame inference only. The controller owns all temporal identities. */
internal object BridgePoseFrame {
    const val ID="duo.pose.frame.v1"
    const val POINTS=133
    const val MAX_PEOPLE=6
    data class Request(val limit:Int,val fingerprint:String,val png:ByteArray)
    data class Person(val box:FloatArray,val points:FloatArray?)
    data class Result(val width:Int,val height:Int,val people:List<Person>)
    fun encodeRequest(r:Request):ByteArray {
        require(r.limit in 1..MAX_PEOPLE && r.png.size in 8..BridgeImageResize.MAX_ENCODED && BridgeImageResize.isPng(r.png))
        return ByteArrayOutputStream().also { b->DataOutputStream(b).use { o->
            o.writeInt(r.limit);o.write(BridgePairing.parse(r.fingerprint));o.writeInt(r.png.size);o.write(r.png)
        }}.toByteArray()
    }
    fun decodeRequest(bytes:ByteArray):Request {
        require(bytes.size in 48..BridgeImageResize.MAX_ENCODED+40)
        return DataInputStream(ByteArrayInputStream(bytes)).use { i->
            val limit=i.readInt();val fingerprint=BridgePairing.format(ByteArray(32).also{i.readFully(it)});val size=i.readInt()
            require(limit in 1..MAX_PEOPLE && size in 8..BridgeImageResize.MAX_ENCODED && size==bytes.size-40)
            val png=ByteArray(size).also{i.readFully(it)}
            require(BridgeImageResize.isPng(png))
            Request(limit,fingerprint,png)
        }
    }
    private fun validate(r:Result) {
        require(BridgeImageResize.validSize(r.width,r.height) && r.people.size<=MAX_PEOPLE)
        for(p in r.people) {
            val b=p.box
            require(b.size==5 && b.all{it.isFinite()} && b[0]>=0f && b[1]>=0f &&
                b[2]<=r.width && b[3]<=r.height && b[0]<b[2] && b[1]<b[3] && b[4] in 0f..1f)
            require(p.points==null || (p.points.size==POINTS*3 && p.points.all{it.isFinite()}))
        }
    }
    fun encodeResult(r:Result):ByteArray {
        validate(r)
        return ByteArrayOutputStream().also { b->DataOutputStream(b).use { o->
            o.writeInt(r.width);o.writeInt(r.height);o.writeInt(r.people.size)
            for(p in r.people) {
                p.box.forEach{o.writeFloat(it)}
                o.writeBoolean(p.points!=null);p.points?.forEach{o.writeFloat(it)}
            }
        }}.toByteArray()
    }
    fun decodeResult(bytes:ByteArray):Result {
        require(bytes.size in 12..(12+MAX_PEOPLE*(21+POINTS*12)))
        return DataInputStream(ByteArrayInputStream(bytes)).use { i->
            val w=i.readInt();val h=i.readInt();val n=i.readInt()
            require(BridgeImageResize.validSize(w,h) && n in 0..MAX_PEOPLE)
            val people=List(n) {
                Person(FloatArray(5){i.readFloat()},if(i.readBoolean())FloatArray(POINTS*3){i.readFloat()}else null)
            }
            require(i.read()==-1)
            Result(w,h,people).also{validate(it)}
        }
    }
}
