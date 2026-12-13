package com.abrah.nightmare.bridge

import android.content.Context
import com.abrah.nightmare.ModelCatalog
import com.abrah.nightmare.ModelInstaller
import com.abrah.nightmare.Prefs
import java.io.File
import java.io.RandomAccessFile

/** VAE-only installation does not invoke the full model installer or download
 * Snapdragon runtimes. Reuse an existing complete H3 VAE whenever possible.
 * The download uses the catalogue's existing URL and resumable downloader.
 */
internal object StudioVaeWeights {
    private val spec get()=ModelCatalog.MINIMAX_H3
    private val ref get()=ModelCatalog.MINIMAX_H3_REF
    private val file get()=spec.files.single{it.name=="vae.gguf"}
    const val BYTES=2_936_962_688L
    const val RESERVE=256L*1024*1024
    private const val ID="studio-h3-video-vae"
    fun destination(context:Context)=File(File(ModelCatalog.root(context),ID),"vae.gguf")
    fun accepted(context:Context)=Prefs.licenceAccepted(context,ID) ||
        Prefs.licenceAccepted(context,spec.id) || Prefs.licenceAccepted(context,ref.id)
    fun accept(context:Context)=Prefs.acceptLicence(context,ID)
    internal fun validHeader(b:ByteArray):Boolean =
        b.size==8 && String(b,0,4,Charsets.US_ASCII)=="GGUF" &&
            java.nio.ByteBuffer.wrap(b,4,4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int in 2..3
    fun valid(f:File):Boolean=runCatching {
        require(f.isFile && f.length()==BYTES)
        RandomAccessFile(f,"r").use {
            val b=ByteArray(8)
            it.readFully(b)
            require(validHeader(b))
        }
        true
    }.getOrDefault(false)
    fun existing(context:Context):File? {
        val paths=listOf(spec,ref).flatMap{m->
            listOf(File(m.ownDir(context),"vae.gguf"),File(m.dir(context),"vae.gguf"))
        }+destination(context)
        return paths.firstOrNull(::valid)
    }
    fun install(context:Context,progress:(ModelInstaller.Progress)->Unit,cancelled:()->Boolean):File {
        require(accepted(context)){"H3 licence acceptance required"}
        check(file.bytes==BYTES)
        existing(context)?.let{return it}
        val target=destination(context)
        val parent=requireNotNull(target.parentFile)
        check(parent.isDirectory || parent.mkdirs())
        // Keep incomplete downloads invisible to the worker. Never delete an
        // existing full-model file; the staging file belongs only to Studio.
        val staging=File(parent,"vae.download")
        val partial=File(staging.path+".part").length().coerceIn(0,BYTES)
        // Parallel preallocation is not a reliable count of downloaded bytes.
        ModelInstaller.requireFreeSpace(parent,(BYTES-partial).coerceAtLeast(0)+RESERVE)
        check(!cancelled())
        ModelInstaller.fetch(file.url,staging,BYTES,"H3 video VAE only",progress,cancelled)
        check(!cancelled() && valid(staging)){"Downloaded H3 VAE has invalid GGUF header or length"}
        // Full SHA256 is checked by runtime and matched to phone before use.
        check(!target.exists() || !valid(target))
        check(staging.renameTo(target)){"Cannot publish verified-size VAE"}
        return target
    }
}
