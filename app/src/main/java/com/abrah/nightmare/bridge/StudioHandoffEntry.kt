package com.abrah.nightmare.bridge

import android.content.Context
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/** The ABI113 validation build alone calls this entry point.
 * Matching signed source and executable manifests plus the actual launch's
 * VAE file are required; absent support always means ordinary generation.
 */
internal object StudioHandoffEntry {
    data class Launch(val context:Context,val weights:File,val engine:File)
    private var runtime:StudioVaeRuntime?=null
    private var runtimeContext:Context?=null
    private data class EngineStamp(val path:String,val bytes:Long,val modified:Long,val digest:String)
    private var verifiedEngine:EngineStamp?=null

    @Synchronized private fun offer(launch:Launch):H3VideoLatent.Contract?=runCatching {
        val ctx=launch.context.applicationContext
        val manifest=ctx.assets.open("h3-av-engine/manifest.txt").bufferedReader().use{it.readText()}
            .trim().split(Regex("\\s+"))
        require(manifest.size==3 && manifest[0]=="113" && launch.engine.length()==manifest[1].toLong())
        require(manifest[2].matches(Regex("[0-9a-f]{64}")))
        val stamp=EngineStamp(launch.engine.canonicalPath,launch.engine.length(),launch.engine.lastModified(),manifest[2])
        if(verifiedEngine!=stamp) {
            require(fingerprint(launch.engine.inputStream()).first==manifest[2])
            require(launch.engine.length()==stamp.bytes && launch.engine.lastModified()==stamp.modified)
            verifiedEngine=stamp
        }
        if(runtimeContext!==ctx) {
            runtimeContext=ctx
            runtime=StudioVaeRuntime(ctx)
        }
        requireNotNull(runtime?.installed(launch.weights)).contract
    }.getOrNull()

    suspend fun <T> run(width:Int,height:Int,frames:Int,fps:Int,out:String,
                        launch:Launch?,native:suspend(String?)->T):T {
        val gate=coroutineContext[StudioGate]
        suspend fun local(reason:String):T {
            android.util.Log.i("StudioH3VAE","phone decode: "+reason)
            return native(null)
        }
        if(gate==null)return local("no active Studio bridge gate")
        if(launch==null)return local("native handoff launch unavailable")
        if(gate.peerVaeContract?.invoke()==null)return local("peer VAE contract unavailable")
        val shape=runCatching{H3VideoLatent.Shape(width,height,frames,fps)}.getOrNull() ?: return local("unsupported clip geometry")
        val parent=File(out).absoluteFile.parentFile ?: return local("output parent missing")
        val context=launch.context
        val allowed=withContext(Dispatchers.IO) {
            runCatching {
                val actual=parent.canonicalFile
                val roots=listOf(context.cacheDir,context.filesDir,context.noBackupFilesDir).map{it.canonicalFile}
                actual.isDirectory && roots.any{actual==it || actual.path.startsWith(it.path+File.separator)}
            }.getOrDefault(false)
        }
        if(!allowed)return local("output outside private handoff directory")
        val contract=withContext(Dispatchers.IO){offer(launch)} ?: return local("local engine or VAE verification failed")
        return StudioNativeVaeHandoff.run(parent,shape,contract,native)
    }
}
