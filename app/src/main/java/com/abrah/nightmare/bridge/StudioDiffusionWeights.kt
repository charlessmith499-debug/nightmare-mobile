package com.abrah.nightmare.bridge

import android.content.Context
import com.abrah.nightmare.ModelCatalog
import com.abrah.nightmare.ModelInstaller
import java.io.File
import java.io.RandomAccessFile

/** Storage-only H3 Reference diffusion weights. No full model installation,
 * device execution compatibility override, or runtime allocation is implied.
 * The native RPC weight-source integration is a separate validation gate. */
internal object StudioDiffusionWeights {
    private val spec get()=ModelCatalog.MINIMAX_H3_REF
    private val remote get()=spec.files.single{it.name=="dit.gguf"}
    val bytes get()=remote.bytes
    private fun directory(context:Context)=File(context.getExternalFilesDir(null) ?: context.filesDir,"studio-h3-weights")
    fun destination(context:Context)=File(directory(context),"minimax-h3-ref-dit.gguf")
    fun valid(file:File):Boolean=runCatching {
        require(file.isFile && file.length()==bytes)
        RandomAccessFile(file,"r").use {
            val header=ByteArray(8)
            it.readFully(header)
            require(StudioVaeWeights.validHeader(header))
        }
        true
    }.getOrDefault(false)
    fun existing(context:Context):File?=
        listOf(File(spec.ownDir(context),"dit.gguf"),File(spec.dir(context),"dit.gguf"),destination(context))
            .firstOrNull(::valid)

    fun install(context:Context,progress:(ModelInstaller.Progress)->Unit,cancelled:()->Boolean):File {
        require(StudioVaeWeights.accepted(context)){"H3 licence acceptance required"}
        existing(context)?.let{return it}
        val target=destination(context)
        val parent=requireNotNull(target.parentFile)
        check(parent.isDirectory || parent.mkdirs())
        val staging=File(parent,"minimax-h3-ref-dit.download")
        val partial=File(staging.path+".part").length().coerceIn(0,bytes)
        ModelInstaller.requireFreeSpace(parent,(bytes-partial).coerceAtLeast(0)+512L*1024*1024)
        check(!cancelled())
        ModelInstaller.fetch(remote.url,staging,bytes,"H3 Reference diffusion weights only",progress,cancelled)
        check(!cancelled() && valid(staging)){"H3 diffusion weight file has invalid length or GGUF header"}
        // Never make the incomplete file visible to the consumer or normal model installer.
        if(valid(target)) { staging.delete();return target }
        check(staging.renameTo(target)){"Cannot publish H3 bridge weight file"}
        return target
    }
}
