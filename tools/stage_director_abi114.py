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

wan="npu/WanVideoNode.kt"
anchor='''        val guidePorts = H3Guides.ports.filter { inputs[it]!=null }.toSet()
        val cues = H3Guides.parse(p,guidePorts,timelineCount,frames,startPng!=null,motionContext)
        if(motionContext || cues.isNotEmpty()) {'''
replace(wan,anchor,'''        val guidePorts = H3Guides.ports.filter { inputs[it]!=null }.toSet()
        val directorId = if(node.type==H3Node.name) node.params[DirectorProjectStore.PROJECT_PARAM]?.takeIf { it.isNotBlank() } else null
        val directorGuideSource = directorId?.let { id ->
            require(sequence==null && !shortTest && driving==null && startPng==null && guidePorts.isEmpty()) {
                "Director uses normal automatic shots, its own timed guides, and no separate first-frame input."
            }
            val project=DirectorProjectStore.open(android,id)
            val bundle=project.bundle
            require(bundle.masterPrompt.trim()==pos.text.trim() && bundle.shots.size==timelineCount &&
                bundle.frames==1+timelineCount*(frames-1) && fps==DirectorShotBundle.FPS) {
                "Director timeline differs from the prompt or video settings; re-export or restore the matching settings."
            }
            val ids=bundle.shots.flatMap { it.poses }.flatMap { it.actors }.map { it.id }.distinct()
            require(ids.size<=2 && (ids.isEmpty() || "reference" in studioRoles) &&
                (ids.size<2 || "reference_character_2" in studioRoles)) {
                "Assign the matching Director character reference photos before rendering (two H3 identity slots)."
            }
            require("reference_pose" !in studioRoles && bundle.shots.flatMap { it.poses }.map { it.environment }.distinct().size<=1) {
                "Director timed poses must not be wired as identity references; separate scene backgrounds into scene groups."
            }
            ctx.say("  Director: ${bundle.shots.size} shots, file-backed per-shot pose guides")
            DirectorNativeGuides(bundle,project.root,w,h,motionContext)
        }
        val cues = H3Guides.parse(p,guidePorts,timelineCount,frames,startPng!=null,motionContext)
        fun directorGuideCount(shot:Int)=directorGuideSource?.count(shot) ?: cues.count { it.shot==shot }
        if(motionContext || cues.isNotEmpty() || directorGuideSource!=null) {''')
# The same count expression appears twice (pixels and visual tokens). Both must be updated.
path=src/wan
text=changes[path]
old="cues.count { it.shot==shot } + if(motionContext && shot>1) 2 else 0"
assert text.count(old)==2,(str(path),text.count(old),"guide budget")
changes[path]=text.replace(old,"directorGuideCount(shot) + if(motionContext && shot>1) 2 else 0")
replace(wan,
    '''            H3Guides.pixels(requireNotNull(ctx.images.get(image.id)) { "$port is missing" },w,h)
        },motionContext)''',
    '''            H3Guides.pixels(requireNotNull(ctx.images.get(image.id)) { "$port is missing" },w,h)
        },motionContext,directorGuideSource)''')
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
