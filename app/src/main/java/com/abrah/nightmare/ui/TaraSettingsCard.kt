package com.abrah.nightmare.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.abrah.nightmare.npu.TaraStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun TaraSettingsCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var mode by remember { mutableStateOf(TaraStorage.mode(context)) }
    var cap by remember { mutableStateOf(TaraStorage.capMiB(context)) }
    var report by remember { mutableStateOf<String?>(null) }
    var cleared by remember { mutableStateOf(false) }
    StudioCard {
        SectionHeading("TARA memory", "Choose how TARA balances preparation, memory and disk use.")
        TaraStorage.Mode.entries.forEach { option ->
            com.abrah.nightmare.canvas.BoolKnobRow(option.label, when (option) {
                TaraStorage.Mode.AUTOMATIC -> "Select section length for the phone's RAM."
                TaraStorage.Mode.PERFORMANCE -> "Allow longer sections on devices with more physical RAM."
                TaraStorage.Mode.CONSERVE -> "Use five-frame sections for the smallest model workload."
                TaraStorage.Mode.STORAGE -> "Prepare the motion guide once in a bounded disk cache."
            }, mode == option, {
                mode = option
                TaraStorage.setMode(context, option)
            })
        }
        StudioOutlinedButton(onClick = {
            val options = TaraStorage.capsMiB
            cap = options[(options.indexOf(cap) + 1) % options.size]
            TaraStorage.setCap(context, cap)
        }) { Text("Guide cache cap · $cap MiB") }
        StudioOutlinedButton(onClick = {
            scope.launch {
                withContext(Dispatchers.IO) { TaraStorage.clearGuideCache(context) }
                cleared = true
            }
        }) { Text("Clear guide cache") }
        if (cleared) Text("Unused guides cleared. Checkpoints are preserved.", style = NoteTextStyle)
        StudioOutlinedButton(onClick = {
            scope.launch { report = withContext(Dispatchers.IO) { TaraStorage.diagnostics(context) } }
        }) { Text("Export TARA diagnostics") }
    }
    report?.let { ErrorDetails(it, onDismiss = { report = null }) }
}
