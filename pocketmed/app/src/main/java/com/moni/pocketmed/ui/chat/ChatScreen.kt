package com.moni.pocketmed.ui.chat

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.MedicalInformation
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.core.net.toUri
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import coil3.compose.AsyncImage
import com.moni.pocketmed.R
import com.moni.pocketmed.attach.AttachmentKind
import com.moni.pocketmed.attach.ProcessedAttachment
import com.moni.pocketmed.core.device.formatBytes
import com.moni.pocketmed.data.ChatMessage
import com.moni.pocketmed.inference.EmergencyDetector
import com.moni.pocketmed.inference.EngineState
import com.moni.pocketmed.ui.Routes
import com.moni.pocketmed.ui.components.MarkdownText
import kotlinx.coroutines.launch
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(vm: ChatViewModel, navigate: (String) -> Unit) {
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val messages by vm.messages.collectAsState()
    val streaming by vm.streamingText.collectAsState()
    val webStatus by vm.webStatus.collectAsState()
    val generating by vm.generating.collectAsState()
    val loading by vm.loading.collectAsState()
    val engine by vm.engineState.collectAsState()
    val title by vm.title.collectAsState()
    val notice by vm.notice.collectAsState()
    val emergency by vm.emergency.collectAsState()
    val stats by vm.lastStats.collectAsState()
    val recording by vm.recording.collectAsState()
    var showAttachSheet by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    LaunchedEffect(messages.size, streaming?.length) {
        val count = messages.size + (if (streaming != null) 1 else 0)
        if (count > 0) listState.animateScrollToItem(count - 1)
    }

    ModalNavigationDrawer(
        drawerState = drawer,
        drawerContent = {
            ChatDrawer(vm, onSelect = { scope.launch { drawer.close() } }, navigate = { r ->
                scope.launch { drawer.close() }; navigate(r)
            })
        },
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = { scope.launch { drawer.open() } }) {
                            Icon(Icons.Default.Menu, stringResource(R.string.menu))
                        }
                    },
                    title = {
                        Column {
                            Text(title ?: stringResource(R.string.app_name), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleMedium)
                            ModelStatusLine(engine, loading, stats?.let { s ->
                                val used = s.contextTokensUsed
                                if (used != null && s.contextTokensMax > 0) "$used/${s.contextTokensMax} ctx" else null
                            }, onClick = { navigate(Routes.MODELS) })
                        }
                    },
                    actions = {
                        Icon(Icons.Outlined.WifiOff, stringResource(R.string.offline_ready),
                            tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(end = 4.dp).size(18.dp))
                        IconButton(onClick = { vm.newChat() }) { Icon(Icons.Default.Add, stringResource(R.string.new_chat)) }
                    },
                )
            },
        ) { pad ->
            Column(Modifier.padding(pad).fillMaxSize().imePadding()) {
                AnimatedVisibility(emergency != null) {
                    emergency?.let { EmergencyBanner(it) { vm.emergency.value = null } }
                }
                Box(Modifier.weight(1f)) {
                    if (messages.isEmpty() && streaming == null) {
                        EmptyState(
                            onPrompt = { vm.input.value = it },
                            onAttach = { showAttachSheet = true },
                            onVoice = { vm.startRecording() },
                        )
                    } else {
                        SelectionContainer {
                            LazyColumn(state = listState, contentPadding = PaddingValues(12.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                items(messages, key = { it.id }) { m ->
                                    MessageBubble(vm, m, isLastModel = !m.fromUser && m.id == messages.lastOrNull { !it.fromUser }?.id && !generating)
                                }
                                streaming?.let { s ->
                                    item(key = "streaming") { StreamingBubble(s, webStatus) }
                                }
                            }
                        }
                    }
                }
                InputBar(vm, generating, onPlus = { showAttachSheet = true })
            }
        }
    }

    if (showAttachSheet) AttachSheet(vm) { showAttachSheet = false }
    recording?.let { (level, sec) -> RecordingDialog(level, sec, onStop = { vm.stopRecording() }) }
    notice?.let { n -> NoticeDialog(n, vm, navigate) }
}

@Composable
private fun ModelStatusLine(engine: EngineState, loading: Boolean, ctx: String?, onClick: () -> Unit) {
    val text = when {
        engine is EngineState.Loading -> stringResource(R.string.loading_model_on, engine.attempt)
        loading -> stringResource(R.string.loading_model)
        engine is EngineState.Ready -> buildString {
            append(engine.model.meta.displayName.substringBefore(" (")); append(" · "); append(engine.backend)
            ctx?.let { append(" · ").append(it) }
        }
        engine is EngineState.Failed -> stringResource(R.string.model_failed_short)
        else -> stringResource(R.string.model_not_loaded)
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable(onClick = onClick)) {
        Icon(Icons.Outlined.Memory, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(4.dp))
        Text(text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun EmergencyBanner(kind: EmergencyDetector.Kind, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.Top) {
            Icon(Icons.Default.Warning, null, tint = MaterialTheme.colorScheme.error)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(if (kind == EmergencyDetector.Kind.SELF_HARM) R.string.emergency_self_harm else R.string.emergency_medical),
                    color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodyMedium,
                )
                Row {
                    TextButton(onClick = {
                        ctx.startActivity(Intent(Intent.ACTION_DIAL, "tel:999".toUri()))
                    }) { Text(stringResource(R.string.call_999)) }
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.dismiss)) }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun EmptyState(onPrompt: (String) -> Unit, onAttach: () -> Unit, onVoice: () -> Unit) {
    val suggestions = listOf(
        R.string.sg_analyse_report to R.string.sgp_analyse_report,
        R.string.sg_blood_test to R.string.sgp_blood_test,
        R.string.sg_image to R.string.sgp_image,
        R.string.sg_compare to R.string.sgp_compare,
        R.string.sg_prescription to R.string.sgp_prescription,
        R.string.sg_question to R.string.sgp_question,
        R.string.sg_summarize to R.string.sgp_summarize,
    )
    val texts = suggestions.map { (l, p) -> stringResource(l) to stringResource(p) }
    Column(
        Modifier.fillMaxSize().padding(20.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Outlined.MedicalInformation, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(12.dp))
        Text(stringResource(R.string.empty_title), style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(6.dp))
        Text(stringResource(R.string.empty_subtitle), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(20.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            texts.forEachIndexed { i, (label, prompt) ->
                AssistChip(onClick = {
                    onPrompt(prompt)
                    if (i in setOf(0, 1, 2, 3, 4, 6)) onAttach()
                }, label = { Text(label) })
            }
            AssistChip(onClick = onVoice, label = { Text(stringResource(R.string.sg_voice)) },
                leadingIcon = { Icon(Icons.Default.Mic, null, Modifier.size(16.dp)) })
        }
        Spacer(Modifier.height(20.dp))
        Text(stringResource(R.string.disclaimer_short), style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun StreamingBubble(text: String, webStatus: String?) {
    Column(Modifier.fillMaxWidth()) {
        if (text.isEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text(webStatus ?: stringResource(R.string.thinking), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else MarkdownText(text + " ▍")
    }
}

@Composable
private fun MessageBubble(vm: ChatViewModel, m: ChatMessage, isLastModel: Boolean) {
    val clipboard = LocalClipboardManager.current
    val cache by vm.attachmentCache.collectAsState()
    val speaking by vm.speakingId.collectAsState()
    var editing by remember { mutableStateOf(false) }
    var confirmShare by remember { mutableStateOf(false) }
    val ctx = LocalContext.current

    if (m.fromUser) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
            val atts = m.attachmentIds.mapNotNull { cache[it] }
            if (atts.isNotEmpty()) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    atts.forEach { AttachmentChip(it, onRemove = null, onClick = { vm.reuse(it) }) }
                }
                Spacer(Modifier.height(4.dp))
            }
            if (m.text.isNotBlank()) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp),
                    modifier = Modifier.widthIn(max = 320.dp),
                ) {
                    Text(m.text, Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        color = MaterialTheme.colorScheme.onPrimaryContainer, style = MaterialTheme.typography.bodyLarge)
                }
            }
            Row {
                IconButton(onClick = { clipboard.setText(AnnotatedString(m.text)) }, Modifier.size(32.dp)) {
                    Icon(Icons.Default.ContentCopy, stringResource(R.string.copy), Modifier.size(16.dp))
                }
                IconButton(onClick = { editing = true }, Modifier.size(32.dp)) {
                    Icon(Icons.Default.Edit, stringResource(R.string.edit), Modifier.size(16.dp))
                }
            }
        }
    } else {
        Column(Modifier.fillMaxWidth()) {
            if (m.status == "error") {
                Text(stringResource(R.string.generation_error), color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.labelMedium)
            }
            MarkdownText(m.text)
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { clipboard.setText(AnnotatedString(m.text)) }, Modifier.size(32.dp)) {
                    Icon(Icons.Default.ContentCopy, stringResource(R.string.copy), Modifier.size(16.dp))
                }
                IconButton(onClick = { confirmShare = true }, Modifier.size(32.dp)) {
                    Icon(Icons.Default.Share, stringResource(R.string.share), Modifier.size(16.dp))
                }
                IconButton(onClick = { vm.speak(m) }, Modifier.size(32.dp)) {
                    Icon(if (speaking == m.id) Icons.Default.Stop else Icons.AutoMirrored.Filled.VolumeUp,
                        stringResource(R.string.read_aloud), Modifier.size(16.dp))
                }
                if (isLastModel) IconButton(onClick = { vm.regenerate() }, Modifier.size(32.dp)) {
                    Icon(Icons.Default.Refresh, stringResource(R.string.regenerate), Modifier.size(16.dp))
                }
                vm.statsOf(m)?.let { s ->
                    Text(
                        buildString {
                            append(s.backend)
                            s.tokPerSec?.let { append(" · %.1f tok/s".format(it)) }
                            if (s.ttftMs >= 0) append(" · TTFT %.1f s".format(s.ttftMs / 1000.0))
                        },
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }

    if (editing) {
        var text by remember { mutableStateOf(m.text) }
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text(stringResource(R.string.edit_message)) },
            text = { OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), minLines = 3) },
            confirmButton = { TextButton(onClick = { editing = false; vm.editAndResend(m, text) }) { Text(stringResource(R.string.resend)) } },
            dismissButton = { TextButton(onClick = { editing = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (confirmShare) {
        AlertDialog(
            onDismissRequest = { confirmShare = false },
            title = { Text(stringResource(R.string.share_consent_title)) },
            text = { Text(stringResource(R.string.share_consent_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmShare = false
                    ctx.startActivity(Intent.createChooser(
                        Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, m.text), null))
                }) { Text(stringResource(R.string.share)) }
            },
            dismissButton = { TextButton(onClick = { confirmShare = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
fun AttachmentChip(a: ProcessedAttachment, onRemove: (() -> Unit)?, onClick: (() -> Unit)? = null, progress: Boolean = false, error: String? = null) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (error != null) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.width(150.dp).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
    ) {
        Row(Modifier.padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
            val thumb = a.thumbnailPath
            if (thumb != null) {
                AsyncImage(model = File(thumb), contentDescription = null, contentScale = ContentScale.Crop,
                    modifier = Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)))
            } else {
                Box(Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center) {
                    Icon(kindIcon(a.kind), null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
                }
            }
            Spacer(Modifier.width(6.dp))
            Column(Modifier.weight(1f)) {
                Text(a.displayName, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    error ?: when {
                        progress -> stringResource(R.string.processing)
                        a.kind == AttachmentKind.PDF -> "PDF · ${a.imagePaths.size}/${a.pageCount} p"
                        a.kind == AttachmentKind.AUDIO -> "${a.audioSeconds} s · ${formatBytes(a.sizeBytes)}"
                        else -> "${a.kind.name.lowercase()} · ${formatBytes(a.sizeBytes)}"
                    },
                    style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (onRemove != null) IconButton(onClick = onRemove, Modifier.size(24.dp)) {
                Icon(Icons.Default.Close, stringResource(R.string.remove), Modifier.size(14.dp))
            }
        }
    }
}

fun kindIcon(k: AttachmentKind) = when (k) {
    AttachmentKind.IMAGE -> Icons.Default.Image
    AttachmentKind.PDF -> Icons.Default.PictureAsPdf
    AttachmentKind.SPREADSHEET -> Icons.Default.TableChart
    AttachmentKind.AUDIO -> Icons.Default.AudioFile
    else -> Icons.Default.Description
}

@Composable
private fun InputBar(vm: ChatViewModel, generating: Boolean, onPlus: () -> Unit) {
    val text by vm.input.collectAsState()
    val pending by vm.pending.collectAsState()
    val ctx = LocalContext.current
    val res = androidx.compose.ui.platform.LocalResources.current
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) vm.startRecording() else vm.notice.value = ChatNotice.Info(res.getString(R.string.mic_denied))
    }
    Surface(tonalElevation = 2.dp, modifier = Modifier.navigationBarsPadding()) {
        Column(Modifier.padding(8.dp)) {
            if (pending.isNotEmpty()) {
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    pending.forEach { p ->
                        val shown = p.data ?: ProcessedAttachment(p.key, AttachmentKind.DOCUMENT, p.name, "", 0)
                        AttachmentChip(shown, onRemove = { vm.removePending(p.key) }, progress = p.processing, error = p.error)
                    }
                }
                if (pending.any { it.processing }) LinearProgressIndicator(Modifier.fillMaxWidth().padding(bottom = 4.dp))
            }
            Row(verticalAlignment = Alignment.Bottom) {
                IconButton(onClick = onPlus) { Icon(Icons.Default.Add, stringResource(R.string.attach)) }
                val webOn by vm.settings.collectAsState()
                val webNext by vm.webNext.collectAsState()
                if (webOn?.webEnabled == true) {
                    IconToggleButton(checked = webNext, onCheckedChange = { vm.webNext.value = it }) {
                        Icon(Icons.Default.Language,
                            stringResource(if (webNext) R.string.web_toggle_on else R.string.web_toggle_off),
                            tint = if (webNext) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                TextField(
                    value = text, onValueChange = { vm.input.value = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text(stringResource(if (vm.webNext.collectAsState().value) R.string.input_hint_web else R.string.input_hint)) },
                    maxLines = 6,
                    shape = RoundedCornerShape(24.dp),
                    colors = TextFieldDefaults.colors(
                        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                    ),
                )
                if (!generating && text.isBlank() && pending.isEmpty()) {
                    IconButton(onClick = {
                        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) vm.startRecording()
                        else micPermission.launch(Manifest.permission.RECORD_AUDIO)
                    }) { Icon(Icons.Default.Mic, stringResource(R.string.record_audio)) }
                } else if (generating) {
                    FilledIconButton(onClick = { vm.stop() }) { Icon(Icons.Default.Stop, stringResource(R.string.stop)) }
                } else {
                    FilledIconButton(onClick = { vm.send() }) { Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.send)) }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AttachSheet(vm: ChatViewModel, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val chatAtts by vm.chatAttachments.collectAsState()
    var cameraUri by remember { mutableStateOf<Uri?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        cameraUri?.let { if (ok) vm.attach(listOf(it)) }
        onDismiss()
    }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { uris ->
        vm.attach(uris); onDismiss()
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        vm.attach(uris); onDismiss()
    }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) vm.startRecording(); onDismiss()
    }
    fun launchCamera() {
        val dir = File(ctx.cacheDir, "camera").apply { mkdirs() }
        val f = File(dir, "capture_${System.currentTimeMillis()}.jpg")
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
        cameraUri = uri
        camera.launch(uri)
    }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(bottom = 24.dp)) {
            SheetItem(Icons.Default.PhotoCamera, R.string.att_camera) { launchCamera() }
            SheetItem(Icons.Default.PhotoLibrary, R.string.att_gallery) {
                photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
            SheetItem(Icons.Default.FolderOpen, R.string.att_files) { files.launch(arrayOf("*/*")) }
            SheetItem(Icons.Outlined.DocumentScanner, R.string.att_scan, R.string.att_scan_note) { launchCamera() }
            SheetItem(Icons.Default.Mic, R.string.att_record) {
                if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    vm.startRecording(); onDismiss()
                } else micPermission.launch(Manifest.permission.RECORD_AUDIO)
            }
            SheetItem(Icons.Default.Description, R.string.att_report, R.string.att_report_note) {
                files.launch(arrayOf("application/pdf", "image/*", "text/*",
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "application/json", "application/xml"))
            }
            SheetItem(Icons.Default.Image, R.string.att_imaging, R.string.att_imaging_note) {
                files.launch(arrayOf("image/*"))
            }
            if (chatAtts.isNotEmpty()) {
                Text(stringResource(R.string.reuse_from_chat), style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 4.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    chatAtts.forEach { a -> AttachmentChip(a, onRemove = null, onClick = { vm.reuse(a); onDismiss() }) }
                }
            }
        }
    }
}

@Composable
private fun SheetItem(icon: androidx.compose.ui.graphics.vector.ImageVector, label: Int, note: Int? = null, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(stringResource(label)) },
        supportingContent = note?.let { { Text(stringResource(it)) } },
        leadingContent = { Icon(icon, null) },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
private fun RecordingDialog(level: Float, seconds: Int, onStop: () -> Unit) {
    AlertDialog(
        onDismissRequest = {},
        icon = { Icon(Icons.Default.Mic, null, tint = MaterialTheme.colorScheme.error) },
        title = { Text(stringResource(R.string.recording)) },
        text = {
            Column {
                LinearProgressIndicator(progress = { level.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.recording_seconds, seconds, com.moni.pocketmed.attach.WavRecorder.MAX_SECONDS))
            }
        },
        confirmButton = { TextButton(onClick = onStop) { Text(stringResource(R.string.stop)) } },
    )
}

@Composable
private fun NoticeDialog(n: ChatNotice, vm: ChatViewModel, navigate: (String) -> Unit) {
    val dismiss = { vm.notice.value = null }
    when (n) {
        is ChatNotice.Info -> AlertDialog(onDismissRequest = dismiss, text = { Text(n.text) },
            confirmButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.ok)) } })
        is ChatNotice.Error -> AlertDialog(onDismissRequest = dismiss,
            icon = { Icon(Icons.Default.Warning, null) },
            title = { Text(stringResource(R.string.error)) }, text = { Text(n.text) },
            confirmButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.ok)) } },
            dismissButton = { TextButton(onClick = { dismiss(); navigate(Routes.MODELS) }) { Text(stringResource(R.string.models)) } })
        ChatNotice.NoModel -> AlertDialog(onDismissRequest = dismiss,
            title = { Text(stringResource(R.string.no_model_title)) }, text = { Text(stringResource(R.string.no_model_body)) },
            confirmButton = { TextButton(onClick = { dismiss(); navigate(Routes.MODELS) }) { Text(stringResource(R.string.open_model_manager)) } },
            dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.cancel)) } })
        is ChatNotice.LowRam -> AlertDialog(onDismissRequest = dismiss,
            title = { Text(stringResource(R.string.low_ram_title)) },
            text = { Text(stringResource(R.string.low_ram_body, n.haveGb, n.needGb)) },
            confirmButton = { TextButton(onClick = { dismiss(); vm.loadModel(force = true) }) { Text(stringResource(R.string.try_anyway)) } },
            dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.cancel)) } })
        is ChatNotice.WrongChip -> AlertDialog(onDismissRequest = dismiss,
            title = { Text(stringResource(R.string.wrong_chip_title)) },
            text = { Text(stringResource(R.string.wrong_chip_body, n.required, n.have)) },
            confirmButton = { TextButton(onClick = { dismiss(); navigate(Routes.MODELS) }) { Text(stringResource(R.string.models)) } },
            dismissButton = { TextButton(onClick = { dismiss(); vm.loadModel(force = true) }) { Text(stringResource(R.string.try_anyway)) } })
    }
}
