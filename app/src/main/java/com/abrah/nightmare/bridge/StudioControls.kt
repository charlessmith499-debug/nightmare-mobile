package com.abrah.nightmare.bridge

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import android.Manifest
import android.os.Build
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog

@Composable
internal fun StudioControls(bridge:StudioBridge) {
    var open by rememberSaveable { mutableStateOf(false) }
    val direct=bridge.direct
    val state=bridge.state
    val devices=state.optJSONArray("devices")
    val worker=state.optInt("executor",-1)
    val device=devices?.optJSONObject(worker)
    val progress=if(bridge.active)" · ${state.optString("phase")} ${device?.optInt("percent") ?: 0}%" else ""
    TextButton(onClick={open=true},
        modifier=Modifier.fillMaxWidth().heightIn(min=36.dp)) {
        Text(when {
            bridge.connected && direct.live -> "${direct.route?.label} · ${bridge.status}$progress"
            direct.route!=null -> direct.message
            else -> "Connect Studio devices"
        },maxLines=2)
    }
    // Canvas-level controls: keep the existing journal and authenticated link.
    // An edit is not synchronized until both devices acknowledge its revision.
    if(bridge.connected && direct.live) {
        val synced=!bridge.conflict && bothCanvasesReady(state)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick={bridge.command("publish")},
                enabled=!bridge.active && state.optBoolean("online"),
                modifier=Modifier.weight(1f)) { Text("Share canvas now") }
            if(bridge.conflict) OutlinedButton(onClick={bridge.command("accept")},
                enabled=!bridge.active,modifier=Modifier.weight(1f)) { Text("Use shared canvas") }
        }
        Text(when {
            bridge.active -> "Canvas locked for current render"
            bridge.conflict -> "Different canvases: choose which to keep"
            synced && bridge.canvasMatchesShared -> "Both canvases synchronized"
            else -> "Canvas synchronization pending"
        },style=MaterialTheme.typography.bodySmall)
    }
    var export by remember { mutableStateOf("") }
    val save=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("video/mp4")) { uri ->
        if(uri!=null)bridge.export(export,uri)
    }
    if(!open)return
    Dialog(onDismissRequest={open=false}) {
        Surface(shape=MaterialTheme.shapes.large) {
            Column(Modifier.widthIn(max=560.dp).verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text("Studio bridge",style=MaterialTheme.typography.titleLarge)
                if(!direct.live || !state.optBoolean("online")) {
                    OutlinedButton(onClick={bridge.runLocal();open=false},
                        enabled=bridge.canRunLocal,modifier=Modifier.fillMaxWidth()) {
                        Text("Run on this device")
                    }
                    Text("Local generation does not require a connected tablet.",
                        style=MaterialTheme.typography.bodySmall)
                }
                VaeSetupPanel(bridge)
                DiffusionWeightPanel(bridge)
                if(direct.route!=null)Text(direct.message)
                val reportContext=androidx.compose.ui.platform.LocalContext.current
                if(direct.connectionReport.isNotBlank()) {
                    OutlinedButton(onClick={
                        val clipboard=reportContext.getSystemService(android.content.ClipboardManager::class.java)
                        clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("Studio bridge diagnostics",direct.connectionReport))
                    },modifier=Modifier.fillMaxWidth()){Text("Copy bridge diagnostics")}
                }
                if(!bridge.connected) {
                    ConnectionSetup(bridge)
                } else {
                    if(!direct.live) {
                        for((name,choose) in direct.options) {
                            OutlinedButton(onClick=choose,modifier=Modifier.fillMaxWidth()){Text(name)}
                        }
                    }
                    Text(bridge.status)
                    Text("Workspace · "+state.optString("phase","Connecting")+" · "+state.optString("rev").take(8))
                    if(bridge.conflict) {
                        Text("The canvases differ. Studio saves a private backup before replacing this canvas.")
                        Button({bridge.command("accept")}){Text("Use shared canvas")}
                        if(!bridge.active)OutlinedButton({bridge.command("publish")}){Text("Publish this canvas")}
                    }
                    for(i in 0..1) {
                        val d=devices?.optJSONObject(i) ?: continue
                        val name=if(i==bridge.actor)"This device" else "Paired device"
                        val helper=d.optInt("assist")==StudioAssist.VERSION
                        val role=if(i==worker && bridge.active)"H3 inference" else if(d.optBoolean("eligible"))"H3 ready"
                            else if(d.optBoolean("rpcActive"))"GGML CPU worker connected"
                            else if(helper)"Android media helper" else "Idle"
                        Text("$name · $role",style=MaterialTheme.typography.titleSmall)
                        val soc=d.optString("soc")
                        if(soc.isNotBlank())Text(soc,style=MaterialTheme.typography.bodySmall)
                        d.optString("hardware").takeIf{it.isNotBlank()}?.let{
                            Text(it.take(220),style=MaterialTheme.typography.bodySmall)
                        }
                        if(helper && bridge.active && d.optString("assistStage").isNotBlank())
                            Text("Media stage: "+d.optString("assistStage"),style=MaterialTheme.typography.bodySmall)
                        val batteryC=d.optDouble("batteryC",Double.NaN)
                        val temperature=if(batteryC.isFinite())
                            String.format(java.util.Locale.ROOT,"%.1f °C",batteryC) else "unavailable"
                        Text("${d.optLong("ram")} / ${d.optLong("totalRam")} MiB free · Android thermal ${d.optInt("heat")} · ${d.optInt("battery")}% battery",
                            style=MaterialTheme.typography.bodySmall)
                        Text("Battery temperature: $temperature",style=MaterialTheme.typography.bodySmall)
                    }
                    if(bridge.active) {
                        Text(StudioCompute.read(state).label,style=MaterialTheme.typography.titleSmall)
                        val mine=state.optInt("owner")==bridge.actor
                        Text(state.optString("phase")+" · "+device?.optString("phase").orEmpty())
                        device?.optString("rpcSummary")?.takeIf{it.isNotBlank()}?.let {
                            Text(it.take(320),style=MaterialTheme.typography.bodySmall)
                        }
                        val percent=device?.optInt("percent") ?: 0
                        LinearProgressIndicator(progress={percent/100f},modifier=Modifier.fillMaxWidth())
                        Text("$percent% · ${(device?.optLong("elapsed") ?: 0L)/1000}s elapsed · ETA ~${(device?.optLong("eta") ?: 0L)/1000}s")
                        device?.optString("log")?.takeIf{it.isNotBlank()}?.let {
                            Text(it,style=MaterialTheme.typography.bodySmall)
                        }
                        val encoded=device?.optString("preview").orEmpty()
                        val bitmap=remember(encoded) {
                            runCatching {
                                val bytes=android.util.Base64.decode(encoded,android.util.Base64.NO_WRAP)
                                val options=android.graphics.BitmapFactory.Options().apply{inJustDecodeBounds=true}
                                android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.size,options)
                                require(options.outWidth in 1..256 && options.outHeight in 1..256)
                                android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.size)?.asImageBitmap()
                            }.getOrNull()
                        }
                        if(bitmap!=null)Image(bitmap,"Latest clip preview",Modifier.fillMaxWidth())
                        if(!mine)Button({bridge.command("take")}){Text("Take control")}
                        else if(state.optString("phase")!="Cancelling") {
                            val paused=state.optString("phase")=="Paused"
                            Button({bridge.command(if(paused)"resume" else "pause")}) {
                                Text(if(paused)"Resume" else "Pause at next node or segment")
                            }
                            OutlinedButton({bridge.command("cancel")}){Text("Cancel job")}
                        }
                    } else {
                        var showModes by remember { mutableStateOf(false) }
                        Text("Compute for your next run",style=MaterialTheme.typography.titleSmall)
                        Box {
                            OutlinedButton({showModes=true}) { Text(bridge.nextCompute.label+" ▾") }
                            DropdownMenu(expanded=showModes,onDismissRequest={showModes=false}) {
                                for(option in StudioCompute.values())DropdownMenuItem(
                                    text={Text(option.label)},
                                    onClick={bridge.nextCompute=option;showModes=false})
                            }
                        }
                        Text(when(bridge.nextCompute) {
                            StudioCompute.AUTO -> "Use available helpers and compatible timing history."
                            StudioCompute.EXECUTOR -> "One device runs every stage. Both retain control."
                            StudioCompute.MEDIA -> "Allow reference preparation and encoding on the helper."
                            StudioCompute.SPLIT -> "Try CPU diffusion on the helper. Other stages stay on the executor. Check history for confirmation."
                        },style=MaterialTheme.typography.bodySmall)
                        Button({bridge.run()},enabled=direct.live && !bridge.conflict && state.optBoolean("online")){Text("Start H3 generation")}
                        OutlinedButton(bridge::disconnect){Text("Disconnect")}
                    }
                    state.optJSONArray("history")?.let { history ->
                        if(history.length()>0)Text("Generation history",style=MaterialTheme.typography.titleMedium)
                        if(history.length()>0) {
                            val comparison=StudioTrialComparison.report(history)
                            if(comparison!=null) {
                                Text(comparison,style=MaterialTheme.typography.bodySmall)
                                OutlinedButton(onClick={
                                    reportContext.getSystemService(android.content.ClipboardManager::class.java)
                                        ?.setPrimaryClip(android.content.ClipData.newPlainText("H3 performance comparison",comparison))
                                },modifier=Modifier.fillMaxWidth()){Text("Copy H3 performance comparison")}
                            } else Text("No matched, confirmed A/C trial pair yet. Run both modes with the same workflow and similar starting temperatures.",
                                style=MaterialTheme.typography.bodySmall)
                        }
                        for(i in history.length()-1 downTo 0) {
                            val entry=history.getJSONObject(i)
                            Text(entry.getString("status")+" · "+java.util.Date(entry.getLong("time")))
                            if(entry.optString("status")=="Failed")entry.optString("failure").takeIf{it.isNotBlank()}?.let {
                                Text(it.take(240),style=MaterialTheme.typography.bodySmall)
                            }
                            if(entry.has("compute")) {
                                val requested=StudioCompute.read(entry)
                                val details=mutableListOf(requested.label)
                                if(entry.optLong("renderMs")>0)details.add("${entry.optLong("renderMs")/1000}s")
                                if(entry.optBoolean("splitConfirmed"))details.add("Diffusion split confirmed")
                                else if(requested==StudioCompute.SPLIT)details.add("Split unconfirmed")
                                if(entry.optBoolean("avoidedSplit"))details.add("Split slower in prior tests")
                                if(entry.optBoolean("helperRefs"))details.add("Helper references")
                                if(entry.optBoolean("helperEncode"))details.add("Helper encoding")
                                if(entry.optBoolean("helperVae"))details.add("Helper VAE")
                                if(requested==StudioCompute.MEDIA && !entry.optBoolean("helperRefs") &&
                                    !entry.optBoolean("helperEncode"))details.add("No media help recorded")
                                if(entry.optBoolean("interrupted"))details.add("Paused or cooled")
                                Text(details.joinToString(" · "),style=MaterialTheme.typography.bodySmall)
                                if(entry.optLong("generationMs")>0) {
                                    fun seconds(field:String)=String.format(java.util.Locale.ROOT,"%.1fs",entry.optLong(field)/1000.0)
                                    Text("Generation ${seconds("generationMs")} · Encode and audio ${seconds("encodeMs")} · Executor cooling ${seconds("coolingMs")}",
                                        style=MaterialTheme.typography.bodySmall)
                                }
                                if(entry.optLong("workerGraphs")>0 && entry.has("workerComputeUs") && entry.has("workerCoolingUs")) {
                                    val native=String.format(java.util.Locale.ROOT,"Peer GGML: %d graphs · %.2fs compute · %.2fs cooling check/wait",
                                        entry.optLong("workerGraphs"),entry.optLong("workerComputeUs")/1e6,entry.optLong("workerCoolingUs")/1e6)
                                    Text(native,style=MaterialTheme.typography.bodySmall)
                                }
                                val peaks=mutableListOf<String>()
                                if(entry.has("executorPeakKiB"))peaks.add("executor ${entry.optLong("executorPeakKiB")/1024} MiB")
                                if(entry.has("workerPeakKiB"))peaks.add("RPC worker ${entry.optLong("workerPeakKiB")/1024} MiB")
                                if(peaks.isNotEmpty())Text("Peak native RSS · "+peaks.joinToString(" · "),
                                    style=MaterialTheme.typography.bodySmall)
                                entry.optJSONArray("resources")?.let { samples ->
                                    for(i in 0..1) {
                                        val sample=samples.optJSONObject(i) ?: continue
                                        val who=if(i==entry.optInt("executor"))"Executor" else "Peer"
                                        val values=mutableListOf<String>()
                                        if(sample.has("minRam"))values.add("${sample.optLong("minRam")} MiB min available")
                                        if(sample.has("startC") && sample.has("peakC"))
                                            values.add("${sample.optDouble("startC")} → ${sample.optDouble("peakC")} °C start to peak")
                                        if(values.isNotEmpty())Text(who+" · "+values.joinToString(" · "),
                                            style=MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                            entry.optString("rpcSummary").takeIf{it.isNotBlank()}?.let {
                                Text(it.take(640),style=MaterialTheme.typography.bodySmall)
                            }
                            val media=entry.optJSONArray("media") ?: continue
                            for(j in 0 until media.length())TextButton({
                                export=media.getString(j)
                                save.launch("H3-"+entry.getString("job").take(8)+"-$j.mp4")
                            }) {Text("Save video ${j+1}")}
                        }
                    }
                }
                TextButton({open=false}){Text("Back to canvas")}
            }
        }
    }
}

@Composable
private fun ConnectionSetup(bridge:StudioBridge) {
    val direct=bridge.direct
    var pending by rememberSaveable { mutableStateOf("") }
    val permit=rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        if(pending.isNotEmpty() && grants.isNotEmpty() && grants.values.all{it}) {
            direct.start(Route.valueOf(pending))
        } else direct.message="Allow nearby device access to connect, or use a USB cable."
        pending=""
    }
    if(direct.route==null) {
        Text("No router or internet needed. Choose the same connection on both devices.")
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            Text("Trusted local (no encryption)",modifier=Modifier.weight(1f))
            Switch(checked=direct.trustedLocal,onCheckedChange={direct.trustedLocal=it})
        }
        Text(if(direct.trustedLocal)
            "Select on both devices. Paired identity and integrity are verified, but nearby network observers may read your media and prompts. Use only on a private network."
            else "Encrypted connection. Enable trusted local only when both devices are on a network you control.",
            style=MaterialTheme.typography.bodySmall)
        if(direct.message.isNotBlank())Text(direct.message)
        for(mode in Route.entries) {
            OutlinedButton(onClick={
                val permissions=when(mode) {
                    Route.WIFI -> if(Build.VERSION.SDK_INT>=33)arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
                        else arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION,Manifest.permission.ACCESS_FINE_LOCATION)
                    Route.BT -> arrayOf(Manifest.permission.BLUETOOTH_CONNECT)
                    else -> emptyArray()
                }
                if(permissions.isEmpty())direct.start(mode)
                else {
                    pending=mode.name
                    permit.launch(permissions)
                }
            },modifier=Modifier.fillMaxWidth(),enabled=pending.isEmpty()) {Text(mode.label)}
        }
        Text("Wi-Fi Direct needs Wi-Fi enabled. Android may require Location for discovery. Bluetooth is slower for large media.",
            style=MaterialTheme.typography.bodySmall)
        TextButton(onClick=bridge::forget){Text("Forget paired device")}
        if(bridge.status=="Pairing removed")Text(bridge.status)
    } else {
        if(direct.route==Route.NETWORK && direct.options.isNotEmpty()) {
            OutlinedTextField(direct.host,{direct.host=it.trim()},label={Text("Listening IPv4 address")})
        }
        for((name,choose) in direct.options) {
            OutlinedButton(onClick=choose,modifier=Modifier.fillMaxWidth()){Text(name)}
        }
        if(direct.comparison.isNotEmpty()) {
            Text(direct.comparison,style=MaterialTheme.typography.titleLarge)
            Text("Confirm only if both codes match. The other device can edit your canvas, read shared media and run H3 jobs.")
            Button(onClick=direct::approve){Text("Codes match · Share canvas")}
        }
        OutlinedButton(onClick=direct::stop){Text("Stop and choose another connection")}
    }
}

@Composable
private fun VaeSetupPanel(bridge:StudioBridge) {
    if(com.abrah.nightmare.DeviceProbe.caps().qualcomm)return
    val context=androidx.compose.ui.platform.LocalContext.current
    var terms by rememberSaveable{mutableStateOf(false)}
    LaunchedEffect(bridge) {
        while(true) {
            bridge.refreshVaeSetup()
            kotlinx.coroutines.delay(5000)
        }
    }
    Text("H3 video decoder",style=MaterialTheme.typography.titleSmall)
    Text(bridge.vaeSetupStatus.ifEmpty{"Checking decoder readiness"},style=MaterialTheme.typography.bodySmall)
    if(bridge.vaeInstalling) {
        LinearProgressIndicator(progress={bridge.vaeInstallProgress},modifier=Modifier.fillMaxWidth())
        Text("${(bridge.vaeInstallProgress*100).toInt()}% · VAE weights only")
        OutlinedButton(bridge::pauseVaeInstall){Text("Pause download")}
    } else if(bridge.vaeCanInstall) {
        Text("Download 2.94 GB of video VAE weights. No full diffusion model or Qualcomm runtime is needed.",
            style=MaterialTheme.typography.bodySmall)
        Button(onClick={
            if(bridge.vaeLicenceAccepted())bridge.installVae() else terms=true
        },enabled=!bridge.active){Text("Install video decoder weights")}
    }
    if(terms) {
        val licence=bridge.vaeLicence
        AlertDialog(onDismissRequest={terms=false},
            title={Text(licence?.let{context.getString(it.titleRes)} ?: "MiniMax H3 licence")},
            text={
                Column(Modifier.heightIn(max=320.dp).verticalScroll(rememberScrollState())) {
                    licence?.let{
                        Text(context.getString(it.termsRes))
                        Text(it.url,style=MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton={TextButton(onClick={terms=false;bridge.installVae(true)}){Text("Accept and download")}},
            dismissButton={TextButton(onClick={terms=false}){Text("Cancel")}})
    }
}


@Composable
private fun DiffusionWeightPanel(bridge:StudioBridge) {
    val context=androidx.compose.ui.platform.LocalContext.current
    var terms by rememberSaveable{mutableStateOf(false)}
    LaunchedEffect(bridge) {
        while(true) {
            bridge.refreshDiffusionWeights()
            kotlinx.coroutines.delay(5000)
        }
    }
    Text("H3 Reference bridge weights",style=MaterialTheme.typography.titleSmall)
    Text(bridge.diffusionWeightStatus.ifEmpty{"Checking local storage"},style=MaterialTheme.typography.bodySmall)
    if(bridge.diffusionWeightsInstalling) {
        LinearProgressIndicator(progress={bridge.diffusionWeightProgress},modifier=Modifier.fillMaxWidth())
        OutlinedButton(bridge::pauseDiffusionWeights){Text("Pause download")}
    } else if(!bridge.diffusionWeightsReady) {
        Text("Store 11.56 GB of diffusion weights without installing the full model or requiring standalone H3 compatibility.",
            style=MaterialTheme.typography.bodySmall)
        Button(onClick={
            if(bridge.vaeLicenceAccepted())bridge.installDiffusionWeights() else terms=true
        },enabled=!bridge.active && !bridge.vaeInstalling){Text("Download for bridge use")}
    }
    if(terms) {
        val licence=bridge.vaeLicence
        AlertDialog(onDismissRequest={terms=false},
            title={Text(licence?.let{context.getString(it.titleRes)} ?: "MiniMax H3 licence")},
            text={
                Column(Modifier.heightIn(max=320.dp).verticalScroll(rememberScrollState())) {
                    licence?.let{
                        Text(context.getString(it.termsRes))
                        Text(it.url,style=MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton={TextButton(onClick={terms=false;bridge.installDiffusionWeights(true)}){Text("Accept and download")}},
            dismissButton={TextButton(onClick={terms=false}){Text("Cancel")}})
    }
}
