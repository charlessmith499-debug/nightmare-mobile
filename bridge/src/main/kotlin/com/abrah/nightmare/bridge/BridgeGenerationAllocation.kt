package com.abrah.nightmare.bridge

import java.io.*

/** Whole-job placement only; no assumption that two memory budgets can be added. */
internal object BridgeGenerationAllocation {
    const val ADAPTER="duo.generate.preflight.v1"
    data class Query(val kind:BridgeGenerateJob.Kind,val model:String,val fingerprint:String,
        val width:Int,val height:Int,val steps:Int,val seconds:Int)
    data class Offer(val compatible:Boolean,val availableMiB:Long,val requiredMiB:Long,
        val thermalReady:Boolean,val idle:Boolean,val runtimeReady:Boolean,val storageMiB:Long)
    enum class Lane { PHONE,TABLET }
    fun query(r:BridgeGenerateJob.Request)=Query(r.kind,r.modelId,r.fingerprint,r.width,r.height,r.steps,r.seconds)
    private fun validate(q:Query) {
        BridgeGenerateJob.encode(BridgeGenerateJob.Request(q.kind,q.model,q.fingerprint,"preflight","",1,
            q.width,q.height,q.steps,q.seconds))
    }
    fun encode(q:Query):ByteArray {
        validate(q)
        return ByteArrayOutputStream().also{b->DataOutputStream(b).use{o->
            o.writeInt(q.kind.ordinal);o.writeUTF(q.model);o.writeUTF(q.fingerprint)
            o.writeInt(q.width);o.writeInt(q.height);o.writeInt(q.steps);o.writeInt(q.seconds)
        }}.toByteArray()
    }
    fun decode(bytes:ByteArray):Query {
        require(bytes.size<=1024)
        return DataInputStream(ByteArrayInputStream(bytes)).use{i->
            val kind=BridgeGenerateJob.Kind.values().getOrNull(i.readInt()) ?: error("Unknown job kind")
            Query(kind,i.readUTF(),i.readUTF(),i.readInt(),i.readInt(),i.readInt(),i.readInt()).also{
                require(i.read()==-1);validate(it)
            }
        }
    }
    private fun valid(o:Offer) {
        require(o.availableMiB>=0 && o.requiredMiB>=0 && o.storageMiB>=0)
    }
    fun encodeOffer(o:Offer):ByteArray {
        valid(o)
        return ByteArrayOutputStream().also{b->DataOutputStream(b).use{
            it.writeBoolean(o.compatible);it.writeLong(o.availableMiB);it.writeLong(o.requiredMiB)
            it.writeBoolean(o.thermalReady);it.writeBoolean(o.idle);it.writeBoolean(o.runtimeReady);it.writeLong(o.storageMiB)
        }}.toByteArray()
    }
    fun decodeOffer(bytes:ByteArray):Offer {
        require(bytes.size==28)
        return DataInputStream(ByteArrayInputStream(bytes)).use{
            Offer(it.readBoolean(),it.readLong(),it.readLong(),it.readBoolean(),it.readBoolean(),it.readBoolean(),it.readLong()).also(::valid)
        }
    }
    fun eligible(o:Offer)=o.compatible && o.runtimeReady && o.thermalReady && o.idle &&
        o.availableMiB>=o.requiredMiB && o.storageMiB>=1024
    fun choose(phone:Offer,tablet:Offer?,phoneSeconds:Double?=null,tabletSeconds:Double?=null):Lane? {
        val p=eligible(phone);val t=tablet!=null && eligible(tablet)
        if(!p && !t)return null
        if(!p)return Lane.TABLET
        if(!t)return Lane.PHONE
        if(phoneSeconds!=null && tabletSeconds!=null && phoneSeconds.isFinite() && tabletSeconds.isFinite() &&
            phoneSeconds>0 && tabletSeconds>0)
            return if(tabletSeconds<phoneSeconds*.90)Lane.TABLET else Lane.PHONE
        // No benchmark yet: prefer the phone unless tablet has materially
        // more spare RAM. Never pretend memory headroom predicts inference speed.
        return if(tablet!!.availableMiB-tablet.requiredMiB>phone.availableMiB-phone.requiredMiB+512)Lane.TABLET else Lane.PHONE
    }
}
