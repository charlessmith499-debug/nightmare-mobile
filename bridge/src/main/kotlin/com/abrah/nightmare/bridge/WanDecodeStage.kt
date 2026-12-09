package com.abrah.nightmare.bridge

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

/** Versioned Wan 2.2 TI2V (5B) diffusion-space float32 contract.
 * No prompt, executable code, arbitrary model name or path on this wire.
 * Not compatible with Wan 14B, H3 or other VAE families.
 * Both native backends must independently establish the exact same contract. */
internal object WanDecodeStage {
    const val ID="duo.wan22.vae-decode.v1"
    data class Contract(val fingerprint:String,val scale:Int,val channels:Int=48) {
        init { BridgePairing.parse(fingerprint);require(scale==16 && channels==48) }
    }
    data class Request(val fingerprint:String,val latentHash:String,val width:Int,val height:Int,val frames:Int,val fps:Int) {
        init {
            BridgePairing.parse(fingerprint);BridgePairing.parse(latentHash)
            require(width in 256..1024 && height in 256..1024 && width%32==0 && height%32==0)
            require(frames in 5..121 && (frames-1)%4==0 && fps in 1..30)
        }
    }
    fun shape(r:Request,c:Contract):List<Long> {
        require(r.fingerprint==c.fingerprint){"Decoder contract mismatch"}
        return listOf((r.width/c.scale).toLong(),(r.height/c.scale).toLong(),
            ((r.frames-1)/4+1).toLong(),c.channels.toLong(),1L)
    }
    fun size(r:Request,c:Contract):Long=48L+4L*shape(r,c).reduce{a,b->Math.multiplyExact(a,b)}
    fun encode(r:Request):ByteArray=ByteArrayOutputStream().also{b->DataOutputStream(b).use{o->
        o.write(BridgePairing.parse(r.fingerprint));o.write(BridgePairing.parse(r.latentHash))
        o.writeInt(r.width);o.writeInt(r.height);o.writeInt(r.frames);o.writeInt(r.fps)
    }}.toByteArray()
    fun decode(bytes:ByteArray):Request {
        require(bytes.size==80)
        return DataInputStream(ByteArrayInputStream(bytes)).use{i->
            Request(BridgePairing.format(ByteArray(32).also{i.readFully(it)}),
                BridgePairing.format(ByteArray(32).also{i.readFully(it)}),
                i.readInt(),i.readInt(),i.readInt(),i.readInt())
        }
    }
    /** A concrete implementation must own native execution, verify its decoder
     * bytes/ABI and enforce per-stage resource limits. No placeholder runtime is
     * advertised by the Android service. */
    interface Runtime {
        fun contract():Contract
        fun checkReady(request:Request)
        fun decode(request:Request,latent:File,progress:(String)->Unit):File
    }
    class Adapter(private val runtime:Runtime,private val privateDir:File,
        private val authorize:(Request)->Boolean):BridgeStreamSession.UploadAdapter {
        override val id=ID
        override fun prepare(metadata:ByteArray):BridgeStreamSession.UploadAdapter.Intake {
            val r=decode(metadata)
            val bytes=size(r,runtime.contract())
            require(bytes in 1..BridgeArtifactStream.MAX_BYTES)
            runtime.checkReady(r)
            require(authorize(r)){"Decoder stage not authorized"}
            return BridgeStreamSession.UploadAdapter.Intake(privateDir,bytes)
        }
        override fun executeUploaded(metadata:ByteArray,source:File,progress:(String)->Unit):File {
            val r=decode(metadata)
            val c=runtime.contract()
            require(source.length()==size(r,c))
            val verified=WanLatentArtifact.verify(source,shape(r,c),size(r,c))
            require(verified.sha256==r.latentHash){"Latent does not match approved digest"}
            runtime.checkReady(r)
            check(!Thread.currentThread().isInterrupted)
            progress("Decoding verified Wan latent")
            return runtime.decode(r,source,progress)
        }
    }
}
