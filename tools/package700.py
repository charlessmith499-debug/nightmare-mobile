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

# Diagnostic 703. Apply after the verified 702 overlay and guard every integration point.
p=d/'WanVideoNode.kt'
s=p.read_text()
old=s[s.index('        // H3 AV: numbered shots'):s.index('        val soundtrackSource =')]
assert 'H3ShotPlan.compile(pos.text, frames, H3.fps)' in old and 'H3Prompt.forPart' in old
# Preserve the staged production planner including manual prompts, guidance and seed policy.
assert old.count('val partPrompts =') == old.count('val partCount =') == 1
production = old.replace('val shotPlan = if (', 'val shotPlan = if (sequence == null && ') \
    .replace('val partCount = ', 'val partCount = sequence?.range?.count() ?: ') \
    .replace('val basePartPrompts = ', 'val basePartPrompts = if (sequence != null) emptyList() else ') \
    .replace('val partPrompts = ', 'val partPrompts = allPrompts?.subList(offset, offset+partCount) ?: ')
edit(old,'''        val sequence = if (node.type == H3Node.name && driving == null && frames > 1 &&
            H3Review.nextRun.compareAndSet(true,false))
            requireNotNull(H3Review.resolve(pos.text,p[WanParts.PART_PROMPTS],p[WanParts.PARTS]?.toInt() ?: 1,frames,fps,
                H3ReferenceSheet.POSE in studioRoles)) { "No diagnostic sequence found. Review cancelled." } else null
        val offset = (sequence?.range?.first ?: 1)-1
        val orderedRoles = H3ReferenceSheet.ports.filter { it in studioRoles }
        val allPrompts = sequence?.shots?.mapIndexed { i,shot ->
            H3Sequence.condition(shot,sequence.roles(orderedRoles,i),followPeople,sequence.source)
        }
''' + production + '''        val timelineCount = sequence?.shots?.size ?: partCount
''')
edit('"h3-soundtrack"), partCount,','"h3-soundtrack"), timelineCount,')
edit('audio.requireCoverage(partCount,','audio.requireCoverage(timelineCount,')
edit('                "h3_follow_policy=7"', '''                sequence?.let { H3Review.hash(it.address()+"|$fps|$shotSeedStrategy|$clipLoras|$allPrompts|ABI113") },
                "h3_follow_policy=7"''')
edit('        val renderDir = if(persistent)', '''        if(sequence!=null){
            ctx.say("H3 ${sequence.source} $timelineCount shots / ${sequence.total} frames • diagnostic ${sequence.range}")
            H3Review.preflight(android,key,sequence,requireNotNull(allPrompts),orderedRoles,avReferences,used,shotSeedStrategy,
                soundtrackFingerprint,neg.text,"${spec.id} ${w}x$h $frames frames @ $fps | $clipLoras | ABI113 | ${prof.steps} ${prof.sampler} | ${ref2vRecipeActive?.sigmas}")
        }
        val renderDir = if(persistent)''')
edit('shotSeedStrategy = shotSeedStrategy,','shotSeedStrategy = shotSeedStrategy, sequence=sequence, roles=orderedRoles,')
edit('        shotSeedStrategy: String = H3ShotSeeds.SEQUENTIAL,','''        shotSeedStrategy: String = H3ShotSeeds.SEQUENTIAL,
        sequence:H3Sequence.Plan?=null, roles:List<String> = emptyList(),''')
edit('        progress(resume?.first ?: 0)','''        if(sequence!=null)H3Review.verify(dir,sequence,resume?.first ?: 0)
        progress(resume?.first ?: 0)''')
edit('                val partRaw = File(dir, "wan_${key}_p$pi.nmv")','''                val globalIndex=pi+(sequence?.range?.first ?: 1)-1
                val selected=sequence?.indices(roles,globalIndex)?.map { avReferences[it] } ?: avReferences
                val partRaw = File(dir, "wan_${key}_p$pi.nmv")''')
edit('''                        return unwrap(
                        ctx.host.videoAv(
                            prompt = if (soundtrack != null) H3AudioPrompt.apply(shotPrompt) else shotPrompt,''','''                        val effective=if(soundtrack!=null)H3AudioPrompt.apply(shotPrompt) else shotPrompt
                        val window=soundtrack?.window(globalIndex,frames,fps)
                        if(sequence!=null)H3Review.dispatch(partRaw.absolutePath,globalIndex+1,effective,negative,shotSeed,start,
                            sequence.roles(roles,globalIndex),window,shotPrompt!=prompts[pi])
                        return unwrap(
                        ctx.host.videoAv(
                            prompt = effective,''')
edit('''                            avReferences = avReferences,
                            referenceAudio = soundtrack?.window(pi, frames, fps),''','''                            avReferences = selected,
                            referenceAudio = window,''')
edit('H3ShotSeeds.seed(used, pi, shotSeedStrategy)','H3ShotSeeds.seed(used, globalIndex, shotSeedStrategy)')
edit('                    ms += c.serverMs\n                    check(c.width == w && c.height == h) { "part','''                    if(sequence!=null){
                        check(c.width==w && c.height==h && c.frames==frames)
                        H3Review.approve(sequence.shots[globalIndex],partRaw,w,h,c.serverMs,dir,pi)
                        kotlin.coroutines.coroutineContext.ensureActive()
                        kotlin.coroutines.coroutineContext[com.abrah.nightmare.PartGuard]?.awaitClear()
                    }
                    ms += c.serverMs
                    check(c.width == w && c.height == h) { "part''')
edit('                        progress(pi+1)','''                        if(sequence!=null)H3Review.event("COMMITTED shot=${globalIndex+1} state=${sequence.shots[globalIndex].after} journal="+marker.readLines().last())
                        progress(pi+1)''')
edit('        } finally { preparedSoundtrack?.close() }','        } finally { if(sequence!=null)H3Review.finishForPlan(sequence); preparedSoundtrack?.close() }')
edit('H3SoundtrackMux.replace(out, audio, clip.frames, fps,','H3SoundtrackMux.replace(out, audio, clip.frames, fps, offset.toLong()*(frames-1),')
p.write_text(s)
p=d/'H3SoundtrackMux.kt'
s=p.read_text()
edit('frames: Int, fps: Int,','frames: Int, fps: Int, offset:Long=0,')
edit('        val samples = H3Soundtrack.sampleAt(frames.toLong(), fps, soundtrack.rate)','''        val first = H3Soundtrack.sampleAt(offset,fps,soundtrack.rate)
        val samples = H3Soundtrack.sampleAt(offset+frames, fps, soundtrack.rate)-first
        require(first+samples<=soundtrack.sampleFrames)''')
edit('soundtrack.readFrames(fed,','soundtrack.readFrames(first+fed,')
p.write_text(s)
p=d.parent/'Backend.kt'
s=p.read_text()
edit('            return Backend.postSse("/video", request,','''            com.abrah.nightmare.npu.H3Review.serialized(out,request)
            return Backend.postSse("/video", request,''')
p.write_text(s)
p=d.parent/'canvas/RunLog.kt'
s=p.read_text()
edit('private fun logText(state:', 'internal fun logText(state:')
p.write_text(s)
p=d.parent/'canvas/CanvasScreen.kt'
s=p.read_text()
edit('        if (!folded) RunLogPanel(','''        val liveClipboard=androidx.compose.ui.platform.LocalClipboardManager.current
        val liveMs=rememberRunElapsed(runLog)
        com.abrah.nightmare.ui.H3Diagnostics("running=${runLog.running} elapsed_ms=$liveMs",
            { liveClipboard.setText(androidx.compose.ui.text.AnnotatedString(logText(runLog,liveMs))) },{ logText(runLog,liveMs) })
        if (!folded) RunLogPanel(''')
p.write_text(s)
