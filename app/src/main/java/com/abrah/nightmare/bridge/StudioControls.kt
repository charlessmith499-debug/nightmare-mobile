package com.abrah.nightmare.bridge

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog

@Composable
internal fun StudioControls(bridge:StudioBridge) {
    var open by remember { mutableStateOf(false) }
    val state=bridge.state
    val devices=state.optJSONArray("devices")
    val worker=state.optInt("executor",-1)
    val device=devices?.optJSONObject(worker)
    val progress=if(bridge.active)" · ${state.optString("phase")} ${device?.optInt("percent") ?: 0}%" else ""
    TextButton(onClick={open=true;if(!bridge.connected)bridge.identify()},
        modifier=Modifier.fillMaxWidth().heightIn(min=36.dp)) {
        Text(if(bridge.connected)"Bridge · ${bridge.status}$progress" else "Connect Studio devices",maxLines=2)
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
                Text(bridge.status)
                if(!bridge.connected) {
                    var verified by remember { mutableStateOf(false) }
                    Text("On both devices, verify the full fingerprint against the other screen. Pair only your own devices.")
                    SelectionContainer { Text("${bridge.local}\n${bridge.key}",style=MaterialTheme.typography.bodySmall) }
                    OutlinedTextField(bridge.host,{bridge.host=it.trim();verified=false},label={Text("Peer Wi-Fi IPv4")})
                    OutlinedTextField(bridge.peer,{bridge.peer=it.trim();verified=false},label={Text("Peer fingerprint")})
                    Row {
                        Checkbox(verified,{verified=it})
                        Text("I verified the fingerprint and allow this peer to edit this canvas, read its media and start H3 jobs.")
                    }
                    Button(onClick=bridge::connect,enabled=verified && bridge.key.isNotBlank()){Text("Share canvas")}
                    TextButton(onClick={verified=false;bridge.forget()}){Text("Forget peer")}
                } else {
                    Text("Workspace · "+state.optString("phase","Connecting")+" · "+state.optString("rev").take(8))
                    if(bridge.conflict) {
                        Text("The canvases differ. Studio saves a private backup before replacing this canvas.")
                        Button({bridge.command("accept")}){Text("Use shared canvas")}
                        if(!bridge.active)OutlinedButton({bridge.command("publish")}){Text("Publish this canvas")}
                    }
                    for(i in 0..1) {
                        val d=devices?.optJSONObject(i) ?: continue
                        val name=if(i==bridge.actor)"This device" else "Paired device"
                        val role=if(i==worker && bridge.active)"Inference" else if(d.optBoolean("eligible"))"Ready" else "Idle"
                        Text("$name · $role",style=MaterialTheme.typography.titleSmall)
                        Text("${d.optLong("ram")} MiB available · Thermal ${d.optInt("heat")} · ${d.optInt("battery")}% battery",
                            style=MaterialTheme.typography.bodySmall)
                    }
                    if(bridge.active) {
                        val mine=state.optInt("owner")==bridge.actor
                        Text(state.optString("phase")+" · "+device?.optString("phase").orEmpty())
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
                        Button({bridge.run()},enabled=!bridge.conflict && state.optBoolean("online")){Text("Start H3 generation")}
                        OutlinedButton(bridge::disconnect){Text("Disconnect")}
                    }
                    state.optJSONArray("history")?.let { history ->
                        if(history.length()>0)Text("Generation history",style=MaterialTheme.typography.titleMedium)
                        for(i in history.length()-1 downTo 0) {
                            val entry=history.getJSONObject(i)
                            Text(entry.getString("status")+" · "+java.util.Date(entry.getLong("time")))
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
