package com.abrah.nightmare.canvas

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.File

/** Keep the document grant across app restarts; never assume a document URI is a path. */
@Composable
internal fun H3SoundtrackPicker(value: String, onSet: (String) -> Unit) {
    val context = LocalContext.current
    val current = rememberUpdatedState(onSet)
    var error by remember(value) { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                error = null
                current.value(uri.toString())
            } catch (e: SecurityException) {
                error = "The provider did not grant persistent access. Select a local audio document."
            }
        }
    }
    val name = remember(value) {
        if (value.isBlank()) "No soundtrack selected" else {
            val uri = Uri.parse(value)
            if (uri.scheme == "content") runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                }
            }.getOrNull() ?: "Selected audio document"
            else File(uri.path ?: value).name
        }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Reference soundtrack", style = MaterialTheme.typography.titleSmall)
        Text(name, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                picker.launch(arrayOf("audio/*", "application/ogg", "application/octet-stream"))
            }) { Text(if (value.isBlank()) "Choose audio" else "Change audio") }
            if (value.isNotBlank()) TextButton(onClick = { error = null; onSet("") }) { Text("Clear") }
        }
        Text("MP3, WAV, M4A or AAC. The selected soundtrack conditions each shot and replaces generated music in the final video.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    }
}
