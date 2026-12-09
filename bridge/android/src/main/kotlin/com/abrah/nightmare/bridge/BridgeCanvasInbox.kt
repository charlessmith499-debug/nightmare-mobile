package com.abrah.nightmare.bridge

import android.content.Context
import java.io.File
import java.util.UUID

/** Only verified controller results enter this local inbox. Never accept a remote
 * path, and never overwrite an existing canvas or media file. */
internal object BridgeCanvasInbox {
    data class Pending(val file:File,val kind:BridgeGenerateJob.Kind)
    private fun prefs(context:Context)=context.getSharedPreferences("duo_canvas_inbox",Context.MODE_PRIVATE)
    private fun root(context:Context)=File(context.filesDir,"duo-imported-media").apply{mkdirs()}
    @Synchronized fun enqueue(context:Context,source:File,kind:BridgeGenerateJob.Kind):Pending {
        require(source.isFile && source.length() in 12L..BridgeArtifactStream.MAX_BYTES)
        require(peek(context)==null){"Open the canvas to accept the previous remote result first"}
        val dir=root(context)
        require(dir.usableSpace>=source.length()+16L*1024*1024)
        val name="duo-"+UUID.randomUUID().toString()+if(kind==BridgeGenerateJob.Kind.IMAGE)".png" else ".mp4"
        val temp=File(dir,name+".part")
        val dest=File(dir,name)
        try {
            source.inputStream().use{input->temp.outputStream().use{out->
                val buffer=ByteArray(BridgeArtifactStream.CHUNK)
                var total=0L
                while(true){
                    check(!Thread.currentThread().isInterrupted)
                    val n=input.read(buffer);if(n<0)break
                    total+=n;require(total<=BridgeArtifactStream.MAX_BYTES);out.write(buffer,0,n)
                }
                require(total==source.length())
            }}
            check(temp.renameTo(dest))
            check(prefs(context).edit().putString("file",name).putString("kind",kind.name).commit())
            return Pending(dest,kind)
        } catch(e:Throwable){dest.delete();throw e}
        finally{temp.delete()}
    }
    @Synchronized fun peek(context:Context):Pending? {
        val p=prefs(context)
        val name=p.getString("file",null) ?: return null
        require(name.matches(Regex("duo-[0-9a-f-]{36}\\.(png|mp4)")))
        val kind=BridgeGenerateJob.Kind.valueOf(requireNotNull(p.getString("kind",null)))
        val f=File(root(context),name)
        require(f.isFile && f.length()>0)
        return Pending(f,kind)
    }
    @Synchronized fun acknowledge(context:Context,pending:Pending) {
        check(peek(context)==pending)
        check(prefs(context).edit().clear().commit())
    }
}
