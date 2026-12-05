import com.google.ai.edge.litertlm.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.awt.Color
import java.awt.Font
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

// Mirrors the calls made by PocketMed's LlmEngine, against the JVM build of the same runtime.
@OptIn(ExperimentalApi::class)
fun main(args: Array<String>) = runBlocking {
    val modelPath = args[0]
    // --text-only: like the app does for text-only models (e.g. MedGemma 1.5 4B), no vision/audio
    // backends and the file's 2048-token context. Enabling them on such a file fails at createConversation.
    val textOnly = "--text-only" in args
    ExperimentalFlags.enableBenchmark = true
    val cfg = EngineConfig(
        modelPath = modelPath,
        backend = Backend.CPU(threadCount = 8),
        visionBackend = if (textOnly) null else Backend.CPU(threadCount = 8),
        audioBackend = if (textOnly) null else Backend.CPU(threadCount = 8),
        maxNumTokens = if (textOnly) 2048 else 4096,
        maxNumImages = if (textOnly) null else 8,
        cacheDir = File(System.getProperty("java.io.tmpdir"), "litertlm-cache").path,
    )
    File(cfg.cacheDir!!).mkdirs()
    val t0 = System.currentTimeMillis()
    val engine = Engine(cfg); engine.initialize()
    println("INIT_MS=${System.currentTimeMillis() - t0}")

    fun conv(history: List<Message>) = engine.createConversation(ConversationConfig(
        systemInstruction = Contents.of("You are PocketMed AI. Be concise. Never invent values."),
        initialMessages = history,
        samplerConfig = SamplerConfig(topK = 40, topP = 0.95, temperature = 0.7),
        maxOutputToken = 200,
    ))

    // 1) Streaming text, multi-turn primed with initialMessages (how the app rebuilds history).
    val c1 = conv(listOf(Message.user("My name is Rahim."), Message.model("Nice to meet you, Rahim.")))
    val chunks = mutableListOf<String>()
    c1.sendMessageAsync(Contents.of(Content.Text("What is my name? Then explain HbA1c in one sentence."))).collect { m ->
        val d = m.contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }
        chunks += d
    }
    println("CHUNKS=${chunks.size} FIRST3=${chunks.take(3)}")
    println("JOINED=" + chunks.joinToString(""))
    val b = c1.getBenchmarkInfo()
    println("BENCH ttft=${b.timeToFirstTokenInSecond} decodeTps=${b.lastDecodeTokensPerSecond} decodeTok=${b.lastDecodeTokenCount} prefillTps=${b.lastPrefillTokensPerSecond}")
    println("TOKENS_USED=${c1.getTokenCount()}")

    // 1b) Medical questions in English and Bengali.
    for (q in listOf(
        "My fasting blood sugar is 7.4 mmol/L. What does that usually mean and what should I do?",
        "আমার তিন দিন ধরে জ্বর আর গলা ব্যথা। কী করব?",
    )) {
        val cm = conv(emptyList()); val out = StringBuilder()
        cm.sendMessageAsync(Contents.of(Content.Text(q))).collect { m ->
            out.append(m.contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text })
        }
        println("Q=$q\nA=$out\n"); cm.close()
    }

    // 2) Image input via Content.ImageFile (how attachments are sent).
    if (!textOnly) {
    val img = BufferedImage(640, 240, BufferedImage.TYPE_INT_RGB)
    img.createGraphics().apply {
        color = Color.WHITE; fillRect(0, 0, 640, 240); color = Color.BLACK
        font = Font("SansSerif", Font.BOLD, 36)
        drawString("Haemoglobin: 10.2 g/dL", 30, 90); drawString("Ref range: 13.0 - 17.0", 30, 160)
    }
    val imgFile = File(System.getProperty("java.io.tmpdir"), "pocketmed-lab.jpg"); ImageIO.write(img, "jpg", imgFile)
    val c2 = conv(emptyList())
    val sb = StringBuilder()
    c2.sendMessageAsync(Contents.of(Content.ImageFile(imgFile.absolutePath),
        Content.Text("Read the value and the reference range from this lab report image."))).collect { m ->
        sb.append(m.contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text })
    }
    println("IMAGE_ANSWER=$sb")
    c2.close()
    }

    // 3) Cancellation mid-stream with cancelProcess().
    val c3 = conv(emptyList())
    var n = 0
    val res = runCatching {
        c3.sendMessageAsync(Contents.of(Content.Text("Write a long essay about the history of medicine."))).collect {
            n++; if (n == 5) c3.cancelProcess()
        }
    }
    println("CANCEL chunks=$n outcome=${res.exceptionOrNull()?.javaClass?.simpleName ?: "completed"}")
    c1.close(); c3.close(); engine.close()
    println("DONE")
}
