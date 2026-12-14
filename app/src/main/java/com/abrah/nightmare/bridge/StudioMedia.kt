package com.abrah.nightmare.bridge

import android.content.Context
import android.net.Uri
import java.io.*
import java.security.MessageDigest
import org.json.JSONObject

internal const val CHUNK=1024*1024
internal const val STAGE_CHUNK=4*CHUNK
internal fun stageChunkLimit(requested:Int,transient:Boolean):Int =
    if(transient)requested.coerceIn(1,STAGE_CHUNK) else CHUNK
internal const val MAX_FILE=32L*1024*1024*1024

internal fun fingerprint(input:InputStream):Pair<String,Long> = input.use {
    val hash=MessageDigest.getInstance("SHA-256")
    val buf=ByteArray(256*1024)
    var count=0L
    while(true) {
        val n=it.read(buf)
        if(n<0)break
        count+=n
        require(count<=MAX_FILE)
        hash.update(buf,0,n)
    }
    require(count>0)
    BridgePairing.format(hash.digest()) to count
}

internal fun receive(target:File,size:Long,fetch:(Long)->ByteArray) =
    receiveVerified(target,target.name,size,fetch=fetch)

/** Verify bytes as they arrive; only a resumed prefix needs to be read back.
 * A fresh file never requires a second full disk scan or an intermediate copy.
 * The supplied target is local, not a remote path. */
internal fun receiveVerified(target:File,expectedHash:String,size:Long,
                             cancelled:()->Boolean={false},maxChunk:Int=CHUNK,fetch:(Long)->ByteArray) {
    require(size in 1..MAX_FILE && maxChunk in 1..STAGE_CHUNK)
    BridgePairing.parse(expectedHash)
    val part=File(target.parentFile,target.name+".part")
    val digest=MessageDigest.getInstance("SHA-256")
    RandomAccessFile(part,"rw").use { out ->
        if(out.length()>size)out.setLength(0)
        val prefix=out.length()
        check(target.parentFile!!.usableSpace>size-prefix)
        val buffer=ByteArray(256*1024)
        out.seek(0)
        var remaining=prefix
        while(remaining>0) {
            check(!cancelled())
            val n=minOf(remaining,buffer.size.toLong()).toInt()
            out.readFully(buffer,0,n)
            digest.update(buffer,0,n)
            remaining-=n
        }
        while(out.filePointer<size) {
            check(!cancelled())
            val bytes=fetch(out.filePointer)
            require(bytes.size in 1..maxChunk && bytes.size<=size-out.filePointer)
            check(!cancelled())
            out.write(bytes)
            digest.update(bytes)
        }
        check(!cancelled())
        out.fd.sync()
    }
    if(BridgePairing.format(digest.digest())!=expectedHash) {
        part.delete()
        error("Media checksum mismatch")
    }
    check(!cancelled())
    check(part.renameTo(target))
}

/** Only files explicitly referenced by this pair's local canvas or generated outputs
 * enter the registry. A remote command never supplies a filesystem path. */
internal class StudioMedia(private val context:Context,private val root:File) {
    private val registry=File(root,"sources.json")
    private val sources=if(registry.exists())JSONObject(registry.readText()) else JSONObject()
    // Short-lived stage files are never part of the durable workspace registry.
    private val transientSources=java.util.concurrent.ConcurrentHashMap<String,String>()
    private val references=java.util.concurrent.ConcurrentHashMap<String,String>()
    private val keys=setOf("uri","drawing","soundtrack_wav")
    private fun open(path:String):InputStream = if(path.startsWith("content://"))
        requireNotNull(context.contentResolver.openInputStream(Uri.parse(path)))
        else if(path.startsWith("file://")) File(requireNotNull(Uri.parse(path).path)).inputStream()
        else File(path).inputStream()

    fun publish(path:String):String {
        references[path]?.let{return it}
        val (hash,size)=fingerprint(open(path))
        synchronized(sources) {
            sources.put(hash,path)
            atomicWrite(registry,sources.toString())
        }
        return "studio:$hash:$size".also { references[path]=it }
    }
    /** Raw stage input lives only until the requesting render finishes or falls back. */
    fun transient(file:File):String {
        val (hash,size)=fingerprint(file.inputStream())
        val previous=transientSources.putIfAbsent(hash,file.path)
        require(previous==null || previous==file.path){"Duplicate active stage hash"}
        return "studio:$hash:$size"
    }
    fun releaseTransient(ref:String,file:File) {
        val (hash,_)=parse(ref)
        transientSources.remove(hash,file.path)
    }
    /** Keep the rendered MP4 available if Studio evicts its cache entry. */
    fun keep(file:File):String {
        val (hash,size)=fingerprint(file.inputStream())
        val target=File(root,hash)
        if(!target.exists()) {
            runCatching { java.nio.file.Files.createLink(target.toPath(),file.toPath()) }
                .getOrElse {
                    val temp=File(root,"$hash.output")
                    file.copyTo(temp,true)
                    check(fingerprint(temp.inputStream()).first==hash && temp.renameTo(target))
                }
        }
        synchronized(sources) {
            sources.put(hash,target.path)
            atomicWrite(registry,sources.toString())
        }
        return "studio:$hash:$size"
    }
    fun chunk(hash:String,offset:Long,requested:Int=CHUNK):ByteArray {
        BridgePairing.parse(hash)
        require(offset in 0 until MAX_FILE)
        val stage=transientSources[hash]
        val limit=stageChunkLimit(requested,stage!=null)
        val path=stage ?: synchronized(sources){sources.getString(hash)}
        // Stage files are ordinary local files. Seek straight to the offset
        // and allocate only the requested bytes, rather than copying 1 MiB.
        val file=when {
            path.startsWith("content://")->null
            path.startsWith("file://")->Uri.parse(path).path?.let(::File)
            else->File(path)
        }
        if(file!=null)return RandomAccessFile(file,"r").use { input->
            require(offset<input.length())
            val n=minOf(limit.toLong(),input.length()-offset).toInt()
            input.seek(offset)
            ByteArray(n).also(input::readFully)
        }
        return open(path).use { input ->
            var left=offset
            while(left>0) {
                val skipped=input.skip(left)
                require(skipped>0)
                left-=skipped
            }
            val bytes=ByteArray(CHUNK)
            val n=input.read(bytes)
            require(n>0)
            if(n==bytes.size)bytes else bytes.copyOf(n)
        }
    }
    private fun parse(ref:String):Pair<String,Long> {
        val parts=ref.split(':')
        require(parts.size==3 && parts.first()=="studio")
        BridgePairing.parse(parts[1])
        return parts[1] to parts.last().toLong().also{require(it in 1..MAX_FILE)}
    }
    private fun local(ref:String):String {
        val (hash,_)=parse(ref)
        val path=synchronized(sources){sources.optString(hash)}
        return path.ifEmpty{File(root,hash).path}.also{references[it]=ref}
    }
    fun available(ref:String):Boolean {
        val path=local(ref)
        return path.startsWith("content://") || File(path).isFile
    }
    @Synchronized fun resolve(ref:String,fetch:(String,Long)->ByteArray):String {
        val (hash,size)=parse(ref)
        val path=local(ref)
        if(path==File(root,hash).path && !File(path).exists())receive(File(path),size){fetch(hash,it)}
        check(fingerprint(open(path))==Pair(hash,size)){"Shared media changed"}
        return path
    }
    fun map(flow:JSONObject,export:Boolean,visit:(String)->Unit={}):JSONObject {
        val copy=JSONObject(flow.toString())
        val nodes=copy.getJSONArray("nodes")
        for(i in 0 until nodes.length()) {
            val node=nodes.getJSONObject(i)
            val params=node.getJSONObject("params")
            for(key in keys) {
                val value=params.optString(key)
                if(value.isBlank())continue
                val mapped=if(export)publish(value) else local(value)
                if(!export)visit(value)
                params.put(key,mapped)
            }
        }
        return copy
    }
}
