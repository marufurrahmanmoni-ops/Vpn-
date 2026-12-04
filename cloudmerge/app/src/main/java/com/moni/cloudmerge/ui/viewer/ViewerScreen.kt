package com.moni.cloudmerge.ui.viewer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.annotation.OptIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import com.moni.cloudmerge.R
import com.moni.cloudmerge.data.auth.GoogleAuthManager
import com.moni.cloudmerge.data.drive.DriveApi
import com.moni.cloudmerge.data.drive.readUpTo
import com.moni.cloudmerge.data.repo.FileOpener
import com.moni.cloudmerge.domain.model.FileItem
import com.moni.cloudmerge.domain.model.FileKind
import com.moni.cloudmerge.domain.model.FileSource
import com.moni.cloudmerge.ui.OpenFileBus
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import javax.inject.Inject

sealed interface Preview {
    data object Loading : Preview
    data class Image(val model: Any) : Preview
    data class Media(val uri: String, val headers: Map<String, String>) : Preview
    data class Pdf(val pages: List<Bitmap>, val total: Int) : Preview
    data class Text(val text: String, val truncated: Boolean) : Preview
    data class Unsupported(val reason: String? = null) : Preview
}

@HiltViewModel
class ViewerViewModel @Inject constructor(
    bus: OpenFileBus,
    private val auth: GoogleAuthManager,
    private val drive: DriveApi,
    private val opener: FileOpener,
    val okHttp: OkHttpClient,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    val item: FileItem? = bus.current.value
    val preview = MutableStateFlow<Preview>(Preview.Loading)
    val launch = MutableStateFlow<android.content.Intent?>(null)

    init { viewModelScope.launch { preview.value = runCatching { build() }.getOrElse { Preview.Unsupported(it.message) } } }

    private suspend fun authHeaders(src: FileSource.Drive) = mapOf("Authorization" to "Bearer " + auth.accessToken(src.accountId))

    private suspend fun build(): Preview {
        val item = item ?: return Preview.Unsupported()
        val src = item.source
        // Encrypted files must be decrypted sequentially: fetch to cache first.
        val kind = if (item.encrypted) com.moni.cloudmerge.domain.model.MimeKinds.kindOf(item.mimeType, item.name.removeSuffix(".cme")) else item.kind
        return when (kind) {
            FileKind.IMAGE -> when {
                item.encrypted -> Preview.Image(opener.prepare(item).file!!)
                src is FileSource.Drive -> Preview.Image(ImageRequest.Builder(context).data(drive.mediaUrl(src.fileId))
                    .httpHeaders(NetworkHeaders.Builder().apply { authHeaders(src).forEach { (k, v) -> set(k, v) } }.build()).build())
                src is FileSource.Local -> Preview.Image(Uri.parse(src.documentUri))
                else -> Preview.Unsupported()
            }
            FileKind.VIDEO, FileKind.AUDIO -> when {
                item.encrypted -> Preview.Media(opener.prepare(item).uri.toString(), emptyMap())
                // Streams with HTTP Range requests: playback starts without downloading the file.
                src is FileSource.Drive -> Preview.Media(drive.mediaUrl(src.fileId), authHeaders(src))
                src is FileSource.Local -> Preview.Media(src.documentUri, emptyMap())
                else -> Preview.Unsupported()
            }
            FileKind.PDF -> renderPdf(item)
            FileKind.GOOGLE_WORKSPACE -> renderPdfExport(item)
            FileKind.TEXT -> Preview.Text(readText(item), truncatedFlag)
            else -> Preview.Unsupported()
        }
    }

    private var truncatedFlag = false

    // InputStream.readNBytes needs API 33; minSdk is 29.
    private fun java.io.InputStream.readAtMost(n: Int): ByteArray {
        val buf = ByteArray(n)
        val got = readUpTo(buf, n)
        return buf.copyOf(got)
    }

    private suspend fun readText(item: FileItem): String = withContext(Dispatchers.IO) {
        val limit = 1024 * 1024
        val bytes = when (val src = item.source) {
            is FileSource.Drive -> if (item.encrypted) opener.prepare(item).file!!.inputStream().use { it.readAtMost(limit + 1) }
                else drive.download(src.accountId, src.fileId, 0, limit.toLong()).use { it.body.byteStream().readAtMost(limit + 1) }
            is FileSource.Local -> context.contentResolver.openInputStream(Uri.parse(src.documentUri))!!.use { it.readAtMost(limit + 1) }
            else -> ByteArray(0)
        }
        truncatedFlag = bytes.size > limit || (item.size > limit)
        bytes.take(limit).toByteArray().decodeToString()
    }

    private suspend fun renderPdfExport(item: FileItem): Preview {
        // Google Docs/Sheets/Slides: export to PDF for an in-app preview.
        val src = item.source as? FileSource.Drive ?: return Preview.Unsupported()
        val file = withContext(Dispatchers.IO) {
            val f = java.io.File(context.cacheDir, "open/${src.fileId.take(16)}_preview.pdf").apply { parentFile?.mkdirs() }
            drive.export(src.accountId, src.fileId, "application/pdf").use { r -> f.outputStream().use { r.body.byteStream().copyTo(it) } }
            f
        }
        return pdfFrom(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY))
    }

    private suspend fun renderPdf(item: FileItem): Preview {
        val pfd = when (val src = item.source) {
            is FileSource.Local -> withContext(Dispatchers.IO) { context.contentResolver.openFileDescriptor(Uri.parse(src.documentUri), "r")!! }
            else -> ParcelFileDescriptor.open(opener.prepare(item).file!!, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        return pdfFrom(pfd)
    }

    /** Renders up to 30 pages at screen width (memory-bounded). */
    private suspend fun pdfFrom(pfd: ParcelFileDescriptor): Preview = withContext(Dispatchers.IO) {
        pfd.use { fd ->
            PdfRenderer(fd).use { renderer ->
                val width = context.resources.displayMetrics.widthPixels.coerceAtMost(1080)
                // Bitmaps are ARGB_8888: bound the total so long documents cannot exhaust memory.
                val budget = 96L * 1024 * 1024
                var used = 0L
                val pages = mutableListOf<Bitmap>()
                for (i in 0 until minOf(renderer.pageCount, 30)) {
                    val bmp = renderer.openPage(i).use { page ->
                        val h = (width.toFloat() / page.width * page.height).toInt().coerceIn(1, width * 4)
                        if (used + width.toLong() * h * 4 > budget && pages.isNotEmpty()) return@use null
                        Bitmap.createBitmap(width, h, Bitmap.Config.ARGB_8888).also {
                            it.eraseColor(android.graphics.Color.WHITE)
                            page.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        }
                    } ?: break
                    used += bmp.allocationByteCount
                    pages += bmp
                }
                Preview.Pdf(pages, renderer.pageCount)
            }
        }
    }

    fun openExternal() = viewModelScope.launch { item?.let { runCatching { opener.prepare(it) }.onSuccess { p -> launch.value = android.content.Intent.createChooser(opener.viewIntent(p), null).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK) } } }
    fun share() = viewModelScope.launch { item?.let { runCatching { opener.prepare(it) }.onSuccess { p -> launch.value = opener.shareIntent(listOf(p)) } } }
}

@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ViewerScreen(onBack: () -> Unit, vm: ViewerViewModel = hiltViewModel()) {
    val preview by vm.preview.collectAsState()
    val intent by vm.launch.collectAsState()
    val context = LocalContext.current
    LaunchedEffect(intent) { intent?.let { runCatching { context.startActivity(it) }; vm.launch.value = null } }
    Scaffold(topBar = {
        TopAppBar(title = { Text(vm.item?.name ?: "", maxLines = 1) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } },
            actions = {
                IconButton(onClick = vm::share) { Icon(Icons.Outlined.Share, stringResource(R.string.files_share)) }
                IconButton(onClick = vm::openExternal) { Icon(Icons.Outlined.OpenInNew, stringResource(R.string.files_open_with)) }
            })
    }) { padding ->
        Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) {
            when (val p = preview) {
                Preview.Loading -> Column(horizontalAlignment = Alignment.CenterHorizontally) { CircularProgressIndicator(); Spacer(Modifier.height(12.dp)); Text(stringResource(R.string.viewer_preparing)) }
                is Preview.Image -> ZoomableImage(p.model)
                is Preview.Media -> MediaPlayer(p, vm.okHttp)
                is Preview.Pdf -> LazyColumn(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainer)) {
                    items(p.pages.size) { i ->
                        Image(p.pages[i].asImageBitmap(), null, Modifier.fillMaxWidth().padding(8.dp), contentScale = ContentScale.FillWidth)
                        Text(stringResource(R.string.viewer_page, i + 1, p.total), style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 12.dp))
                    }
                }
                is Preview.Text -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()).padding(12.dp)) {
                    if (p.truncated) Text(stringResource(R.string.viewer_truncated), color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.labelSmall)
                    Text(p.text, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                }
                is Preview.Unsupported -> Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                    Text(p.reason ?: stringResource(R.string.viewer_unsupported))
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = vm::openExternal) { Text(stringResource(R.string.files_open_with)) }
                }
            }
        }
    }
}

@Composable
private fun ZoomableImage(model: Any) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    val state = rememberTransformableState { zoom, pan, _ ->
        scale = (scale * zoom).coerceIn(1f, 6f)
        offset = if (scale == 1f) androidx.compose.ui.geometry.Offset.Zero else offset + pan
    }
    AsyncImage(model, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().background(Color.Black).transformable(state)
        .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y))
}

@OptIn(UnstableApi::class)
@Composable
private fun MediaPlayer(p: Preview.Media, okHttp: OkHttpClient) {
    val context = LocalContext.current
    val player = remember(p.uri) {
        val http = OkHttpDataSource.Factory(okHttp).setDefaultRequestProperties(p.headers)
        val factory = DefaultDataSource.Factory(context, http)
        ExoPlayer.Builder(context).setMediaSourceFactory(DefaultMediaSourceFactory(factory)).build().apply {
            setMediaItem(MediaItem.fromUri(p.uri))
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    AndroidView(factory = { PlayerView(it).apply { this.player = player } }, modifier = Modifier.fillMaxSize().background(Color.Black))
}
