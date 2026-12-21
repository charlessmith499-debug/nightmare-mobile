"""Apply opt-in Director ZIP import AFTER the pinned ABI114 Android staging.

Run only on the already staged source tree. Exact-once anchors refuse drift;
the baseline importer, legacy guide ports, native engine and signing are unchanged.
No APK is built or published by this script.
"""
from pathlib import Path
import shutil
import sys

root=Path(sys.argv[1])
src=root/"app/src/main/java/com/abrah/nightmare"
staged=root/"tools/director_stage/DirectorNativeGuides.kt"
changes={}
def replace(rel,old,new):
    path=src/rel
    text=changes.get(path,path.read_text(encoding="utf-8"))
    assert text.count(old)==1,(str(path),text.count(old),old[:100])
    changes[path]=text.replace(old,new,1)

guide="npu/H3Guides.kt"
replace(guide,
    "data class Plan(val cues:List<Cue>,val images:Map<String,Ops.AvReference>,val motion:Boolean) {",
    "data class Plan(val cues:List<Cue>,val images:Map<String,Ops.AvReference>,val motion:Boolean, val director:DirectorNativeGuides?=null) {")
replace(guide,
    "fun shot(number:Int) = cues.filter { it.shot==number }.map { images.getValue(it.port).copy(frameIndex=it.frame) }",
    "fun shot(number:Int) = director?.shot(number) ?: cues.filter { it.shot==number }.map { images.getValue(it.port).copy(frameIndex=it.frame) }")
replace(guide,
    "fun address() = if(!motion && cues.isEmpty()) null else H3Review.hash(",
    "fun address() = if(director!=null) H3Review.hash(director.address()) else if(!motion && cues.isEmpty()) null else H3Review.hash(")

# Same request contract for ordinary H3; Director cuts have no motion history,
# and only the current scene environment joins the immutable identity inputs.
replace(guide,
    "if(motion && number>1) history.map { it.frameIndex } == listOf(-2,-1) else history.isEmpty()",
    "if((director?.historyCount(number) ?: (if(motion && number>1) 2 else 0))==2) history.map { it.frameIndex } == listOf(-2,-1) else history.isEmpty()")
replace(guide,
    "return refs + history + shot(number)",
    "return (director?.referenceInputs(refs,number) ?: refs) + history + shot(number)")

wan="npu/WanVideoNode.kt"
replace(wan,
    '        val studioRoles = if (node.type == H3Node.name) H3ReferenceSheet.ports.filter { inputs[it] != null }.toSet() else emptySet()',
    """        val directorId = if(node.type==H3Node.name) node.params[DirectorProjectStore.PROJECT_PARAM]?.takeIf { it.isNotBlank() } else null
        val directorProject = directorId?.let { DirectorProjectStore.open(android,it) }
        val studioRoles = if (node.type == H3Node.name) H3ReferenceSheet.ports.filter { inputs[it] != null }.toSet() else emptySet()
        require(directorProject==null || (H3ReferenceSheet.POSE !in studioRoles && H3ReferenceSheet.ENVIRONMENT !in studioRoles)) {
            "Director supplies scene backgrounds and timed pose guides; remove separate legacy pose/environment wires."
        }
        val directorGuideSource=directorProject?.let {
            DirectorNativeGuides(it.bundle,it.root,w,h,p[H3Guides.MOTION]=="true")
        }""")
replace(wan,
    'H3ReferenceSheet.applyGuidance(basePrompt, studioRoles, independent = true)',
    'H3ReferenceSheet.applyGuidance(basePrompt, directorGuideSource?.roles(studioRoles,1) ?: studioRoles, independent = true)')
replace(wan,
    '        if (smooth && FrameInterp.tierFor() == null) {',
    """        require(directorGuideSource?.hasCuts!=true || !smooth) { "Disable smooth interpolation for Director scene cuts." }
        if (smooth && FrameInterp.tierFor() == null) {""")
# The actual map is replaced as one exact anchor to preserve all non-Director prompts.
replace(wan,
    'val referencedParts = if (studio) basePartPrompts.map { H3ReferenceSheet.applyGuidance(it, studioRoles, independent = true) } else basePartPrompts',
    'val referencedParts = if (studio) basePartPrompts.mapIndexed { i, prompt -> H3ReferenceSheet.applyGuidance(prompt, directorGuideSource?.roles(studioRoles,i+1) ?: studioRoles, independent = true) } else basePartPrompts')
anchor="""        val guidePorts = H3Guides.ports.filter { inputs[it]!=null }.toSet()
        val cues = H3Guides.parse(p,guidePorts,timelineCount,frames,startPng!=null,motionContext)
        if(motionContext || cues.isNotEmpty()) {"""
replace(wan,anchor,"""        val guidePorts = H3Guides.ports.filter { inputs[it]!=null }.toSet()
        directorProject?.let { project ->
            require(sequence==null && !shortTest && driving==null && startPng==null && guidePorts.isEmpty()) {
                "Director uses normal automatic shots, its own timed guides, and no separate first-frame input."
            }
            val bundle=project.bundle
            require(bundle.masterPrompt.trim()==pos.text.trim() && bundle.shots.size==timelineCount &&
                bundle.frames==1+timelineCount*(frames-1) && fps==DirectorShotBundle.FPS) {
                "Director timeline differs from the prompt or video settings; re-export or restore the matching settings."
            }
            val ids=bundle.shots.flatMap { it.poses }.flatMap { it.actors }.map { it.id }.distinct()
            require(ids.size in 1..2 && H3ReferenceSheet.CHARACTER_1 in studioRoles &&
                (ids.size<2 || H3ReferenceSheet.CHARACTER_2 in studioRoles) &&
                studioRoles.size==ids.size) {
                "Assign the matching Director character reference photos before rendering (two H3 identity slots)."
            }
            require(bundle.shots.all { shot -> shot.poses.all { pose -> pose.actors.map { it.id }.toSet()==ids.toSet() } }) {
                "This Director bridge keeps the same one or two referenced actors throughout the project. Actor entry/exit needs separate validation."
            }
            ctx.say("  Director: ${bundle.shots.size} shots, ${directorGuideSource?.cuts?.size ?: 0} scene cuts, file-backed timed guides")
        }
        val cues = H3Guides.parse(p,guidePorts,timelineCount,frames,startPng!=null,motionContext)
        fun directorGuideCount(shot:Int)=directorGuideSource?.count(shot) ?: cues.count { it.shot==shot }
        fun historyCount(shot:Int)=directorGuideSource?.historyCount(shot) ?: (if(motionContext && shot>1) 2 else 0)
        fun environmentPixels(shot:Int)=directorGuideSource?.environmentPixels(shot) ?: 0L
        if(motionContext || cues.isNotEmpty() || directorGuideSource!=null) {""")
replace(wan,
    """            val extra = (1..timelineCount).maxOf { shot ->
                cues.count { it.shot==shot } + if(motionContext && shot>1) 2 else 0
            }
            require(avReferences.sumOf { it.width.toLong()*it.height }+extra*w.toLong()*h <= 2097152L) {""",
    """            val extraPixels = (1..timelineCount).maxOf { shot ->
                (directorGuideCount(shot)+historyCount(shot))*w.toLong()*h + environmentPixels(shot)
            }
            require(avReferences.sumOf { it.width.toLong()*it.height }+extraPixels <= 2097152L) {""")
replace(wan,
    """            H3Guides.pixels(requireNotNull(ctx.images.get(image.id)) { "$port is missing" },w,h)
        },motionContext)""",
    """            H3Guides.pixels(requireNotNull(ctx.images.get(image.id)) { "$port is missing" },w,h)
        },motionContext,directorGuideSource)""")
replace(wan,
    'val referenceVisual = avReferences.sumOf { (it.width.toLong() / 32) * (it.height / 32) }',
    'val referenceVisual = avReferences.sumOf { (it.width.toLong() / 32) * (it.height / 32) } + (1..timelineCount).maxOf { environmentPixels(it)/1024L }')
replace(wan,
    '(cues.count { it.shot==shot } + if(motionContext && shot>1) 2 else 0) * (w.toLong()/32) * (h/32)',
    '(directorGuideCount(shot)+historyCount(shot)) * (w.toLong()/32) * (h/32)')

# On a cut we retain append-only checkpoints and apply cut frame zero only to
# previews/encoding using the recoverable overlay; real H3 frame history is reset.
replace(wan,
    '        val audioFmt = File(dir, "wan_$key.audio.fmt")\n        val resume = if(durable) try {',
    """        val audioFmt = File(dir, "wan_$key.audio.fmt")
        val cutOverlay=guidePlan.director?.overlay(raw)
        val resume = if(durable) try {
            cutOverlay?.restore()
            require(cutOverlay==null || raw.exists() || !marker.isFile) {
                "Director multi-scene resume needs the original RGB checkpoint, not a lossy preview."
            }""")
replace(wan,
    '        if(sequence!=null)H3Review.verify(dir,sequence,resume?.first ?: 0)',
    """        cutOverlay?.reconcile(resume?.first ?: 0)
        if(sequence!=null)H3Review.verify(dir,sequence,resume?.first ?: 0)""")
replace(wan,
    """                // ⚠ The anchor is frame 0, and the smoothing restarts from the last frame the clip has.
                if (keepColours) {
                    all.seek(HEADER_BYTES.toLong()); all.readFully(buf)""",
    """                // Restore the current scene's colour anchor, not a previous location.
                if (keepColours) {
                    val sceneFrame=guidePlan.director?.sceneStartFrame(resume.first) ?: 0
                    if(sceneFrame>0) {
                        cutOverlay!!.incoming(sceneFrame/(frames-1)+1).copyInto(buf)
                    } else {
                        all.seek(HEADER_BYTES.toLong()); all.readFully(buf)
                    }""")
# Guard resume of a prior-scene endpoint only when it is actually a continuation anchor.
replace(wan,
    '                if (guardPair) {\n                    kotlin.coroutines.coroutineContext[com.abrah.nightmare.PartGuard]?.awaitClear()',
    '                if (guardPair && guidePlan.director?.isCut(resume.first+1)!=true) {\n                    kotlin.coroutines.coroutineContext[com.abrah.nightmare.PartGuard]?.awaitClear()')
# Both loop versions have earlier start frame snippets: select the one in runParts by its exact comment.
replace(wan,
    """                if (pi > 0) {
                    all.seek(HEADER_BYTES + (total - 1).toLong() * bytes)
                    all.readFully(buf)
                    start = pngOfRgb(buf, w, h)
                    // ⭐ 8 Gen 3:""",
    """                val sceneCut=guidePlan.director?.isCut(pi+1)==true
                if(sceneCut){
                    start=null
                    lock=null
                    ctx.say("  Director: independent scene opening at shot ${pi+1}")
                }
                if (pi > 0 && !sceneCut) {
                    all.seek(HEADER_BYTES + (total - 1).toLong() * bytes)
                    all.readFully(buf)
                    start = pngOfRgb(buf, w, h)
                    // ⭐ 8 Gen 3:""")
replace(wan,
    'val history = if(pi>0) guidePlan.history(all,HEADER_BYTES.toLong(),total,w,h) else emptyList()',
    'val history = if(pi>0 && !sceneCut) guidePlan.history(all,HEADER_BYTES.toLong(),total,w,h) else emptyList()')
# When the next shot cuts, no framing endpoint continuity is required. Retain per-shot validation.
replace(wan,
    'continuation = pi < n - 1, transitionStart = H3FollowPerson.transitionStart(shotPrompt)',
    'continuation = pi < n - 1 && guidePlan.director?.isCut(pi+2)!=true, transitionStart = H3FollowPerson.transitionStart(shotPrompt)')
replace(wan,
    'continuation = pi < n - 1)\n                                diagnosticEvidence',
    'continuation = pi < n - 1 && guidePlan.director?.isCut(pi+2)!=true)\n                                diagnosticEvidence')
replace(wan,
    """                    RandomAccessFile(partRaw, "r").use { f ->
                        // ⚠ A later part's frame 0 IS its start picture, the clip's last frame: dropped, not shown twice.
                        for (k in (if (pi == 0) 0 else 1) until c.frames) {""",
    """                    RandomAccessFile(partRaw, "r").use { f ->
                        if(sceneCut){
                            check(c.frames==frames) { "Unexpected scene cut frame count." }
                            // Do not overwrite the previous committed frame. Save incoming frame zero
                            // before appending the remaining frames; overlay publication follows commit.
                            f.seek(HEADER_BYTES.toLong()); f.readFully(buf)
                            cutOverlay!!.capture(pi+1,buf)
                            if(keepColours)lock=WanParts.Lock(WanParts.stats(buf))
                        }
                        // One shared boundary per shot; at a cut the overlay owns frame zero.
                        for (k in (if (pi == 0) 0 else 1) until c.frames) {""")
replace(wan,
    '                    showSoFar(ctx, all, raw, w, h, total, fps, key, pi, n)',
    """                    try {
                        cutOverlay?.apply(pi+1)
                        showSoFar(ctx, all, raw, w, h, total, fps, key, pi, n)
                    } finally { cutOverlay?.restore() }""")
# Final encode includes scan, local or peer encoder, and the original global source soundtrack.
replace(wan,
    '        var delivered=false\n        val outFps =',
    '        var delivered=false\n        val finalCutOverlay=directorGuideSource?.overlay(raw)\n        val outFps =')
replace(wan,
    '            bridgeGate?.finishPreview()\n            bridgeGate?.checkpoint()\n            val encodingStart=',
    '            bridgeGate?.finishPreview()\n            bridgeGate?.checkpoint()\n            finalCutOverlay?.apply(partCount)\n            val encodingStart=')
replace(wan,
    '            session?.close()\n            if(delivered && persistent){',
    '            session?.close()\n            finalCutOverlay?.restore()\n            if(delivered && persistent){')
replace(wan,
    '                File(renderDir,"wan_$key.audio.fmt").delete()\n                raw.delete()',
    """                File(renderDir,"wan_$key.audio.fmt").delete()
                raw.delete()
                if(!raw.exists() && !File(renderDir,"wan_$key.parts").exists()) {
                    runCatching { finalCutOverlay?.cleanup() }.onFailure { ctx.warn("Director cut checkpoint cleanup deferred") }
                }""")
# Route a ZIP through the dedicated reader before old JSON/PNG import. The old import
# body remains inside an Elvis fallback; existing unsaved-work guards and store.save stay.
vm="HarnessViewModel.kt"
replace(vm,'''                val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: throw java.io.IOException("could not read that file")
                //''','''                val loaded = com.abrah.nightmare.npu.DirectorProjectStore.tryImport(ctx,uri) ?: run {
                val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: throw java.io.IOException("could not read that file")
                //''')
replace(vm,'''                val loaded = foreign?.let { r ->
                    com.abrah.nightmare.canvas.LoadedWorkflow(pictureParamsFlow(r), emptyList(), notes = listOf(pictureParamsLine(r)))
                }
                    ?: com.abrah.nightmare.canvas.workflowFromJson(text!!)
                val base =''','''                foreign?.let { r ->
                    com.abrah.nightmare.canvas.LoadedWorkflow(pictureParamsFlow(r), emptyList(), notes = listOf(pictureParamsLine(r)))
                }
                    ?: com.abrah.nightmare.canvas.workflowFromJson(text!!)
                }
                val base =''')
replace("MainActivity.kt",
    'flowPicker.launch(arrayOf("application/json", "application/octet-stream", "image/png"))',
    'flowPicker.launch(arrayOf("application/json", "application/octet-stream", "image/png", "application/zip"))')

assert staged.is_file(),str(staged)
target=src/"npu/DirectorNativeGuides.kt"
assert not target.exists(),"Director native provider already staged"
# Only write once ALL assertions have passed. No partial patch when an anchor changes.
for path,text in changes.items():path.write_text(text,encoding="utf-8")
shutil.copyfile(staged,target)
print("Staged Director optional guide provider, exact count budgeting and existing workflow import route; legacy code preserved.")
