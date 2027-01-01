#!/usr/bin/env python3
"""Compose Director onto the reconstructed signed H3 Studio production sources.

Run only AFTER the historical production patches, before compilation. Shared
source is merged against the actual common ancestor, never replaced wholesale.
A missing anchor or conflict is fatal; no package assembly or signing here.
"""
import argparse
from pathlib import Path
import shutil
import subprocess
import tempfile
import xml.etree.ElementTree as ET

COMMON = "d63ec273a1e49b7d6b7e47c5400988d249c74803"
JAVA = Path("app/src/main/java/com/abrah/nightmare")
TEST = Path("app/src/test/java/com/abrah/nightmare")


def once(source, old, new):
    count = source.count(old)
    if count != 1:
        raise RuntimeError(f"Expected one production anchor, found {count}: {old[:160]}")
    return source.replace(old, new, 1)


def cut(source, start, end):
    i = source.index(start)
    j = source.index(end, i + len(start))
    return source[:i] + source[j:]


def edit(root, path, transform):
    p = root / path
    p.write_text(transform(p.read_text(encoding="utf-8")), encoding="utf-8")


def merge_shared(studio, director, path, fixture_base=None):
    with tempfile.TemporaryDirectory() as tmp:
        base = Path(tmp) / "base"
        if fixture_base:
            base.write_bytes((fixture_base / path.name).read_bytes())
        else:
            base.write_bytes(subprocess.check_output(["git", "-C", str(studio), "show", f"{COMMON}:{path}"]))
        merged = subprocess.run(["git", "merge-file", "-p", str(studio/path), str(base), str(director/path)], capture_output=True)
        if merged.returncode:
            raise RuntimeError(f"Shared source conflict: {path}\n{merged.stderr.decode(errors='replace')}")
        (studio/path).write_bytes(merged.stdout)


def main_activity(s):
    s = once(s,'    var directorRuntimeOpen by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }\n','')
    s = once(s,'LaunchedEffect(directorBridge.connected, directorBridge.connectionEpoch, directorH3,\n        directorBridge.nativeActivationEpoch)', 'LaunchedEffect(directorBridge.connected, directorBridge.connectionEpoch, directorH3)')
    s = once(s,'com.abrah.nightmare.DirectorAbi113Bundle.activeRuntimeVerified(directorAndroidContext)', 'com.abrah.nightmare.npu.DirectorStudioRuntime.ready(directorAndroidContext)')
    s = cut(s, '    if (directorRuntimeOpen) {\n', '    // ⭐')
    s = once(s,'            onDirectorRuntime = { openLater { directorRuntimeOpen = true } },\n','')
    return s


def bridge_panel(s):
    for line in ['import android.net.Uri\n','import com.abrah.nightmare.DirectorAbi113Bundle\n','import com.abrah.nightmare.BackendProcess\n']:
        s = once(s,line,'')
    s = cut(s,'    var nativeBundleMessage by mutableStateOf','    fun discover()')
    s = s[:s.index('/** Runtime installation is deliberately separate from the bridge controls. */')]
    s = once(s,'                if (bridge.nativeBundleMessage.isNotEmpty()) Text(bridge.nativeBundleMessage)\n','')
    s = once(s,'Director is waiting for the verified paired ABI 113 runtime.','Director is waiting for the verified bundled H3 Studio runtime.')
    return s


def queue_worker(s):
    s = once(s,'import com.abrah.nightmare.DirectorAbi113Bundle\n','import com.abrah.nightmare.npu.DirectorStudioRuntime\nimport com.abrah.nightmare.npu.DirectorStudioShot\n')
    s = once(s,'            DirectorH3WireRequest.requireVerifiedBuild()\n','')
    s = once(s,'check(DirectorAbi113Bundle.activeRuntimeVerified(android)) {\n                "Director ABI 113 native runtime is not active and verified"','check(DirectorStudioRuntime.ready(android)) {\n                "Director requires the verified bundled H3 Studio runtime"')
    s = once(s,'com.abrah.nightmare.RunWakeLock.renew()', 'com.abrah.nightmare.RunWakeLock.progress()')
    s = once(s,'val spec = if (shot.wire.has("director_identities")) ModelCatalog.MINIMAX_H3_REF else ModelCatalog.MINIMAX_H3','val spec = ModelCatalog.MINIMAX_H3_REF')
    s = once(s,'val prompt = Value.Prompt(shot.wire.getString("prompt"),negative)','val abi = DirectorStudioRuntime.abi(android)\n                val pair = DirectorStudioRuntime.pair(android)\n                val prior = if (abi == 115) DirectorMediaTransfer.priorTail(outputs,shot,pair) else null\n                val studio = DirectorStudioShot(shot, heartbeat,abi,pair,prior)\n                try {\n                studio.validate(w,h,settings.frames,settings.fps)\n                studio.guidanceReport().forEach { ctx.say(it) }\n                val prompt = Value.Prompt(studio.prompt(),negative)')
    s = once(s,'''                    WanVideoNode.runClip(ctx,node,mapOf("prompt" to prompt),spec,null,shot,
                        directorHeatChanged = heartbeat::cooling, directorBatteryChanged = heartbeat::batteryHold) { update ->
                        heartbeat.progress(update.step, update.total)
                    }''','''                    withContext(studio) {
                        WanVideoNode.runClip(ctx,node,mapOf("prompt" to prompt),spec,null)
                    }''')
    s = once(s,'DirectorMediaTransfer.retain(outputs, receipt, listOf(png), clip)',
             'DirectorMediaTransfer.retain(outputs, receipt, listOf(png), clip,studio.nativeTail())')
    s = once(s,'} finally { png.delete() }\n            }',
             '} finally { png.delete() }\n                } finally { studio.cleanCheckpoint() }\n            }')
    return s


def backend(s):
    # Only the scoped Director coroutine can add checkpoint fields. All ordinary
    # ABI114/115 calls retain the exact old request envelope.
    s = once(s, '        require(avReferences.size <= 8)', '''        val director = kotlin.coroutines.coroutineContext[com.abrah.nightmare.npu.DirectorStudioShot]
        require(avReferences.size <= 8)''')
    s = once(s, '                if (startPng != null) {\n                    put("image",',
             '                director?.appendCheckpoint(this,out,startPng)\n                if (startPng != null) {\n                    put("image",')
    s = once(s, '        val j = complete ?: return Result.Err(200, "stream ended with no complete event")\n        return Result.Ok(\n            Clip(',
             '        val j = complete ?: return Result.Err(200, "stream ended with no complete event")\n        director?.confirmCheckpoint(j)\n        return Result.Ok(\n            Clip(')
    return s


def bundled_engine(s):
    return once(s, 'words.size == 3 && words[0] == "114"', 'words.size == 3 && words[0] in setOf("114", "115")')


def handoff(s):
    return once(s, 'manifest.size==3 && manifest[0]=="114"', 'manifest.size==3 && manifest[0] in setOf("114","115")')


def wake_lock(s):
    s = once(s, "    private var holders = 0", """    private var holders = 0
    private val movement = com.abrah.nightmare.npu.H3ProgressRenewal()

    @Synchronized
    fun moved(event: String) {
        if (holders > 0 && movement.moved(event, android.os.SystemClock.elapsedRealtime())) progress()
    }""")
    return once(s, "        lock = null\n", "        lock = null\n        movement.reset()\n")


def battery(s):
    s = once(s, "import kotlinx.coroutines.coroutineScope", "import kotlinx.coroutines.cancelAndJoin\nimport kotlinx.coroutines.coroutineScope")
    s = once(s, "        var paused = false", """        var paused = false
        // The pause can land even if the native response is lost or cancelled.
        var nativeMayBeHeld = false""")
    s = once(s, "                            val accepted = try { setPaused(next) }", """                            if (next) nativeMayBeHeld = true
                            val accepted = try { setPaused(next) }""")
    s = once(s, "                            if(accepted && !next) RunWakeLock.progress()", """                            if(accepted && !next) {
                                nativeMayBeHeld = false
                                RunWakeLock.progress()
                            }""")
    s = once(s, "                    watcher.cancel()", "                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { watcher.cancelAndJoin() }")
    s = once(s, """            if (paused) kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                kotlinx.coroutines.withTimeoutOrNull(5000L) { runCatching { setPaused(false) } }
            }""", """            if (nativeMayBeHeld || paused) kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                if (!com.abrah.nightmare.npu.H3NativeRelease.retry(send = { setPaused(false) }))
                    ctx.warn("Native pause release was not acknowledged; the next run may require a backend restart")
            }""")
    s = once(s,'    /** The battery\'s temperature in °C, or null where the phone does not say. */','''    // Add Android's low-battery signal to (not instead of) the existing Studio
    // configured charge target, persistent cooling and manual pause policies.
    private fun directorBatteryLow(context: Context): Boolean? = runCatching {
        val signal = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        if (signal.hasExtra(BatteryManager.EXTRA_BATTERY_LOW))
            signal.getBooleanExtra(BatteryManager.EXTRA_BATTERY_LOW,false) else null
    }.getOrNull()

    suspend fun awaitDirectorReady(context: Context, ctx: NodeCtx, heatChanged: (Boolean)->Unit,
                                   lowBatteryChanged: (Boolean)->Unit) {
        val prefs = PowerMonitor.settings(context)
        var heat = Prefs.heatPause && prefs.getBoolean("thermal",false)
        var low = false
        try {
            while (true) {
                val sampled = celsius(context)
                if (sampled != null) {
                    heat = Prefs.heatPause && nextPaused(heat,sampled,Prefs.heatPauseAt.toDouble())
                    prefs.edit().putBoolean("thermal",heat).apply()
                }
                low = directorBatteryLow(context) ?: low
                val charge = PowerMonitor.held(context)
                heatChanged(heat)
                lowBatteryChanged(low || charge)
                if (!heat && !low && !charge && !PowerMonitor.manual(context)) return
                delay(2000L)
            }
        } finally {
            heatChanged(false)
            lowBatteryChanged(false)
        }
    }

    /** The battery's temperature in °C, or null where the phone does not say. */''')
    s = once(s,'                val gate = coroutineContext[com.abrah.nightmare.bridge.StudioGate]','''                val gate = coroutineContext[com.abrah.nightmare.bridge.StudioGate]
                val director = coroutineContext[com.abrah.nightmare.npu.DirectorStudioShot]
                var androidLow = false''')
    s = once(s,'                    val nextCharge = PowerMonitor.held(context)','''                    val configuredCharge = PowerMonitor.held(context)
                    if (director != null) androidLow = directorBatteryLow(context) ?: androidLow
                    val nextCharge = configuredCharge || androidLow
                    director?.heartbeat?.cooling(thermal)
                    director?.heartbeat?.batteryHold(nextCharge)''')
    # Heartbeat status holds clear regardless of native cleanup outcome.
    s = once(s,'            PowerMonitor.active=false','''            kotlin.coroutines.coroutineContext[com.abrah.nightmare.npu.DirectorStudioShot]?.heartbeat?.let {
                it.cooling(false)
                it.batteryHold(false)
            }
            PowerMonitor.active=false''')
    return s


def wan(s):
    s=once(s,'        val wired = inputs["prompt"] as? Value.Prompt','''        val director = kotlin.coroutines.coroutineContext[DirectorStudioShot]
        if (director != null) {
            require(node.type == H3Node.name && driving == null &&
                spec.id == ModelCatalog.MINIMAX_H3_REF.id && ctx.host === com.abrah.nightmare.BackendHost)
            check(DirectorStudioRuntime.ready(android)) { "Director signed runtime mismatch" }
        }
        val wired = inputs["prompt"] as? Value.Prompt''')
    s=once(s,'val follow = p[FOLLOW_PICTURE] == "true" && inputs["image"] != null','val follow = director == null && p[FOLLOW_PICTURE] == "true" && inputs["image"] != null')
    s=once(s,'val diagnostic = if(node.type==H3Node.name && driving==null)','val diagnostic = if(director==null && node.type==H3Node.name && driving==null)')
    s=once(s,'reference = studioRoles.isNotEmpty())','reference = studioRoles.isNotEmpty() || director != null)')
    s=once(s,'val twoPeople = H3ReferenceSheet.CHARACTER_2 in studioRoles','val twoPeople = H3ReferenceSheet.CHARACTER_2 in studioRoles || (director?.identityCount ?: 0) >= 2')
    s=once(s,'val fps = driving?.fps ?: prof.fps','val fps = driving?.fps ?: prof.fps\n        director?.validate(w,h,frames,fps)')
    s=once(s,'val startPng = framedPng','val startPng = if (director != null) director.openingForRender() else framedPng')
    s=once(s,'val avReferences = if (studio) {','val avReferences = if (director != null) director.references(w,h) else if (studio) {')
    s=once(s,'val asked = p[SMOOTH] == "true"','val asked = director == null && p[SMOOTH] == "true"')
    s=once(s,'val shotPlan = if (sequence == null && node.type == H3Node.name','val shotPlan = if (director == null && sequence == null && node.type == H3Node.name')
    s=once(s,'val partCount = if(shortTest) 1','val partCount = if(director != null || shortTest) 1')
    s=once(s,'val motionContext = node.type == H3Node.name','val motionContext = director == null && node.type == H3Node.name')
    s=once(s,'val cues = H3Guides.parse(p,guidePorts,timelineCount,frames,startPng!=null,motionContext)','''val directorGuides = director?.guidePlan(w,h)
        val cues = directorGuides?.cues ?: H3Guides.parse(p,guidePorts,timelineCount,frames,startPng!=null,motionContext)''')
    s=once(s,'require(studio && driving==null && frames>=3','require((studio || director != null) && driving==null && frames>=3')
    s=once(s,'val guidePlan = H3Guides.Plan(cues,guidePorts.associateWith','val guidePlan = directorGuides ?: H3Guides.Plan(cues,guidePorts.associateWith')
    s=once(s,'val soundtrackSource = if (node.type == H3Node.name)','val soundtrackSource = if (director == null && node.type == H3Node.name)')
    s=once(s,'guidePlan.address(), "short-h3".takeIf { shortTest },','guidePlan.address(), director?.let { "director-abi114=${it.address}" }, "short-h3".takeIf { shortTest },')
    s=once(s,'onProgress = { pr -> ctx.onProgress(pr) },\n                vaeTileSize = vaeTile,\n                avReferences = guidePlan.request','''onProgress = { pr -> ctx.onProgress(pr); director?.heartbeat?.progress(pr.step,pr.total) },
                vaeTileSize = vaeTile,
                avReferences = guidePlan.request''')
    s=once(s,'        studioControl?.let { it.generationMs+=(System.nanoTime()-generationStart)/1_000_000 }','''        if (director != null) {
            check(clip.path == raw.absolutePath && clip.frames == frames && clip.width == w &&
                clip.height == h && clip.fps == fps && raw.length() == 20L + w.toLong()*h*frames*3 &&
                clip.audioPath == raw.absolutePath + ".pcm") { "Incomplete Director native video or audio" }
            RandomAccessFile(raw,"r").use { input ->
                val bytes = ByteArray(20).also { input.readFully(it) }
                check(bytes.contentEquals(nmvHeader(w,h,frames,fps))) { "Invalid Director NMV1 header" }
            }
            director.heartbeat.phase("encoding")
        }
        studioControl?.let { it.generationMs+=(System.nanoTime()-generationStart)/1_000_000 }''')
    s=once(s,'                AudioMux.muxPcm(out, pcm) {\n                    Log.i(TAG, it)\n                    ctx.say(it.trim())\n                }\n                pcm.delete()','''                val muxed = AudioMux.muxPcm(out, pcm) {
                    Log.i(TAG, it)
                    ctx.say(it.trim())
                }
                if (director != null) check(muxed) { "Director clip audio failed" }
                pcm.delete()''')
    # Every real sampler/encoder progress event reaches here, including
    # the Director ABI114 path. No timeout renewal on repeated status.
    old = "ctx.onProgress(pr)"
    if old not in s:
        raise RuntimeError("No video progress callbacks to renew the wake lock")
    s = s.replace(old, 'ctx.onProgress(pr); if (pr.total > 0 && pr.step > 0) com.abrah.nightmare.RunWakeLock.moved("${node.id}:${pr.phase}:${pr.step}/${pr.total}")')
    return s


def compose(studio, director, fixture_base=None):
    for name in ["HarnessOps.kt","HarnessViewModel.kt","MainActivity.kt","ui/ShellDrawer.kt"]:
        merge_shared(studio,director,JAVA/name,fixture_base)
    # Studio's manifest already declares the four permissions, plus its own
    # USB/nearby network permissions and launcher identity. Do not replace it.
    manifest=ET.parse(studio/"app/src/main/AndroidManifest.xml")
    android="{http://schemas.android.com/apk/res/android}"
    permissions={x.get(android+"name") for x in manifest.getroot().findall("uses-permission")}
    assert {"android.permission."+p for p in ["ACCESS_WIFI_STATE","CHANGE_WIFI_STATE","ACCESS_FINE_LOCATION","NEARBY_WIFI_DEVICES"]} <= permissions
    # Existing Studio Bluetooth support already declares CONNECT. Add only
    # the missing legacy permission (or CONNECT if absent on another baseline).
    additions=[]
    for suffix, attrs in [("BLUETOOTH", ' android:maxSdkVersion="30"'), ("BLUETOOTH_CONNECT", "")]:
        if "android.permission."+suffix not in permissions:
            additions.append(f'    <uses-permission android:name="android.permission.{suffix}"{attrs} />')
    if additions:
        edit(studio, Path("app/src/main/AndroidManifest.xml"), lambda s: once(s,
            '    <uses-permission android:name="android.permission.INTERNET" />',
            '    <uses-permission android:name="android.permission.INTERNET" />\n'+"\n".join(additions)))
    for source in list((director/JAVA/"canvas").glob("Director*.kt")) + list((director/TEST/"canvas").glob("Director*.kt")) + [director/JAVA/"ui/DirectorBridgePanel.kt"]:
        target=studio/source.relative_to(director)
        target.parent.mkdir(parents=True,exist_ok=True)
        if target.exists(): raise RuntimeError(f"Would overwrite production Studio source: {target}")
        shutil.copyfile(source,target)
    for source in (director/"tools/director-h3-studio/overlay").rglob("*.kt"):
        target=studio/source.relative_to(director/"tools/director-h3-studio/overlay")
        target.parent.mkdir(parents=True,exist_ok=True)
        if target.exists(): raise RuntimeError(f"Would overwrite existing Studio source: {target}")
        shutil.copyfile(source,target)
    edit(studio,JAVA/"MainActivity.kt",main_activity)
    edit(studio,JAVA/"ui/DirectorBridgePanel.kt",bridge_panel)
    edit(studio,JAVA/"canvas/DirectorQueueWorker.kt",queue_worker)
    edit(studio,JAVA/"RunWakeLock.kt",wake_lock)
    edit(studio,JAVA/"BatteryHeat.kt",battery)
    edit(studio,JAVA/"npu/WanVideoNode.kt",wan)
    edit(studio,JAVA/"Backend.kt",backend)
    edit(studio,JAVA/"H3BundledEngine.kt",bundled_engine)
    edit(studio,JAVA/"bridge/StudioHandoffEntry.kt",handoff)
    edit(studio,JAVA/"ui/ShellDrawer.kt",lambda s: once(once(s,'    onDirectorRuntime: (() -> Unit)? = null,\n',''),'                    onDirectorRuntime?.let { DrawerRow(Icons.Filled.Settings, "Director runtime setup", go(it)) }\n',''))
    edit(studio,JAVA/"HarnessViewModel.kt",lambda s: cut(s,'    /** Import/activation runs under the same phone owner','    /** Start the complete authenticated Director shot calendar'))
    assert 'applicationId = "com.abrah.nightmare.h3studioav"' in (studio/"app/build.gradle.kts").read_text()
    for path in (studio/JAVA).rglob("Director*.kt"):
        if path.name != "DirectorH3WireRequest.kt":
            assert "DirectorAbi113Bundle" not in path.read_text(), path
    print("DIRECTOR_H3_STUDIO_ABI114_115_SOURCE_COMPOSED")


if __name__ == "__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("studio",type=Path)
    parser.add_argument("director",type=Path)
    parser.add_argument("--fixture-base",type=Path,help="Local source-reconstruction fixtures only")
    args=parser.parse_args()
    compose(args.studio.resolve(),args.director.resolve(),args.fixture_base.resolve() if args.fixture_base else None)

