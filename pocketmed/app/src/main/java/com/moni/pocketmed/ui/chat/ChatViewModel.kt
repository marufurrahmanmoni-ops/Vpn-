package com.moni.pocketmed.ui.chat

import android.app.Application
import com.moni.pocketmed.core.settings.AppSettings
import com.moni.pocketmed.web.PageReader
import com.moni.pocketmed.web.WebContext
import com.moni.pocketmed.web.WebResult
import com.moni.pocketmed.web.WebSource
import com.moni.pocketmed.R
import android.net.Uri
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.moni.pocketmed.PocketMedApp
import com.moni.pocketmed.attach.AttachmentKind
import com.moni.pocketmed.attach.AttachmentProcessor
import com.moni.pocketmed.attach.ProcessedAttachment
import com.moni.pocketmed.attach.WavRecorder
import com.moni.pocketmed.core.device.DeviceInfo
import com.moni.pocketmed.data.ChatMessage
import com.moni.pocketmed.data.ConversationSummary
import com.moni.pocketmed.inference.ContextWindow
import com.moni.pocketmed.inference.EmergencyDetector
import com.moni.pocketmed.inference.EngineState
import com.moni.pocketmed.inference.GenerationStats
import com.moni.pocketmed.inference.HistoryTurn
import com.moni.pocketmed.inference.LoadResult
import com.moni.pocketmed.inference.ModelLoader
import com.moni.pocketmed.inference.SystemPrompt
import com.moni.pocketmed.inference.TurnPart
import com.moni.pocketmed.model.Modality
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale
import java.util.UUID

data class PendingAttachment(
    val key: String,
    val name: String,
    val processing: Boolean,
    val data: ProcessedAttachment? = null,
    val error: String? = null,
)

@Serializable
data class StatsDto(
    val backend: String, val ttftMs: Long, val totalMs: Long,
    val decodeTokens: Int? = null, val tokPerSec: Double? = null, val prefillTokPerSec: Double? = null,
    val ctxUsed: Int? = null, val ctxMax: Int = 0, val model: String = "",
)

sealed interface ChatNotice {
    data class Error(val text: String) : ChatNotice
    data class LowRam(val haveGb: Double, val needGb: Double) : ChatNotice
    data class WrongChip(val required: String, val have: String) : ChatNotice
    data object NoModel : ChatNotice
    data class Info(val text: String) : ChatNotice
}

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModel(app: Application) : AndroidViewModel(app) {

    private val c = (app as PocketMedApp).container
    private val json = Json { ignoreUnknownKeys = true }

    val engineState: StateFlow<EngineState> = c.engine.state
    val settings = c.settings.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val search = MutableStateFlow("")
    val conversations: StateFlow<List<ConversationSummary>> =
        combine(c.chats.conversations, search) { list, q ->
            if (q.isBlank()) list else list.filter { it.title.contains(q.trim(), ignoreCase = true) }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val conversationId = MutableStateFlow<String?>(null)
    val title = MutableStateFlow<String?>(null)

    val messages: StateFlow<List<ChatMessage>> = conversationId.flatMapLatest { id ->
        if (id == null) flowOf(emptyList()) else c.chats.messages(id)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val chatAttachments: StateFlow<List<ProcessedAttachment>> = conversationId.flatMapLatest { id ->
        if (id == null) flowOf(emptyList()) else c.chats.attachmentsFor(id)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Attachments referenced by messages, cached for rendering bubbles. */
    val attachmentCache = MutableStateFlow<Map<String, ProcessedAttachment>>(emptyMap())

    val input = MutableStateFlow("")
    val pending = MutableStateFlow<List<PendingAttachment>>(emptyList())
    val streamingText = MutableStateFlow<String?>(null)
    val generating = MutableStateFlow(false)
    val loading = MutableStateFlow(false)
    val notice = MutableStateFlow<ChatNotice?>(null)
    val emergency = MutableStateFlow<EmergencyDetector.Kind?>(null)
    val lastStats: StateFlow<GenerationStats?> = c.engine.lastStats
    val recording = MutableStateFlow<Pair<Float, Int>?>(null)
    val speakingId = MutableStateFlow<String?>(null)
    /** "Search the web" switch in the input bar (only shown when web access is on in Settings). */
    val webNext = MutableStateFlow(false)
    /** What the web step is doing, shown in the reply bubble before the model starts. */
    val webStatus = MutableStateFlow<String?>(null)

    private var genJob: Job? = null
    private var recorder: WavRecorder? = null
    private var tts: TextToSpeech? = null

    init {
        // Load the model now, while the user is typing, instead of when they press send.
        viewModelScope.launch {
            if (c.settings.current().preloadModel) runCatching { ModelLoader.preload(c) }
        }
        viewModelScope.launch {
            messages.collect { list ->
                val ids = list.flatMap { it.attachmentIds }.filter { it !in attachmentCache.value }
                if (ids.isNotEmpty()) {
                    val loaded = c.chats.attachments(ids)
                    attachmentCache.update { m -> m + loaded.associateBy { it.id } }
                }
            }
        }
    }

    // ---- conversations ---------------------------------------------------------------------------

    fun newChat() {
        stop()
        conversationId.value = null
        title.value = null
        emergency.value = null
        pending.value = emptyList()
    }

    fun open(id: String) {
        if (id == conversationId.value) return
        stop()
        conversationId.value = id
        emergency.value = null
        viewModelScope.launch { title.value = c.chats.title(id) }
        c.engine.invalidateConversation()
    }

    fun rename(id: String, name: String) = viewModelScope.launch {
        c.chats.rename(id, name)
        if (id == conversationId.value) title.value = name
    }

    fun togglePin(s: ConversationSummary) = viewModelScope.launch { c.chats.setPinned(s.id, !s.pinned) }

    fun delete(id: String) = viewModelScope.launch {
        if (id == conversationId.value) newChat()
        c.chats.deleteConversation(id)
    }

    // ---- attachments -----------------------------------------------------------------------------

    fun attach(uris: List<Uri>) {
        val s = settings.value ?: return
        val limits = AttachmentProcessor.Limits(s.maxAttachmentMb * 1024L * 1024, s.pdfMaxPages)
        uris.take(MAX_ATTACHMENTS - pending.value.size).forEach { uri ->
            val key = UUID.randomUUID().toString()
            val name = uri.lastPathSegment?.substringAfterLast('/') ?: "file"
            pending.update { it + PendingAttachment(key, name, processing = true) }
            viewModelScope.launch {
                val result = runCatching { c.attachments.process(uri, limits) }
                pending.update { list ->
                    list.map { p ->
                        if (p.key != key) p else result.fold(
                            { p.copy(name = it.displayName, processing = false, data = it) },
                            { e -> if (e is CancellationException) throw e; p.copy(processing = false, error = e.message ?: "Failed") },
                        )
                    }
                }
            }
        }
        if (uris.size > MAX_ATTACHMENTS) notice.value = ChatNotice.Info("At most $MAX_ATTACHMENTS attachments per message.")
    }

    /** Re-attach a file already stored in this conversation (follow-up questions, comparisons). */
    fun reuse(a: ProcessedAttachment) {
        if (pending.value.any { it.data?.id == a.id }) return
        pending.update { it + PendingAttachment(UUID.randomUUID().toString(), a.displayName, false, a) }
    }

    fun removePending(key: String) {
        val p = pending.value.firstOrNull { it.key == key } ?: return
        pending.update { l -> l.filterNot { it.key == key } }
        // Only delete files that were never saved to a conversation.
        p.data?.let { d -> if (chatAttachments.value.none { it.id == d.id }) c.attachments.delete(d) }
    }

    fun startRecording() {
        if (recording.value != null) return
        val r = WavRecorder().also { recorder = it }
        recording.value = 0f to 0
        viewModelScope.launch {
            val pcm = runCatching { r.record { lvl, sec -> recording.value = lvl to sec } }
            recording.value = null
            recorder = null
            pcm.onSuccess { data ->
                if (data.size < 8000) notice.value = ChatNotice.Info("Recording too short.")
                else {
                    val a = c.attachments.fromRecording(data)
                    pending.update { it + PendingAttachment(UUID.randomUUID().toString(), a.displayName, false, a) }
                }
            }.onFailure { notice.value = ChatNotice.Error(it.message ?: "Recording failed") }
        }
    }

    fun stopRecording() { recorder?.stop() }

    // ---- model -----------------------------------------------------------------------------------

    fun loadModel(force: Boolean = false) {
        if (loading.value) return
        viewModelScope.launch {
            loading.value = true
            handleLoad(ModelLoader.ensureLoaded(c, force))
            loading.value = false
        }
    }

    private fun handleLoad(r: LoadResult): Boolean = when (r) {
        LoadResult.Ok -> true
        LoadResult.NoModel -> { notice.value = ChatNotice.NoModel; false }
        is LoadResult.LowRam -> { notice.value = ChatNotice.LowRam(r.haveGb, r.needGb); false }
        is LoadResult.WrongChip -> { notice.value = ChatNotice.WrongChip(r.required, r.have); false }
        is LoadResult.Failed -> { notice.value = ChatNotice.Error(r.message); false }
    }

    // ---- sending ---------------------------------------------------------------------------------

    fun send() {
        val text = input.value.trim()
        val atts = pending.value
        if (generating.value || loading.value) return
        if (atts.any { it.processing }) { notice.value = ChatNotice.Info("Wait until attachments finish processing."); return }
        val ready = atts.mapNotNull { it.data }
        if (text.isEmpty() && ready.isEmpty()) return
        input.value = ""
        pending.value = emptyList()
        runTurn(text, ready, editFrom = null)
    }

    /** Edit a previous user message: deletes it and everything after, then resends. */
    fun editAndResend(m: ChatMessage, newText: String) {
        if (generating.value) return
        viewModelScope.launch {
            val atts = c.chats.attachments(m.attachmentIds)
            runTurn(newText.trim(), atts, editFrom = m.createdAt)
        }
    }

    /** Regenerates the reply to the last user message. */
    fun regenerate() {
        if (generating.value) return
        val lastUser = messages.value.lastOrNull { it.fromUser } ?: return
        viewModelScope.launch {
            val atts = c.chats.attachments(lastUser.attachmentIds)
            runTurn(lastUser.text, atts, editFrom = lastUser.createdAt)
        }
    }

    /**
     * Stop button. While tokens are streaming, only the native generation is cancelled: the runtime
     * then ends the stream with a CancellationException, which runTurn handles so the partial
     * answer is still saved. Cancelling the coroutine itself would skip that save.
     */
    fun stop() {
        if (c.engine.isGenerating) c.engine.cancel() else genJob?.cancel()
    }

    private fun runTurn(text: String, atts: List<ProcessedAttachment>, editFrom: Long?) {
        genJob = viewModelScope.launch {
            generating.value = true
            var webJob: Deferred<List<WebResult>>? = null
            try {
                val s = c.settings.current()
                // Thermal management: refuse to start a heavy job on an overheating phone.
                val thermal = getApplication<Application>().getSystemService(PowerManager::class.java).currentThermalStatus
                if (thermal >= PowerManager.THERMAL_STATUS_CRITICAL) {
                    notice.value = ChatNotice.Error("Your phone is too hot (${DeviceInfo.thermalLabel(thermal)}). Let it cool down before running the model.")
                    restore(text, atts); return@launch
                }
                if (thermal >= PowerManager.THERMAL_STATUS_SEVERE) {
                    notice.value = ChatNotice.Info("Phone is hot: generation may be slow and is throttled by the system.")
                }

                // The web step runs while the model loads; neither waits for the other.
                webJob = async { fetchWeb(text, s) }
                loading.value = c.engine.ready == null
                val ok = handleLoad(ModelLoader.ensureLoaded(c))
                loading.value = false
                if (!ok) { restore(text, atts); return@launch }
                val ready = c.engine.ready!!

                val needImage = atts.any { it.imagePaths.isNotEmpty() }
                val needAudio = atts.any { it.audioPath != null }
                if (needImage && Modality.IMAGE !in ready.model.modalities) {
                    notice.value = ChatNotice.Error("The loaded model cannot read images or PDF pages. Choose a multimodal model."); restore(text, atts); return@launch
                }
                if (needAudio && Modality.AUDIO !in ready.model.modalities) {
                    notice.value = ChatNotice.Error("The loaded model does not accept audio."); restore(text, atts); return@launch
                }
                val images = atts.sumOf { it.imagePaths.size }
                if (images > com.moni.pocketmed.inference.LlmEngine.MAX_IMAGES) {
                    notice.value = ChatNotice.Error("Too many images/pages ($images). The limit is ${com.moni.pocketmed.inference.LlmEngine.MAX_IMAGES} per message."); restore(text, atts); return@launch
                }

                emergency.value = EmergencyDetector.detect(text)

                // Conversation + user message
                var cid = conversationId.value
                if (cid == null) {
                    val t = (text.ifBlank { atts.firstOrNull()?.displayName ?: "New chat" }).lineSequence().first().take(48)
                    cid = c.chats.createConversation(t, ready.model.id)
                    conversationId.value = cid
                    title.value = t
                }
                if (editFrom != null) {
                    c.chats.truncateFrom(cid, editFrom)
                    c.engine.invalidateConversation()
                }
                atts.forEach { c.chats.saveAttachment(cid, it) }
                val userMsg = ChatMessage(UUID.randomUUID().toString(), cid, true, text, atts.map { it.id },
                    System.currentTimeMillis(), "done", null)
                c.chats.saveMessage(userMsg)

                // Build this turn's input.
                val docBudgetChars = (ready.maxTokens * 0.45 * 3.2).toInt()
                val hasDocs = atts.any { it.textPath != null }
                val webBudget = if (s.shortAnswers) minOf(docBudgetChars, WEB_FAST_CHARS) else docBudgetChars
                val (webBlock, webSources) = WebContext.prompt(webJob.await(), if (hasDocs) webBudget / 2 else webBudget)
                val parts = buildParts(text, atts, if (webBlock.isNotEmpty() && hasDocs) docBudgetChars / 2 else docBudgetChars, webBlock)
                val turnTokens = parts.sumOf { p ->
                    when (p) {
                        is TurnPart.Text -> ContextWindow.estimateTokens(p.text)
                        is TurnPart.ImageFile -> ContextWindow.TOKENS_PER_IMAGE
                        is TurnPart.AudioBytes -> (p.wav.size / 32000) * ContextWindow.TOKENS_PER_AUDIO_SECOND
                    }
                }

                // (Re)build the runtime conversation from saved history when needed.
                if (c.engine.needsRebuild(cid)) {
                    val prior = c.chats.messageList(cid).filter { it.id != userMsg.id && it.status != "error" }
                    val history = prior.map { m -> historyTurn(m) }
                    val system = SystemPrompt.build(ready.model.meta.medical, preferBengali(), s.shortAnswers)
                    val budget = ready.maxTokens - turnTokens - ContextWindow.outputCap(maxOf(s.maxOutputTokens, ready.model.spec?.minOutputTokens ?: 0), ready.maxTokens) - ContextWindow.estimateTokens(system)
                    val (kept, dropped) = ContextWindow.fit(history, budget.coerceAtLeast(0))
                    if (dropped > 0) notice.value = ChatNotice.Info("Older messages ($dropped) no longer fit in the context window and were left out.")
                    c.engine.startConversation(cid, system, kept, s)
                }

                // Stream the reply.
                streamingText.value = ""
                val sb = StringBuilder()
                var status = "done"
                try {
                    // Redraw at most ~16 times a second: re-rendering Markdown on every token slows the phone.
                    var lastUi = 0L
                    c.engine.generate(parts, skipThinking = s.shortAnswers).collect { delta ->
                        sb.append(delta)
                        val now = System.nanoTime()
                        if (now - lastUi > UI_FRAME_NS || streamingText.value.isNullOrEmpty()) {
                            streamingText.value = sb.toString(); lastUi = now
                        }
                    }
                    streamingText.value = sb.toString()
                } catch (e: CancellationException) {
                    status = "cancelled"
                } catch (e: Throwable) {
                    status = "error"
                    c.engine.invalidateConversation()
                    notice.value = ChatNotice.Error("Inference failed: ${e.message ?: e.javaClass.simpleName}")
                }
                val st = c.engine.lastStats.value
                val stats = st?.let {
                    json.encodeToString(StatsDto.serializer(), StatsDto(it.backend, it.timeToFirstTokenMs, it.totalMs,
                        it.decodeTokens, it.decodeTokensPerSec, it.prefillTokensPerSec, it.contextTokensUsed, it.contextTokensMax,
                        ready.model.meta.displayName))
                }
                val app = getApplication<Application>()
                val finalText = sb.toString().ifEmpty {
                    when {
                        status == "cancelled" -> "_(stopped)_"
                        c.engine.lastReplyWasOnlyReasoning -> "_(" + app.getString(R.string.reply_only_reasoning) + ")_"
                        else -> "_(no response)_"
                    }
                } + (if (status != "error") WebContext.sourcesMarkdown(webSources, app.getString(R.string.web_sources)) else "")
                withContext(NonCancellable) {
                    c.chats.saveMessage(ChatMessage(UUID.randomUUID().toString(), cid, false, finalText, emptyList(),
                        System.currentTimeMillis(), status, stats))
                }
            } finally {
                webJob?.cancel() // early exits (no model, wrong attachment type) must not leave it running
                webStatus.value = null
                streamingText.value = null
                generating.value = false
                loading.value = false
            }
        }
    }

    private fun restore(text: String, atts: List<ProcessedAttachment>) {
        if (input.value.isEmpty()) input.value = text
        if (pending.value.isEmpty()) pending.value = atts.map { PendingAttachment(UUID.randomUUID().toString(), it.displayName, false, it) }
    }

    /**
     * Web step of a turn: reads links in the message and, when the web switch is on, searches the
     * enabled sources. Runs only when web access is on in Settings. Failures become a notice; the
     * model then answers without them.
     */
    private suspend fun fetchWeb(text: String, s: AppSettings): List<WebResult> {
        if (!s.webEnabled) return emptyList()
        val app = getApplication<Application>()
        val urls = PageReader.findUrls(text).take(3)
        val sources = buildSet {
            if (s.webWikipedia) add(WebSource.WIKIPEDIA)
            if (s.webPubmed) add(WebSource.PUBMED)
            if (s.webGeneral) add(WebSource.WEB)
        }
        val query = urls.fold(text) { t, u -> t.replace(u, " ") }.replace(Regex("\\s+"), " ").trim().take(200)
        val doSearch = webNext.value && query.isNotBlank() && sources.isNotEmpty()
        if (urls.isEmpty() && !doSearch) return emptyList()

        streamingText.value = ""
        webStatus.value = app.getString(if (doSearch) R.string.web_searching else R.string.web_reading)
        val errors = mutableListOf<String>()
        // Links and searches all run at the same time.
        val results = coroutineScope {
            val pages = urls.map { u ->
                async {
                    runCatching { c.pageReader.read(u) }.fold(
                        { listOf(WebResult(WebSource.WEB, it.title, it.url, "", it.text)) },
                        { e -> if (e is CancellationException) throw e; synchronized(errors) { errors += "$u: ${e.message ?: e.javaClass.simpleName}" }; emptyList() },
                    )
                }
            }
            val search = if (!doSearch) null else async {
                val bengali = text.any { it in '\u0980'..'\u09FF' }
                val out = c.web.search(query, sources, bengali)
                synchronized(errors) {
                    errors += out.errors
                    if (out.results.isEmpty() && out.errors.isEmpty()) errors += app.getString(R.string.web_no_results)
                }
                out.results
            }
            (pages + listOfNotNull(search)).awaitAll().flatten()
        }
        webStatus.value = null
        if (errors.isNotEmpty()) notice.value = ChatNotice.Info(app.getString(R.string.web_errors, errors.joinToString("\n")))
        return results
    }

    private fun buildParts(text: String, atts: List<ProcessedAttachment>, docBudgetChars: Int, webBlock: String = ""): List<TurnPart> {
        val parts = mutableListOf<TurnPart>()
        val docs = atts.filter { it.textPath != null }
        val perDoc = if (docs.isEmpty()) 0 else docBudgetChars / docs.size
        val sb = StringBuilder(webBlock)
        atts.forEach { a ->
            when {
                a.textPath != null -> {
                    val full = c.attachments.readText(a) ?: ""
                    val cut = full.length > perDoc
                    sb.append(SystemPrompt.wrapDocument(a.displayName, a.kind.name.lowercase(), if (cut) full.take(perDoc) else full, cut || a.textTruncated)).append("\n\n")
                }
                a.imagePaths.isNotEmpty() -> {
                    val label = if (a.kind == AttachmentKind.PDF) "PDF \"${a.displayName}\" (${a.imagePaths.size} of ${a.pageCount} pages, in order)"
                        else "image \"${a.displayName}\""
                    sb.append("<attachment>").append(label).append("</attachment>\n")
                    a.imagePaths.forEach { parts += TurnPart.ImageFile(it) }
                }
                a.audioPath != null -> {
                    sb.append("<attachment>audio \"${a.displayName}\", ${a.audioSeconds} s</attachment>\n")
                    parts += TurnPart.AudioBytes(File(a.audioPath).readBytes())
                }
            }
        }
        val question = text.ifBlank {
            if (atts.any { it.audioPath != null } && atts.size == 1) "Transcribe this audio, then summarise it."
            else "Please analyse the attached file(s)."
        }
        sb.append(question)
        parts += TurnPart.Text(sb.toString())
        return parts
    }

    private suspend fun historyTurn(m: ChatMessage): HistoryTurn {
        if (!m.fromUser) return HistoryTurn(false, m.text)
        val atts = c.chats.attachments(m.attachmentIds)
        val docs = atts.filter { it.textPath != null }.joinToString("\n") { a ->
            val t = c.attachments.readText(a) ?: ""
            SystemPrompt.wrapDocument(a.displayName, a.kind.name.lowercase(), t.take(6000), t.length > 6000)
        }
        return HistoryTurn(
            true, listOf(docs, m.text).filter { it.isNotBlank() }.joinToString("\n\n"),
            imageCount = atts.sumOf { it.imagePaths.size }, audioSeconds = atts.sumOf { it.audioSeconds },
        )
    }

    private fun preferBengali(): Boolean {
        val loc = androidx.appcompat.app.AppCompatDelegate.getApplicationLocales()
        val tag = if (!loc.isEmpty) loc[0]?.language else Locale.getDefault().language
        return tag == "bn"
    }

    fun statsOf(m: ChatMessage): StatsDto? = m.statsJson?.let { runCatching { json.decodeFromString(StatsDto.serializer(), it) }.getOrNull() }

    // ---- text-to-speech (system engine; offline when the voice is installed on the phone) ----------

    fun speak(m: ChatMessage) {
        if (speakingId.value == m.id) { tts?.stop(); speakingId.value = null; return }
        val plain = m.text.replace(Regex("[*#`|>_]"), " ").replace(Regex("\\s+"), " ")
        val bengali = plain.any { it in 'ঀ'..'৿' }
        val doSpeak: (TextToSpeech) -> Unit = { t ->
            t.language = if (bengali) Locale.forLanguageTag("bn-BD") else Locale.US
            t.setSpeechRate(settings.value?.speechRate ?: 1f)
            t.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) { speakingId.value = null }
                @Deprecated("Deprecated in Java") override fun onError(id: String?) { speakingId.value = null }
            })
            plain.chunked(3500).forEachIndexed { i, chunk ->
                t.speak(chunk, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, m.id + i)
            }
            speakingId.value = m.id
        }
        val existing = tts
        if (existing != null) doSpeak(existing) else {
            var created: TextToSpeech? = null
            created = TextToSpeech(getApplication()) { status ->
                if (status == TextToSpeech.SUCCESS) created?.let(doSpeak)
                else notice.value = ChatNotice.Error("No text-to-speech engine is available on this phone.")
            }
            tts = created
        }
    }

    override fun onCleared() {
        tts?.shutdown()
    }

    companion object {
        const val MAX_ATTACHMENTS = 10
        private const val UI_FRAME_NS = 60_000_000L
        /** Web text given to the model with short answers on: less to read means a faster first word. */
        const val WEB_FAST_CHARS = 4000
    }
}
