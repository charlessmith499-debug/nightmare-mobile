"""Apply after the exact 699 ABI113 source staging. Require all anchor counts."""
from pathlib import Path
d=Path('app/src/main/java/com/abrah/nightmare/npu')
p=d/'WanVideoNode.kt'
s=p.read_text()
def edit(old,new,count=1):
    global s
    assert s.count(old)==count,(old,s.count(old))
    s=s.replace(old,new)
edit('''        val raw = File(dir, "wan_$key.nmv")''','''        val persistent = node.type == H3Node.name && partCount > 1 && motion == null && plan == null
        val renderDir = if(persistent) RenderCheckpoint.folder(android.noBackupFilesDir,dir,key) else dir
        val raw = File(renderDir, "wan_$key.nmv")''')
edit('startPng, clipLoras, vaeTile, dir, key, raw,','startPng, clipLoras, vaeTile, renderDir, key, raw,')
edit('            raw.delete()', '            if(!persistent) raw.delete()',2)
edit('        val outFps = if (session != null)', '        var delivered=false\n        val outFps = if (session != null)')
edit('            mapOf(\n                "video" to Value.Video(', '            val result=mapOf(\n                "video" to Value.Video(')
edit('''        } finally {
            session?.close()
            if (followPeople && twoPeople && partCount > 1) {''','''            delivered=true
            result
        } finally {
            session?.close()
            if(delivered && persistent){
                if(File(renderDir,"restored").exists()){
                    RenderCheckpoint.archive(renderDir)
                }else{
                File(renderDir,"wan_$key.parts").delete()
                File(renderDir,"wan_$key.audio").delete()
                File(renderDir,"wan_$key.audio.fmt").delete()
                raw.delete()
                }
                val prefs=com.abrah.nightmare.PowerMonitor.settings(android)
                if(prefs.getString("job","")==key)prefs.edit().remove("job").remove("checkpoint").apply()
            }
            if ((!persistent || delivered) && followPeople && twoPeople && partCount > 1) {''')
edit('''        val resume = WanFun.resumeFrom(marker.takeIf { raw.isFile }?.let { runCatching { it.readText() }.getOrNull() }, n)''','''        val durable = node.type == H3Node.name''')
edit('''        if (resume == null) { audioRaw.delete(); audioFmt.delete() }''','''        val resume = if(durable) try {
            if(!raw.exists() && marker.isFile){
                ctx.say("  Missing RGB. Checking saved video for $key before generation.")
                PreviewRecovery.recover(checkNotNull(ctx.android),key,marker,raw,n,frames,used,w,h,fps,soundtrack!=null){
                    kotlin.coroutines.coroutineContext.ensureActive()
                    kotlin.coroutines.coroutineContext[com.abrah.nightmare.PartGuard]?.awaitClear()
                }?.let { ctx.say("  $it") }
            }
            RenderCheckpoint.restore(marker,raw,audioRaw,audioFmt,n,frames,bytes.toLong(),HEADER_BYTES,used,w,h,fps,soundtrack!=null)
            ?.let { it[0] to it[1] }
        } catch(e:java.io.IOException){
            Log.e(TAG,"Checkpoint recovery failed: ${e.message}",e)
            ctx.say("  ${e.message}")
            throw e
        }
            else WanFun.resumeFrom(marker.takeIf { raw.isFile }?.let { runCatching { it.readText() }.getOrNull() },n)
        fun progress(done:Int){
            if(!durable)return
            com.abrah.nightmare.RunWakeLock.progress()
            val line="$done/$n saved · ${n-done} remaining · seed $used"
            com.abrah.nightmare.PowerMonitor.progress=line
            ctx.android?.let { platform ->
                com.abrah.nightmare.PowerMonitor.settings(platform).edit()
                    .putString("job",key).putString("checkpoint",line).apply()
            }
        }
        progress(resume?.first ?: 0)
        if (resume == null) { audioRaw.delete(); audioFmt.delete() }''')
edit('if (resume != null && pi < resume.first) continue','if (resume != null && pi < resume.first) continue\n                kotlin.coroutines.coroutineContext[com.abrah.nightmare.PartGuard]?.awaitClear()',2)
edit('''                    suspend fun renderPart(shotPrompt: String, shotSeed: Long): Ops.Clip = unwrap(''','''                    suspend fun renderPart(shotPrompt: String, shotSeed: Long): Ops.Clip {
                        kotlin.coroutines.coroutineContext[com.abrah.nightmare.PartGuard]?.awaitClear()
                        return unwrap(''')
edit('''                    val shotSeed = H3ShotSeeds.seed''','''                    }
                    val shotSeed = H3ShotSeeds.seed''')
edit('''                    marker.writeText("${pi + 1} $total")
                    showSoFar''','''                    if(durable){
                        check(total==1L+(pi+1L)*(frames-1L)){"Unexpected frame count. Previous checkpoint retained."}
                        RenderCheckpoint.save(marker,raw,pi+1,total,audioRaw,audioFmt,used,frames,bytes.toLong())
                        progress(pi+1)
                    }else marker.writeText("${pi + 1} $total")
                    showSoFar'''.replace('total==1L','total.toLong()==1L'))
edit('''        marker.delete()
        val sound = if (soundtrack == null) AudioMux.finishParts(audioRaw, audioFmt, File(raw.path + ".pcm"))''','''        if(!durable)marker.delete()
        val sound = if (soundtrack == null) AudioMux.finishParts(audioRaw, audioFmt, File(raw.path + ".pcm"),durable)''')
p.write_text(s)
p=d/'AudioMux.kt'
s=p.read_text()
edit('fun finishParts(into: File, fmt: File, out: File): File?', 'fun finishParts(into: File, fmt: File, out: File, retain:Boolean=false): File?')
edit('        into.delete()\n        fmt.delete()', '        if(!retain){into.delete();fmt.delete()}')
edit('fmt.writeText(','RenderCheckpoint.atomic(fmt,')
p.write_text(s)
