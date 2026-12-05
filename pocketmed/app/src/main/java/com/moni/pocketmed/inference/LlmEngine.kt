package com.moni.pocketmed.inference

import android.content.Context
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.LogSeverity
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.SuppressTokensConfig
import com.moni.pocketmed.core.device.DeviceSnapshot
import com.moni.pocketmed.core.settings.AppSettings
import com.moni.pocketmed.core.settings.BackendPref
import com.moni.pocketmed.core.settings.PerformanceMode
import com.moni.pocketmed.model.InstalledModel
import com.moni.pocketmed.model.Modality
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

sealed interface EngineState {
    data object Unloaded : EngineState
    data class Loading(val modelName: String, val attempt: String) : EngineState
    data class Ready(
        val model: InstalledModel,
        val backend: String,
        val visionBackend: String?,
        val audioBackend: String?,
        val maxTokens: Int,
        val initMs: Long,
        val fallbackNote: String?,
    ) : EngineState
    data class Failed(val message: String) : EngineState
}

/** One piece of input for a turn. Mirrors LiteRT-LM Content but keeps the UI free of runtime types. */
sealed interface TurnPart {
    data class Text(val text: String) : TurnPart
    data class ImageFile(val path: String) : TurnPart
    data class AudioBytes(val wav: ByteArray) : TurnPart
}

data class GenerationStats(
    val backend: String,
    val timeToFirstTokenMs: Long,
    val totalMs: Long,
    val decodeTokens: Int?,
    val decodeTokensPerSec: Double?,
    val prefillTokensPerSec: Double?,
    val contextTokensUsed: Int?,
    val contextTokensMax: Int,
)

/**
 * Wrapper around the LiteRT-LM runtime. All native calls run on one dedicated thread.
 * Real on-device inference only: nothing here fabricates output.
 */
class LlmEngine(private val context: Context) {

    private val thread = Executors.newSingleThreadExecutor { r -> Thread(r, "litertlm").apply { priority = Thread.NORM_PRIORITY } }
    private val dispatcher = thread.asCoroutineDispatcher()
    private val lock = Mutex()

    private var engine: Engine? = null
    private var conversation: Conversation? = null
    private var conversationKey: String? = null
    @Volatile private var conversationStale = true

    private val _state = MutableStateFlow<EngineState>(EngineState.Unloaded)
    val state: StateFlow<EngineState> = _state

    private val _lastStats = MutableStateFlow<GenerationStats?>(null)
    val lastStats: StateFlow<GenerationStats?> = _lastStats

    @Volatile var isGenerating = false
        private set

    val ready: EngineState.Ready? get() = _state.value as? EngineState.Ready

    init {
        runCatching { Engine.setNativeMinLogSeverity(LogSeverity.ERROR) }
    }

    /**
     * Loads [model], trying backends in order and falling back (NPU → GPU → CPU) when one fails to
     * initialise. Throws nothing: the outcome is reported through [state].
     */
    @OptIn(ExperimentalApi::class)
    suspend fun load(model: InstalledModel, settings: AppSettings, device: DeviceSnapshot) = lock.withLock {
        withContext(dispatcher) {
            closeAllLocked()
            runCatching { ExperimentalFlags.enableBenchmark = true }
            // Never ask for more context than the file was converted with (e.g. 2048 for MedGemma 1.5 ekv2048).
            val maxTokens = minOf(
                ContextWindow.contextTokensFor(settings.performanceMode.name, device.totalRamGb, settings.contextTokens),
                model.spec?.maxContextTokens ?: Int.MAX_VALUE,
            )
            val threads = when (settings.performanceMode) {
                PerformanceMode.BATTERY_SAVER -> 2
                PerformanceMode.LOW_MEMORY -> minOf(4, device.cpuCores)
                PerformanceMode.BALANCED -> minOf(4, device.cpuCores)
                PerformanceMode.HIGH_PERFORMANCE -> minOf(6, device.cpuCores)
            }
            val candidates = backendOrder(model, settings.backend, device)
            val errors = mutableListOf<String>()
            val started = System.currentTimeMillis()
            for (choice in candidates) {
                _state.value = EngineState.Loading(model.meta.displayName, choice)
                val (main, vision, audio) = backendsFor(choice, model, threads)
                try {
                    val cfg = EngineConfig(
                        modelPath = model.file.absolutePath,
                        backend = main,
                        visionBackend = vision,
                        audioBackend = audio,
                        maxNumTokens = maxTokens,
                        maxNumImages = if (Modality.IMAGE in model.modalities) MAX_IMAGES else null,
                        cacheDir = context.cacheDir.absolutePath,
                    )
                    val e = Engine(cfg)
                    e.initialize()
                    engine = e
                    conversationStale = true
                    _state.value = EngineState.Ready(
                        model = model, backend = choice,
                        visionBackend = vision?.let { nameOf(it) }, audioBackend = audio?.let { nameOf(it) },
                        maxTokens = maxTokens, initMs = System.currentTimeMillis() - started,
                        fallbackNote = if (errors.isEmpty()) null else "Fell back to $choice: ${errors.joinToString("; ")}",
                    )
                    return@withContext
                } catch (t: Throwable) {
                    Log.w(TAG, "Backend $choice failed", t)
                    errors += "$choice unavailable (${t.message?.take(120) ?: t.javaClass.simpleName})"
                    if (t is OutOfMemoryError) break
                }
            }
            _state.value = EngineState.Failed(
                "Could not load the model. " + errors.joinToString("; ") +
                    ". Try the CPU backend, a lower performance mode, or close other apps."
            )
        }
    }

    private fun backendOrder(model: InstalledModel, pref: BackendPref, device: DeviceSnapshot): List<String> {
        val npuBuild = model.spec?.requiredSoc != null
        return when (pref) {
            BackendPref.CPU -> listOf(CPU)
            BackendPref.GPU -> listOf(GPU, CPU)
            BackendPref.NPU -> listOf(NPU, GPU, CPU)
            BackendPref.AUTO -> buildList {
                if (npuBuild) add(NPU)
                if (device.openClPresent || !npuBuild) add(GPU)
                add(CPU)
            }.distinct()
        }
    }

    private fun backendsFor(choice: String, model: InstalledModel, threads: Int): Triple<Backend, Backend?, Backend?> {
        val main: Backend = when (choice) {
            NPU -> Backend.NPU(nativeLibraryDir = context.applicationInfo.nativeLibraryDir)
            GPU -> Backend.GPU()
            else -> Backend.CPU(threadCount = threads)
        }
        val vision: Backend? = if (Modality.IMAGE in model.modalities) when (choice) {
            NPU -> Backend.NPU(nativeLibraryDir = context.applicationInfo.nativeLibraryDir)
            GPU -> Backend.GPU()
            else -> Backend.CPU(threadCount = threads)
        } else null
        val audio: Backend? = if (Modality.AUDIO in model.modalities) when (choice) {
            NPU -> Backend.NPU(nativeLibraryDir = context.applicationInfo.nativeLibraryDir)
            else -> Backend.CPU(threadCount = threads)
        } else null
        return Triple(main, vision, audio)
    }

    private fun nameOf(b: Backend) = when (b) {
        is Backend.GPU -> GPU
        is Backend.NPU -> NPU
        else -> CPU
    }

    /**
     * Runs one tiny throwaway turn so every layer of the model has been read from storage once.
     * Used after a background preload: the first real message then does not pay for reading the
     * model file. Errors are ignored; a failed warm-up only means the first answer is slower.
     */
    suspend fun warmUp() = lock.withLock {
        withContext(dispatcher) {
            val e = engine ?: return@withContext
            runCatching {
                e.createConversation(ConversationConfig(maxOutputToken = 1)).use { c ->
                    c.sendMessage(Contents.of(Content.Text("Hi")))
                }
            }.onFailure { Log.w(TAG, "Warm-up failed", it) }
        }
    }

    /** True when the next turn needs a fresh runtime conversation (new chat, edit, regenerate, cancel, overflow). */
    fun needsRebuild(key: String): Boolean = conversationStale || conversation == null || conversationKey != key

    fun invalidateConversation() { conversationStale = true }

    /** Creates a runtime conversation primed with the (already trimmed) [history]. */
    suspend fun startConversation(key: String, systemPrompt: String, history: List<HistoryTurn>, settings: AppSettings) =
        lock.withLock {
            withContext(dispatcher) {
                val e = engine ?: error("No model loaded")
                runCatching { conversation?.close() }
                conversation = null
                val initial = history.map { t ->
                    val txt = buildString {
                        if (t.imageCount > 0) append("[${t.imageCount} image(s) were attached to this message earlier]\n")
                        if (t.audioSeconds > 0) append("[an audio clip was attached to this message earlier]\n")
                        append(t.text)
                    }
                    if (t.fromUser) Message.user(txt) else Message.model(txt)
                }
                conversation = e.createConversation(
                    ConversationConfig(
                        systemInstruction = Contents.of(systemPrompt),
                        initialMessages = initial,
                        samplerConfig = SamplerConfig(
                            topK = settings.topK,
                            topP = settings.topP.toDouble(),
                            temperature = settings.temperature.toDouble(),
                        ),
                        maxOutputToken = ContextWindow.outputCap(
                            maxOf(settings.maxOutputTokens, ready?.model?.spec?.minOutputTokens ?: 0),
                            ready?.maxTokens ?: Int.MAX_VALUE,
                        ),
                    )
                )
                conversationKey = key
                conversationStale = false
            }
        }

    /**
     * Streams the model's reply as text deltas. Cancelling the collector, or calling [cancel],
     * stops native generation.
     */
    @OptIn(ExperimentalApi::class)
    fun generate(parts: List<TurnPart>, skipThinking: Boolean = false): Flow<String> = flow {
        val conv = conversation ?: error("Conversation not started")
        val ready = ready ?: error("No model loaded")
        val contents = Contents.of(parts.map { p ->
            when (p) {
                is TurnPart.Text -> Content.Text(p.text)
                is TurnPart.ImageFile -> Content.ImageFile(p.path)
                is TurnPart.AudioBytes -> Content.AudioBytes(p.wav)
            }
        })
        val start = System.nanoTime()
        var first = -1L
        isGenerating = true
        lastReplyWasOnlyReasoning = false
        val thoughts = ThoughtFilter(implicitOpen = ready.model.spec?.reasoningWithoutOpenTag == true)
        try {
            // Short answers: forbid the token that opens the reasoning section, so the answer starts at once.
            val suppress = ready.model.spec?.thinkingStartTokenIds?.takeIf { skipThinking && it.isNotEmpty() }
            val stream = if (suppress == null) conv.sendMessageAsync(contents)
                else conv.sendMessageAsync(contents, emptyMap(), null, null, SuppressTokensConfig(suppress))
            stream.collect { msg ->
                val raw = msg.contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }
                if (raw.isNotEmpty() && first < 0) first = System.nanoTime() // first token, even if it is reasoning
                val delta = thoughts.feed(raw)
                if (delta.isNotEmpty()) emit(delta)
            }
            thoughts.finish().takeIf { it.isNotEmpty() }?.let { emit(it) }
            lastReplyWasOnlyReasoning = thoughts.thoughtChars > 0 && thoughts.inThought
        } finally {
            isGenerating = false
            val bench = runCatching { conv.getBenchmarkInfo() }.getOrNull()
            val used = runCatching { conv.getTokenCount() }.getOrNull()
            _lastStats.value = GenerationStats(
                backend = ready.backend,
                timeToFirstTokenMs = if (first > 0) (first - start) / 1_000_000 else -1,
                totalMs = (System.nanoTime() - start) / 1_000_000,
                decodeTokens = bench?.lastDecodeTokenCount,
                decodeTokensPerSec = bench?.lastDecodeTokensPerSecond?.takeIf { it > 0 },
                prefillTokensPerSec = bench?.lastPrefillTokensPerSecond?.takeIf { it > 0 },
                contextTokensUsed = used,
                contextTokensMax = ready.maxTokens,
            )
            if (used != null && used > ready.maxTokens * 0.85) conversationStale = true
        }
    }.flowOn(dispatcher)

    /** True when the last reply ended inside the reasoning section (it ran out of output length). */
    @Volatile var lastReplyWasOnlyReasoning = false
        private set

    /** Stops generation. The runtime conversation is rebuilt from saved history before the next turn. */
    fun cancel() {
        runCatching { conversation?.cancelProcess() }
        conversationStale = true
    }

    suspend fun unload() = lock.withLock {
        withContext(dispatcher) {
            closeAllLocked()
            _state.value = EngineState.Unloaded
        }
    }

    private fun closeAllLocked() {
        runCatching { conversation?.close() }
        conversation = null
        runCatching { engine?.close() }
        engine = null
        conversationStale = true
    }

    companion object {
        const val CPU = "CPU"
        const val GPU = "GPU"
        const val NPU = "NPU"
        const val MAX_IMAGES = 8
        private const val TAG = "LlmEngine"
    }
}
