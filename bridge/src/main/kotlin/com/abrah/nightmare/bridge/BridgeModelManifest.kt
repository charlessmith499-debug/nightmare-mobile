package com.abrah.nightmare.bridge

import java.io.File
import java.security.MessageDigest

/** Exact byte compatibility, not model name/size matching. Local paths never
 * enter the resulting fingerprint or the wire protocol. */
internal object BridgeModelManifest {
    data class Entry(val name:String,val file:File)
    private fun digestFile(file:File):ByteArray {
        require(file.isFile && file.length()>=0)
        val length=file.length();val modified=file.lastModified()
        val sha=MessageDigest.getInstance("SHA-256")
        var total=0L
        file.inputStream().buffered().use { input ->
            val buffer=ByteArray(256*1024)
            while(true) {
                check(!Thread.currentThread().isInterrupted)
                val n=input.read(buffer)
                if(n<0)break
                total+=n;sha.update(buffer,0,n)
            }
        }
        require(total==length && file.length()==length && file.lastModified()==modified) { "Artifact changed during verification" }
        return sha.digest()
    }
    fun files(root:File,prefix:String,max:Int=512):List<Entry> {
        require(root.isDirectory && prefix.matches(Regex("[a-z0-9_-]+")))
        val base=root.canonicalFile
        val entries=ArrayList<Entry>()
        fun visit(dir:File,depth:Int) {
            require(depth<=12)
            for(f in requireNotNull(dir.listFiles())) {
                require(f.absoluteFile==f.canonicalFile && f.canonicalPath.startsWith(base.path+File.separator)) { "Linked or outside artifact" }
                if(f.isDirectory)visit(f,depth+1)
                else {
                    require(f.isFile && !f.name.endsWith(".part") && !f.name.endsWith(".tmp"))
                    entries.add(Entry(prefix+"/"+f.relativeTo(base).invariantSeparatorsPath,f))
                    require(entries.size<=max)
                }
            }
        }
        visit(base,0)
        require(entries.isNotEmpty())
        return entries
    }
    fun fingerprint(metadata:List<String>,entries:List<Entry>):String {
        require(metadata.size in 1..32 && metadata.all{it.length in 1..1024})
        require(entries.size in 1..1024 && entries.map{it.name}.toSet().size==entries.size)
        val digest=MessageDigest.getInstance("SHA-256")
        fun field(bytes:ByteArray) {
            digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array());digest.update(bytes)
        }
        field("duo-model-manifest-v1".toByteArray(Charsets.UTF_8))
        field(metadata.size.toString().toByteArray(Charsets.US_ASCII))
        metadata.forEach{field(it.toByteArray(Charsets.UTF_8))}
        field(entries.size.toString().toByteArray(Charsets.US_ASCII))
        for(e in entries.sortedBy{it.name}) {
            require(e.name.length in 1..512 && !e.name.startsWith("/") &&
                e.name.split('/').none{it==".." || it=="." || it.isEmpty()})
            field(e.name.toByteArray(Charsets.UTF_8))
            field(digestFile(e.file))
        }
        return BridgePairing.format(digest.digest())
    }
}
