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
    /** Same conservative memory estimate at preflight and at render start. */
    fun requiredMiB(loadedBytes:Long):Long {
        require(loadedBytes>0)
        val whole=loadedBytes/1048576L
        val remainder=if(loadedBytes%1048576L==0L)0L else 1L
        return (whole+remainder+1024L).coerceAtLeast(2048L)
    }
    fun resourcesReady(availableMiB:Long,requiredMiB:Long,thermalReady:Boolean,storageMiB:Long)=
        requiredMiB>=2048L && availableMiB>=requiredMiB && thermalReady && storageMiB>=1024L
    fun eligible(o:Offer)=o.compatible && o.runtimeReady && o.idle && resourcesReady(o.availableMiB,o.requiredMiB,o.thermalReady,o.storageMiB)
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

/** Bounded, process-local successful end-to-end measurements. No prompts, media,
 * seeds, or addresses are retained. A different peer or exact job shape starts fresh.
 * Exploration places a real requested job only; it never duplicates a render. */
internal class BridgeGenerationTimings(private val maxKeys:Int=64) {
    init { require(maxKeys in 1..256) }
    data class Key(val query:BridgeGenerationAllocation.Query,val peerPin:String?,val hasReference:Boolean)
    private data class Samples(var phone:Double?=null,var tablet:Double?=null)
    private val entries=LinkedHashMap<Key,Samples>(16,.75f,true)
    @Synchronized fun select(key:Key,phone:BridgeGenerationAllocation.Offer,tablet:BridgeGenerationAllocation.Offer?):BridgeGenerationAllocation.Lane? {
        val a=BridgeGenerationAllocation
        val s=entries[key]
        if(a.eligible(phone) && tablet!=null && a.eligible(tablet) && key.peerPin!=null && s!=null) {
            if(s.phone==null && s.tablet!=null)return BridgeGenerationAllocation.Lane.PHONE
            if(s.tablet==null && s.phone!=null)return BridgeGenerationAllocation.Lane.TABLET
        }
        return a.choose(phone,tablet,s?.phone,s?.tablet)
    }
    @Synchronized fun record(key:Key,lane:BridgeGenerationAllocation.Lane,nanos:Long) {
        if(nanos<=0 || (lane==BridgeGenerationAllocation.Lane.TABLET && key.peerPin==null))return
        val seconds=nanos/1e9
        val s=entries.getOrPut(key){Samples()}
        fun smooth(old:Double?)=old?.let{.7*it+.3*seconds} ?: seconds
        when(lane) {
            BridgeGenerationAllocation.Lane.PHONE -> s.phone=smooth(s.phone)
            BridgeGenerationAllocation.Lane.TABLET -> s.tablet=smooth(s.tablet)
        }
        while(entries.size>maxKeys)entries.remove(entries.keys.first())
    }
}
