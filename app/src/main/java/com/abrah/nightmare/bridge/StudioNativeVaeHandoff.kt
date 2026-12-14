package com.abrah.nightmare.bridge

import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlin.coroutines.coroutineContext

/** Experimental app side of the native same-latent rendezvous.
 * The caller must provide the contract of its active, verified H3 weights and
 * an engine call supporting studio_h3_generate_with_handoff. Ordinary engine
 * builds never invoke this adapter or receive an experimental directory.
 */
internal object StudioNativeVaeHandoff {
    internal fun diagnostic(message:String) {
        // Android logcat on device; host unit tests use the unmocked SDK stub.
        runCatching { android.util.Log.i("StudioH3VAE",message) }
    }

    /** A verified native engine can use bounded RGB output even offline. */
    suspend fun <T> runLocal(
        privateRoot:File, shape:H3VideoLatent.Shape, native:suspend(String?)->T,
    ):T {
        val rawBytes=20L+shape.width.toLong()*shape.height*3*shape.frames
        if(rawBytes>StudioVaeRuntime.MAX_RAW)return native(null)
        val dir=withContext(Dispatchers.IO) {
            if(!privateRoot.isDirectory && !privateRoot.mkdirs())null
            else if(privateRoot.usableSpace<rawBytes+128L*1024*1024)null
            else File(privateRoot,"h3-handoff-"+UUID.randomUUID()).takeIf{it.mkdir()}
        } ?: return native(null)
        try {
            if(!withContext(Dispatchers.IO){runCatching{File(dir,"prefer-local").createNewFile()}.getOrDefault(false)})
                return native(null)
            diagnostic("planned=phone; local file-backed output; frameBytes=$rawBytes")
            return native(dir.absolutePath)
        } finally {
            withContext(NonCancellable+Dispatchers.IO) {
                dir.deleteRecursively()
            }
        }
    }

    suspend fun <T> run(
        privateRoot:File, shape:H3VideoLatent.Shape, local:H3VideoLatent.Contract,
        native:suspend (String?)->T,
    ):T {
        suspend fun localDecode(reason:String):T {
            diagnostic("phone decode: "+reason)
            return native(null)
        }
        val gate=coroutineContext[StudioGate] ?: return localDecode("no active gate")
        val decode=gate.decodeVae ?: return localDecode("peer decoder unavailable")
        if(gate.peerVaeContract?.invoke()!=local)return localDecode("decoder or weights contract mismatch")
        // Stop an outstanding preview: the tablet may only run one large task.
        gate.finishPreview()
        val rawBytes=20L+shape.width.toLong()*shape.height*3*shape.frames
        if(rawBytes>StudioVaeRuntime.MAX_RAW)return localDecode("frame file exceeds limit")
        val dir=withContext(Dispatchers.IO) {
            if(!privateRoot.isDirectory && !privateRoot.mkdirs())null
            else if(privateRoot.usableSpace<shape.bytes+rawBytes+128L*1024*1024)null
            else File(privateRoot,"h3-handoff-"+UUID.randomUUID()).takeIf{it.mkdir()}
        } ?: return localDecode("handoff directory or storage unavailable")
        val preferRemote=runCatching{gate.chooseVae?.invoke(shape,local) ?: true}.getOrDefault(false)
        diagnostic("planned="+(if(preferRemote)"tablet" else "phone")+"; geometry=${shape.width}x${shape.height}x${shape.frames}; latentBytes=${shape.bytes}; frameBytes=$rawBytes")
        if(!preferRemote && !withContext(Dispatchers.IO){runCatching{File(dir,"prefer-local").createNewFile()}.getOrDefault(false)}) {
            withContext(Dispatchers.IO){dir.deleteRecursively()}
            return native(null)
        }
        return coroutineScope {
            val watcher=if(preferRemote)launch(Dispatchers.IO) {
                val job=coroutineContext[Job]
                val latent=File(dir,"latent.h3")
                val frames=File(dir,"frames.nmv")
                try {
                    // Sampling may take many minutes; native publishes via
                    // atomic rename only after completing the entire latent.
                    while(!latent.isFile)delay(200)
                    ensureActive()
                    val peerOk=gate.peerVaeContract?.invoke()==local
                    val success=peerOk && decode(latent,frames,shape,local){job?.isActive!=true}
                    ensureActive()
                    val expected=StudioEncodeAssist.Shape(shape.width,shape.height,shape.frames,shape.fps)
                    val valid=success && runCatching{StudioEncodeAssist.inspect(frames)==expected}.getOrDefault(false)
                    publishDecision(dir,if(valid)"remote" else "local")
                } catch(e:CancellationException) {
                    throw e
                } catch(_:Exception) {
                    runCatching{publishDecision(dir,"local")}
                }
            } else null
            try {
                native(dir.absolutePath)
            } finally {
                withContext(NonCancellable+Dispatchers.IO) {
                    watcher?.cancelAndJoin()
                    try {
                        val timing=File(dir,"timing")
                        if(timing.isFile && timing.length() in 1..64) {
                            val fields=timing.readText().trim().split(' ')
                            val ms=fields.getOrNull(1)?.toLongOrNull()
                            val mode=fields.firstOrNull()
                            if(fields.size==2 && ms!=null && ms in 1..3_600_000 && mode in setOf("local","remote")) {
                                diagnostic("actual=$mode; decodeAndHandoffMs=$ms; remoteAttempted=$preferRemote")
                                runCatching{gate.recordVae?.invoke(shape,local,mode!!,ms,preferRemote)}
                            }
                        }
                    } finally {dir.deleteRecursively()}
                }
            }
        }
    }

    internal fun publishDecision(dir:File,decision:String) {
        require(decision=="remote" || decision=="local")
        require(dir.isDirectory)
        val temp=File(dir,"decision.part")
        val target=File(dir,"decision")
        require(!target.exists())
        temp.outputStream().use{out->
            out.write(decision.toByteArray(Charsets.US_ASCII))
            out.fd.sync()
        }
        check(temp.renameTo(target))
    }
}
