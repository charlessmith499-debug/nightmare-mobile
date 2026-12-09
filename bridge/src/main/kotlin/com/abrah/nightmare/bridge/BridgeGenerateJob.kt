package com.abrah.nightmare.bridge

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/** Whole-job offload, not tensor partitioning. No executable graph, path, URL,
 * model installation command, or arbitrary backend operation is accepted. */
internal object BridgeGenerateJob {
    enum class Kind(val adapterId:String) { IMAGE("duo.generate.image.v1"), VIDEO("duo.generate.video.v1") }
    data class Request(val kind:Kind,val modelId:String,val fingerprint:String,
        val prompt:String,val negative:String,val seed:Long,val width:Int,val height:Int,
        val steps:Int,val seconds:Int,val referencePng:ByteArray?=null)
    private fun validate(r:Request) {
        require(r.modelId.length in 1..96 && r.modelId.all{it.isLetterOrDigit() || it in "._-"})
        BridgePairing.parse(r.fingerprint)
        require(r.prompt.isNotBlank() && r.prompt.length<=4096 && r.negative.length<=4096)
        require(r.seed>0 && r.width in 256..1024 && r.height in 256..1024)
        require(r.width%32==0 && r.height%32==0 && r.steps in 1..60)
        require(if(r.kind==Kind.IMAGE)r.seconds==0 else r.seconds in 1..5)
        r.referencePng?.let { require(r.kind==Kind.VIDEO && it.size in 8..BridgeImageResize.MAX_ENCODED && BridgeImageResize.isPng(it)) }
    }
    fun encode(r:Request):ByteArray {
        validate(r)
        return ByteArrayOutputStream().also{ b->DataOutputStream(b).use{o->
            o.writeByte(r.kind.ordinal);o.writeUTF(r.modelId);o.write(BridgePairing.parse(r.fingerprint))
            o.writeUTF(r.prompt);o.writeUTF(r.negative);o.writeLong(r.seed)
            o.writeInt(r.width);o.writeInt(r.height);o.writeInt(r.steps);o.writeInt(r.seconds)
            r.referencePng?.let { o.writeInt(it.size);o.write(it) }
        }}.toByteArray().also{require(it.size<=32768+BridgeImageResize.MAX_ENCODED+4)}
    }
    fun decode(bytes:ByteArray):Request {
        require(bytes.size in 1..32768+BridgeImageResize.MAX_ENCODED+4)
        return DataInputStream(ByteArrayInputStream(bytes)).use{i->
            val kind=Kind.values().getOrNull(i.readUnsignedByte()) ?: error("Unknown generation kind")
            val model=i.readUTF();val hash=BridgePairing.format(ByteArray(32).also{i.readFully(it)})
            val r=Request(kind,model,hash,i.readUTF(),i.readUTF(),i.readLong(),i.readInt(),i.readInt(),i.readInt(),i.readInt())
            val withReference=if(i.available()==0)r else {
                val n=i.readInt();require(n in 8..BridgeImageResize.MAX_ENCODED && n==i.available())
                r.copy(referencePng=ByteArray(n).also{i.readFully(it)})
            }
            require(i.read()==-1);validate(withReference);withReference
        }
    }
    fun validResult(kind:Kind,bytes:ByteArray):Boolean =
        bytes.size in 12..BridgeWire.MAX_PAYLOAD && when(kind) {
            Kind.IMAGE -> BridgeImageResize.isPng(bytes)
            Kind.VIDEO -> bytes.copyOfRange(4,8).contentEquals(byteArrayOf(102,116,121,112))
        }
}
