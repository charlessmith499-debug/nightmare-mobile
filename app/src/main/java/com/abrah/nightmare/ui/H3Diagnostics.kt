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
    val clipboard=androidx.compose.ui.platform.LocalClipboardManager.current
    val scope=rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Pair<android.net.Uri,String>?>(null) }
    var note by remember { mutableStateOf("") }
    val q=H3Review.question.value
    fun save(session:File?=null,video:File?=null,privateData:Boolean=false){
        val snapshot=if(privateData)log() else ""
        note="Saving…"
        scope.launch {
            try {
                result=withContext(Dispatchers.IO){export(ctx,snapshot,session,video,privateData,status)}
                note=result?.second.orEmpty()
            }catch(e:Exception){note=e.message?:"Export failed"}
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState())){
        H3Review.migration.value?.let { draft ->
            TextButton(onClick={clipboard.setText(androidx.compose.ui.text.AnnotatedString(draft))}){Text("Copy migration draft")}
        }
        TextButton(onClick=copy){Text("Copy Live Log")}
        TextButton(onClick={open=true}){Text("Export Diagnostics")}
    }
    if(open){
        val jobs=produceState<List<File>>(emptyList()){value=withContext(Dispatchers.IO){sessions(ctx)}}.value
        val videos=produceState<List<File>>(emptyList()){value=withContext(Dispatchers.IO){previews(ctx)}}.value
        AlertDialog(onDismissRequest={open=false},title={Text("Diagnostics • $status")},text={
            Column(Modifier.verticalScroll(rememberScrollState())){
                TextButton(onClick={save()}){Text("Save redacted status")}
                Text("Private ZIP includes current log plus selected plan, prompts and review images. Session times are UTC milliseconds.")
                if(jobs.isEmpty())TextButton(onClick={save(privateData=true)}){Text("Save private live log")}
                jobs.forEach { job -> TextButton(onClick={save(job,privateData=true)}){Text("Save private ${job.parentFile?.name} / ${job.name}")} }
                if(videos.isEmpty())Text("No cumulative MP4 in app cache. It may have been evicted or never encoded.")
                videos.forEach { f -> TextButton(onClick={save(video=f)}){Text("Copy video ${f.name} • ${java.util.Date(f.lastModified())}")} }
                Text(note)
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
