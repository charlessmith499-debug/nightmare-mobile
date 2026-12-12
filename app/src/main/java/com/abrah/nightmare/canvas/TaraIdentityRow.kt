package com.abrah.nightmare.canvas

import android.graphics.ImageDecoder
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

internal data class TaraIdentitySlot(
    val label: String,
    val imageId: String?,
    val thumbnail: ImageBitmap?,
    val selected: Boolean,
    val uri: String?,
    val pick: ((String) -> Unit)?,
    val remove: (() -> Unit)?,
)

@Composable
internal fun TaraIdentityRow(slots: List<TaraIdentitySlot>, onPreview: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Identity references · ${slots.count { it.selected }} of ${slots.size}", style = MaterialTheme.typography.titleSmall)
        Text("At the first clear pair, Picture 1 follows the left dancer and Picture 2 the right.",
            style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            slots.forEach { slot ->
                val launch = rememberImagePick { uri -> slot.pick?.invoke(uri) }
                val sourceThumbnail = if (slot.thumbnail == null && slot.uri != null) {
                    photoThumbnail(slot.uri)
                } else null
                val thumbnail = slot.thumbnail ?: sourceThumbnail
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(slot.label, style = MaterialTheme.typography.labelLarge)
                    val view = slot.imageId?.let { id -> Modifier.clickable { onPreview(id) } } ?: Modifier
                    Box(Modifier.size(64.dp).then(view), contentAlignment = Alignment.Center) {
                        thumbnail?.let {
                            Image(it, slot.label, contentScale = ContentScale.Crop, modifier = Modifier.size(64.dp))
                        } ?: Text(if (slot.selected) "Selected" else "Empty", style = MaterialTheme.typography.labelSmall)
                    }
                    if (slot.pick != null) TextButton(onClick = launch) {
                        Text(if (slot.selected) "Replace" else "Add")
                    }
                    if (slot.selected && slot.remove != null) TextButton(onClick = slot.remove) { Text("Remove") }
                }
            }
        }
    }
}

@Composable
private fun photoThumbnail(uri: String): ImageBitmap? {
    val resolver = LocalContext.current.contentResolver
    val bitmap by produceState<ImageBitmap?>(null, uri, resolver) {
        value = null
        value = withContext(Dispatchers.IO) {
            runCatching {
                val source = ImageDecoder.createSource(resolver, Uri.parse(uri))
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    val scale = minOf(1.0, 128.0 / maxOf(info.size.width, info.size.height))
                    decoder.setTargetSize((info.size.width * scale).roundToInt().coerceAtLeast(1),
                        (info.size.height * scale).roundToInt().coerceAtLeast(1))
                }.asImageBitmap()
            }.getOrNull()
        }
    }
    return bitmap
}
