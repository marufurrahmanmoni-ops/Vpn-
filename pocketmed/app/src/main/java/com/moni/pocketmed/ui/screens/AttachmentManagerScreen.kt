package com.moni.pocketmed.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import com.moni.pocketmed.AppContainer
import com.moni.pocketmed.R
import com.moni.pocketmed.attach.ProcessedAttachment
import com.moni.pocketmed.ui.chat.AttachmentChip
import com.moni.pocketmed.ui.components.ScreenScaffold
import com.moni.pocketmed.ui.components.SectionCard
import kotlinx.coroutines.launch
import java.io.File
import java.text.DateFormat
import java.util.Date

@Composable
fun AttachmentManagerScreen(c: AppContainer, onBack: () -> Unit) {
    val all by c.chats.allAttachments.collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    var preview by remember { mutableStateOf<ProcessedAttachment?>(null) }
    var renaming by remember { mutableStateOf<ProcessedAttachment?>(null) }

    ScreenScaffold(stringResource(R.string.attachment_manager), onBack) {
        if (all.isEmpty()) Text(stringResource(R.string.no_attachments))
        Text(stringResource(R.string.attachments_note), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        all.forEach { s ->
            val a = s.data
            SectionCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { AttachmentChip(a, onRemove = null, onClick = { preview = a }) }
                    IconButton(onClick = { renaming = a }) { Icon(Icons.Default.Edit, stringResource(R.string.rename)) }
                    IconButton(onClick = { scope.launch { c.chats.deleteAttachment(a.id) } }) {
                        Icon(Icons.Default.Delete, stringResource(R.string.delete))
                    }
                }
                Text(DateFormat.getDateTimeInstance().format(Date(s.createdAt)), style = MaterialTheme.typography.labelSmall)
                a.notes.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
    }

    preview?.let { AttachmentPreview(c, it) { preview = null } }
    renaming?.let { a ->
        var name by remember(a.id) { mutableStateOf(a.displayName) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text(stringResource(R.string.rename)) },
            text = { OutlinedTextField(name, { name = it }, singleLine = true) },
            confirmButton = { TextButton(onClick = {
                renaming = null; scope.launch { c.chats.renameAttachment(a.id, name.trim().ifBlank { a.displayName }) }
            }) { Text(stringResource(R.string.save)) } },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** Full-screen viewer: pinch-zoom/pan/rotate for images and PDF pages, searchable text for documents. */
@Composable
fun AttachmentPreview(c: AppContainer, a: ProcessedAttachment, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black).systemBarsPadding()) {
            if (a.imagePaths.isNotEmpty()) {
                var page by remember { mutableIntStateOf(0) }
                var scale by remember { mutableFloatStateOf(1f) }
                var offset by remember { mutableStateOf(Offset.Zero) }
                var rotation by remember { mutableFloatStateOf(0f) }
                val state = rememberTransformableState { z, pan, _ ->
                    scale = (scale * z).coerceIn(1f, 8f); offset += pan
                }
                AsyncImage(
                    model = File(a.imagePaths[page]), contentDescription = a.displayName,
                    modifier = Modifier.fillMaxSize().transformable(state).graphicsLayer {
                        scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y; rotationZ = rotation
                    },
                )
                Row(Modifier.align(Alignment.BottomCenter).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (a.imagePaths.size > 1) {
                        TextButton(onClick = { if (page > 0) { page--; scale = 1f; offset = Offset.Zero } }) { Text("‹", color = Color.White) }
                        Text("${page + 1} / ${a.imagePaths.size}", color = Color.White)
                        TextButton(onClick = { if (page < a.imagePaths.lastIndex) { page++; scale = 1f; offset = Offset.Zero } }) { Text("›", color = Color.White) }
                    }
                    IconButton(onClick = { rotation = (rotation + 90f) % 360f }) {
                        Icon(Icons.AutoMirrored.Filled.RotateRight, stringResource(R.string.rotate), tint = Color.White)
                    }
                }
            } else {
                val text = remember(a.id) { c.attachments.readText(a) ?: "" }
                var q by remember { mutableStateOf("") }
                Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).padding(12.dp)) {
                    OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth().padding(end = 40.dp),
                        placeholder = { Text(stringResource(R.string.search_in_document)) }, singleLine = true)
                    val hits = if (q.length >= 2) Regex(Regex.escape(q), RegexOption.IGNORE_CASE).findAll(text).count() else 0
                    if (q.length >= 2) Text(stringResource(R.string.matches, hits), style = MaterialTheme.typography.labelSmall)
                    Text(
                        if (a.audioPath != null) androidx.compose.ui.text.AnnotatedString(stringResource(R.string.audio_preview_note, a.audioSeconds))
                        else highlight(text.take(200_000), q),
                        modifier = Modifier.verticalScroll(rememberScrollState()).padding(top = 8.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            IconButton(onClick = onClose, modifier = Modifier.align(Alignment.TopEnd)) {
                Icon(Icons.Default.Close, stringResource(R.string.close),
                    tint = if (a.imagePaths.isNotEmpty()) Color.White else MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

@Composable
private fun highlight(text: String, q: String) = buildAnnotatedString {
    if (q.length < 2) { append(text); return@buildAnnotatedString }
    var i = 0
    val lower = text.lowercase(); val ql = q.lowercase()
    val bg = MaterialTheme.colorScheme.tertiaryContainer
    while (i < text.length) {
        val j = lower.indexOf(ql, i)
        if (j < 0) { append(text.substring(i)); break }
        append(text.substring(i, j))
        withStyle(SpanStyle(background = bg)) { append(text.substring(j, j + q.length)) }
        i = j + q.length
    }
}
