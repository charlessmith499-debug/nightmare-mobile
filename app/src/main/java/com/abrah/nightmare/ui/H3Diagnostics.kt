package com.abrah.nightmare.ui

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.provider.MediaStore
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.abrah.nightmare.BuildConfig
import com.abrah.nightmare.PowerMonitor
import com.abrah.nightmare.npu.H3Review
import com.abrah.nightmare.npu.H3Sequence
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.*

private fun sessions(ctx:Context)=H3Review.home(ctx).listFiles().orEmpty()
    .flatMap { it.listFiles().orEmpty().filter(File::isDirectory) }.sortedByDescending { it.name }
private fun previews(ctx:Context)=ctx.cacheDir.listFiles().orEmpty().filter {
    it.isFile && it.name.matches(Regex("parts_[a-f0-9]{16}_[0-9]+[.]mp4"))
}.sortedByDescending { it.lastModified() }

private fun export(ctx:Context,log:String,session:File?,preview:File?,privateData:Boolean,status:String):Pair<android.net.Uri,String>{
    val now=System.currentTimeMillis()
    val id=preview?.name?.split('_')?.get(1)?:session?.parentFile?.name?:"status"
    val path="Download/Nightmare/Diagnostics/$id/"
    val title="H3-${BuildConfig.VERSION_CODE}-$now."+(if(preview!=null)"mp4" else "zip")
    val type=if(preview!=null)"video/mp4" else "application/zip"
    val files=if(privateData)session?.listFiles()?.filter { it.extension in setOf("txt","jpg") }.orEmpty() else emptyList()
    val size=preview?.length()?:files.sumOf { it.length() }
    check(android.os.Environment.getExternalStorageDirectory().usableSpace>size+16777216){"Insufficient space"}
    val values=ContentValues().apply{
        put(MediaStore.MediaColumns.DISPLAY_NAME,title)
        put(MediaStore.MediaColumns.MIME_TYPE,type)
        put(MediaStore.MediaColumns.RELATIVE_PATH,path)
        put(MediaStore.MediaColumns.IS_PENDING,1)
    }
    val resolver=ctx.contentResolver
    val uri=checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,values))
    try{
        checkNotNull(resolver.openOutputStream(uri)).use { out ->
            if(preview!=null){
                val retriever=android.media.MediaMetadataRetriever()
                try{
                    retriever.setDataSource(preview.path)
                    check((retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?:0)>0){"Preview still writing"}
                }finally{retriever.release()}
                check(preview.inputStream().use { it.copyTo(out) }==size && size>0){"Preview changed. Retry."}
            }else ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("snapshot.txt"))
                zip.write(("UTC ms=$now version=${BuildConfig.VERSION_NAME} session=${session?.name} job=$id $status\n"+
                    "charge=${PowerMonitor.charge} holds=${PowerMonitor.reasons}\n"+
                    if(privateData)log else "Redacted status. No private log or media.").toByteArray())
                files.sortedBy { it.name }.forEach { file ->
                    zip.putNextEntry(ZipEntry(file.name));file.inputStream().use { it.copyTo(zip) }
                }
            }
        }
        values.clear();values.put(MediaStore.MediaColumns.IS_PENDING,0)
        check(resolver.update(uri,values,null,null)==1)
        return uri to path+title
    }catch(e:Throwable){resolver.delete(uri,null,null);throw e}
}

@Composable
internal fun H3Diagnostics(status:String,copy:()->Unit,log:()->String){
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Pair<android.net.Uri,String>?>(null) }
    var note by remember { mutableStateOf("") }
    val q=H3Review.question.value
    val pending=H3Review.pendingImport.value
    fun save(session:File?=null,video:File?=null,privateData:Boolean=false){
        val snapshot=if(privateData)log() else ""
        result=null
        note="Saving…"
        scope.launch {
            try {
                result=withContext(Dispatchers.IO){export(ctx,snapshot,session,video,privateData,status)}
                note="Saved to "+result?.second.orEmpty()
            }catch(e:Exception){note="Export failed: "+e.message.orEmpty()}
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState())){
        TextButton(onClick=copy){Text("Copy Live Log")}
        TextButton(onClick={open=true}){Text("Export Diagnostics")}
    }
    if(pending!=null)key(pending){LegacyReview(pending){open=true}}
    if(open){
        val jobs=produceState<List<File>>(emptyList()){value=withContext(Dispatchers.IO){sessions(ctx)}}.value
        val videos=produceState<List<File>>(emptyList()){value=withContext(Dispatchers.IO){previews(ctx)}}.value
        AlertDialog(onDismissRequest={open=false},title={Text("Diagnostics • $status")},text={
            Column(Modifier.verticalScroll(rememberScrollState())){
                TextButton(onClick={save()}){Text("Save redacted status")}
                Text(note)
                var armed by remember { mutableStateOf(H3Review.nextRun.get()) }
                TextButton(onClick={
                    armed = !H3Review.nextRun.get()
                    H3Review.nextRun.set(armed)
                }) { Text(if(armed) "Cancel next H3 shot review" else "Review next H3 sequence only") }
                Text("Private ZIP includes current log plus selected plan, prompts and review images. Session times are UTC milliseconds.")
                if(jobs.isEmpty())TextButton(onClick={save(privateData=true)}){Text("Save private live log")}
                jobs.forEach { job -> TextButton(onClick={save(job,privateData=true)}){Text("Save private ${job.parentFile?.name} / ${job.name}")} }
                if(videos.isEmpty())Text("No cumulative MP4 in app cache. It may have been evicted or never encoded.")
                videos.forEach { f -> TextButton(onClick={save(video=f)}){Text("Copy video ${f.name} • ${java.util.Date(f.lastModified())}")} }
                result?.let { pair -> TextButton(onClick={
                    val send=Intent(Intent.ACTION_SEND).apply {
                        type=ctx.contentResolver.getType(pair.first)
                        putExtra(Intent.EXTRA_STREAM,pair.first)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    ctx.startActivity(Intent.createChooser(send,"Share diagnostics"))
                }){Text("Share saved file")} }
            }
        },confirmButton={TextButton(onClick={open=false}){Text("Close")}})

    }else if(q!=null){
        AlertDialog(onDismissRequest={},title={Text(q.title)},text={
            Column(Modifier.verticalScroll(rememberScrollState())){
                q.image?.let { file -> remember(file){BitmapFactory.decodeFile(file.path)}?.let { Image(it.asImageBitmap(),"Shot samples",Modifier.fillMaxWidth()) } }
                TextButton(onClick={open=true}){Text("Export Diagnostics")}
                Text(q.detail)
            }
        },confirmButton={TextButton(onClick={q.result.complete(true)}){Text(if(q.image==null)"Run short test" else "Accept shot")}},
        dismissButton={TextButton(onClick={q.result.complete(false)}){Text("Reject and stop")}})
    }
}

@Composable
private fun LegacyReview(pending:H3Review.Import,export:()->Unit){
    var selected by remember { mutableIntStateOf(if(pending.choices.size==1)0 else -1) }
    val input=pending.choices.getOrNull(selected)
    var first by remember(input){mutableStateOf("1")}
    var count by remember(input){mutableIntStateOf(2)}
    var shared by remember {mutableStateOf(false)}
    var traits by remember(input){mutableStateOf("")}
    var opening by remember(input){mutableStateOf("")}
    var note by remember {mutableStateOf("")}
    val edits=remember(input){mutableStateListOf<H3Sequence.Edit>().apply {
        input?.actions?.forEach { add(H3Sequence.Edit(it)) }
    }}
    val from=first.toIntOrNull()?:0
    val valid=from>=1 && from<=edits.size-count+1
    fun stop(){pending.result.cancel(CancellationException("Stopped before inference"))}
    androidx.compose.ui.window.Dialog(onDismissRequest={},
        properties=androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth=false)){
        Surface(Modifier.fillMaxSize().safeDrawingPadding().imePadding()){
            Column(Modifier.padding(horizontal=16.dp,vertical=8.dp)){
                Text("Review existing shots",style=MaterialTheme.typography.titleLarge)
                Text("Temporary test copy. The original project and saved frames stay unchanged.")
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    if(pending.choices.size>1)Text("Two action sources found. Choose one for this test.")
                    pending.choices.forEachIndexed { i,choice ->
                        val title=if(choice.source==H3Sequence.Source.AUTO)"Numbered shots" else "Manual sequence"
                        TextButton(onClick={selected=i;note=""}){
                            Text((if(selected==i)"✓ " else "")+title+" • ${choice.actions.size} shots")
                        }
                    }
                    if(input!=null){
                        if(input.conflict)Text("Parts count differs. Review uses the displayed source count only.")
                        Text("Start shot and number of shots")
                        Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                            OutlinedTextField(first,{first=it.filter(Char::isDigit).take(3)},singleLine=true,
                                label={Text("Start shot")},modifier=Modifier.weight(1f))
                            for(n in 2..minOf(4,edits.size)){
                                TextButton(onClick={count=n}){Text(if(count==n)"✓ $n" else "$n")}
                            }
                        }
                        Text(if(valid)"Test shots $from–${from+count-1}. Later ranges start without a verified prior shot." else "Choose a start that fits this range.")
                        TextButton(onClick={shared=!shared}){Text(if(shared)"Hide shared text" else "Show original shared text")}
                        if(shared)androidx.compose.foundation.text.selection.SelectionContainer { Text(input.shared) }
                        Text("Shared narrative stays out of the test. Carry forward only lasting clothing, setting and identity details below. Identity photos remain connected.")
                        OutlinedTextField(traits,{traits=it},label={Text("Permanent details (optional)")},modifier=Modifier.fillMaxWidth())
                        OutlinedTextField(opening,{opening=it},label={Text("Starting state (optional)")},modifier=Modifier.fillMaxWidth())
                        if(valid)for(i in from-1 until from-1+count)key(i){
                            val e=edits[i]
                            Text("Shot ${i+1}",style=MaterialTheme.typography.titleMedium)
                            OutlinedTextField(e.action,{edits[i]=e.copy(action=it,hold=e.hold && it.isBlank())},label={Text("Movement")},modifier=Modifier.fillMaxWidth())
                            OutlinedTextField(e.result,{edits[i]=e.copy(result=it)},label={Text("Changed state after this shot")},modifier=Modifier.fillMaxWidth())
                            Row(Modifier.horizontalScroll(rememberScrollState()),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                                if(pending.pose){
                                    Checkbox(e.pose,{edits[i]=e.copy(pose=it)});Text("Use pose")
                                }
                                Checkbox(e.repeat,{edits[i]=e.copy(repeat=it)});Text("Allow repeat")
                                if(e.action.isBlank()){Checkbox(e.hold,{edits[i]=e.copy(hold=it)});Text("Hold")}
                            }
                        }
                        Text("A changed state replaces the previous description. Leave it empty for no change. Only check Use pose where the guide fits.")
                    }
                }
                if(note.isNotEmpty())Text(note,color=MaterialTheme.colorScheme.error)
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                    TextButton(onClick={stop()}){Text("Stop")}
                    TextButton(onClick=export){Text("Export")}
                    Button(enabled=valid && input!=null,onClick={
                        try {
                            val plan=H3Sequence.reviewed(requireNotNull(input),from,edits.subList(from-1,from-1+count).toList(),traits,opening)
                            pending.result.complete(plan)
                        } catch(e:Exception){note=e.message?:"Check the selected shots."}
                    }){Text("Check plan")}
                }
            }
        }
    }
}
