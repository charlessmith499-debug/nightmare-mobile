package com.abrah.nightmare.canvas

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp

internal data class TaraIdentitySlot(
    val label: String,
    val imageId: String?,
    val thumbnail: ImageBitmap?,
    val selected: Boolean,
    val pick: ((String) -> Unit)?,
    val remove: (() -> Unit)?,
)

@Composable
internal fun TaraIdentityRow(slots: List<TaraIdentitySlot>, onPreview: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Identity references · ${slots.count { it.selected }} of 2", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            slots.forEach { slot ->
                val launch = rememberImagePick { uri -> slot.pick?.invoke(uri) }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(slot.label, style = MaterialTheme.typography.labelLarge)
                    Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) {
                        slot.thumbnail?.let {
                            Image(it, slot.label, contentScale = ContentScale.Crop, modifier = Modifier.size(64.dp))
                        } ?: Text(if (slot.selected) "Selected" else "Empty", style = MaterialTheme.typography.labelSmall)
                    }
                    if (slot.pick != null || slot.imageId != null) {
                        Row {
                            if (slot.imageId != null) TextButton(onClick = { onPreview(slot.imageId) }) { Text("Preview") }
                            if (slot.pick != null) TextButton(onClick = launch) {
                                Text(if (slot.selected) "Replace" else "Add")
                            }
                        }
                    }
                    if (slot.selected && slot.remove != null) TextButton(onClick = slot.remove) { Text("Remove") }
                }
            }
        }
    }
}
