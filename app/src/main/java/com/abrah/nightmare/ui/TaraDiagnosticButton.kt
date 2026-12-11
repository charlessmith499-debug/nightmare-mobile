package com.abrah.nightmare.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.abrah.nightmare.npu.TaraStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun TaraDiagnosticButton(outputPath: String? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var report by remember { mutableStateOf<String?>(null) }
    var archived by remember { mutableStateOf<String?>(null) }
    var saveError by remember { mutableStateOf(false) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) {
            val text = report ?: return@rememberLauncherForActivityResult
            scope.launch {
                saveError = withContext(Dispatchers.IO) {
                    runCatching {
                        requireNotNull(context.contentResolver.openOutputStream(uri)).bufferedWriter().use { it.write(text) }
                    }.isFailure
                }
            }
        }
    }
    StudioOutlinedButton(
        onClick = {
            scope.launch {
                val (latest, output) = withContext(Dispatchers.IO) {
                    TaraStorage.diagnostics(context) to outputPath?.let { TaraStorage.outputDiagnostics(context, File(it)) }
                }
                saveError = false
                report = latest
                archived = output?.takeUnless { it == latest }
            }
        },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text("View / Export Diagnostic Log")
    }
    report?.let { text ->
        ErrorDetails(
            text,
            onDismiss = { report = null; archived = null },
            diagnostic = true,
            onSave = { save.launch("nightmare-tara-diagnostics.txt") },
            onViewOutputLog = archived?.let { saved -> { report = saved; archived = null } },
            saveFailed = saveError,
        )
    }
}
