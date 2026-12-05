package com.moni.pocketmed.model

enum class Modality { TEXT, IMAGE, AUDIO }

/**
 * A model the app knows how to fetch. Every entry was checked against the Hugging Face Hub
 * (repository, file name and byte size) in December 2026. Files are never bundled in the APK.
 */
data class ModelSpec(
    val id: String,
    val displayName: String,
    val repo: String,
    val fileName: String,
    val sizeBytes: Long,
    val gated: Boolean,
    val medical: Boolean,
    val modalities: Set<Modality>,
    val baseModel: String,
    val format: String,
    /** Physical RAM (GB, as reported by the kernel) below which loading is refused without override. */
    val minRamGb: Double,
    val recommendedRamGb: Double,
    /** The same thresholds as marketed phone RAM, for display. */
    val minPhoneGb: Int,
    val recommendedPhoneGb: Int,
    /** Non-null for NPU-specific builds: the SoC the file was compiled for. */
    val requiredSoc: String? = null,
    val experimental: Boolean = false,
    val notes: String = "",
    /** Git commit to download from. A commit id makes the file immutable even if the repo changes. */
    val revision: String = "main",
    /** SHA-256 the file must have. When set it overrides the hash the Hub reports. */
    val pinnedSha256: String? = null,
    /** For third-party mirrors: the official repository the file was copied from. */
    val mirrorOf: String? = null,
    /** Licence the user must accept in the app before the download starts. */
    val termsUrl: String? = null,
    /** Context length the file was converted with; null when it is larger than any setting the app uses. */
    val maxContextTokens: Int? = null,
    /** Replies start inside the reasoning section with no opening tag (only `</think>` appears). */
    val reasoningWithoutOpenTag: Boolean = false,
    /** Reasoning models need room to think before answering: the reply limit never goes below this. */
    val minOutputTokens: Int = 0,
    /** Problems seen when the model was tested; shown in red on its card. */
    val warning: String? = null,
    /**
     * Token ids that open the model's hidden reasoning section. With short answers on, the runtime is
     * told never to produce them, so the model answers straight away instead of thinking first.
     */
    val thinkingStartTokenIds: List<Int> = emptyList(),
) {
    val url: String get() = "https://huggingface.co/$repo/resolve/$revision/$fileName"
    val pageUrl: String get() = "https://huggingface.co/$repo"
}

object ModelCatalog {

    val MEDGEMMA_2_E4B = ModelSpec(
        id = "medgemma-2-e4b-it",
        displayName = "MedGemma 2 E4B (instruction-tuned)",
        repo = "litert-community/medgemma-2-e4b-it-litert-lm",
        fileName = "medgemma-2-e4b-it.litertlm",
        sizeBytes = 4_692_606_976,
        gated = true,
        medical = true,
        modalities = setOf(Modality.TEXT, Modality.IMAGE, Modality.AUDIO),
        baseModel = "google/medgemma-2-E4B-it",
        format = "LiteRT-LM (.litertlm), quantized by Google for on-device use",
        minRamGb = 7.0,
        recommendedRamGb = 11.0,
        minPhoneGb = 8,
        recommendedPhoneGb = 12,
        termsUrl = HAI_DEF_TERMS,
        notes = "Primary model. Gated: accept the Health AI Developer Foundations terms on Hugging Face, " +
            "then add a read token in the Model Manager.",
    )

    val MEDGEMMA_2_E4B_TENSOR_G6 = ModelSpec(
        id = "medgemma-2-e4b-it-tensor-g6",
        displayName = "MedGemma 2 E4B — Google Tensor G6 NPU build",
        repo = "litert-community/medgemma-2-e4b-it-litert-lm",
        fileName = "medgemma-2-e4b-it_Google_Tensor_G6.litertlm",
        sizeBytes = 6_095_038_704,
        gated = true,
        medical = true,
        modalities = setOf(Modality.TEXT, Modality.IMAGE, Modality.AUDIO),
        baseModel = "google/medgemma-2-E4B-it",
        format = "LiteRT-LM, ahead-of-time compiled for the Tensor G6 NPU",
        minRamGb = 10.5,
        recommendedRamGb = 11.0,
        minPhoneGb = 12,
        recommendedPhoneGb = 12,
        requiredSoc = "Tensor G6",
        termsUrl = HAI_DEF_TERMS,
        experimental = true,
        notes = "Only for Pixel phones with Tensor G6. If NPU initialisation fails, use the standard build.",
    )

    /**
     * Free, no-login MedGemma. A third-party, ungated mirror of the official
     * litert-community/MedGemma-1.5-4B-IT file (same name, same 2,583,871,056-byte size).
     * Pinned to one commit and to the file's SHA-256, so the mirror owner cannot swap the file later.
     * Redistribution is allowed by the HAI-DEF terms, which the user accepts in the app first.
     */
    val MEDGEMMA_15_4B_FREE = ModelSpec(
        id = "medgemma-1.5-4b-it-free",
        displayName = "MedGemma 1.5 4B — free, no login",
        repo = "rajpraz/medgemma-1.5-4b-it-litert",
        fileName = "medgemma-1.5-4b-it_q4_block32_ekv2048.litertlm",
        sizeBytes = 2_583_871_056,
        gated = false,
        medical = true,
        modalities = setOf(Modality.TEXT),
        baseModel = "google/medgemma-1.5-4b-it",
        format = "LiteRT-LM (.litertlm), 4-bit, text only",
        minRamGb = 5.5,
        recommendedRamGb = 7.0,
        minPhoneGb = 6,
        recommendedPhoneGb = 8,
        revision = "2535656aee48059ddc947c8a81a09866fce01f0d",
        pinnedSha256 = "6778edd3137104d8b47f65b24dbc21c8eecb0329c987a3d64bd2fba201e6bf51",
        mirrorOf = "litert-community/MedGemma-1.5-4B-IT",
        termsUrl = HAI_DEF_TERMS,
        maxContextTokens = 2048, // "ekv2048"; the runtime reports the same static limit
        // <unused94> = id 100 in the Gemma 3 / MedGemma tokenizer (tokenizer_config.json, added_tokens_decoder).
        thinkingStartTokenIds = listOf(100),
        notes = "Free download, no Hugging Face account or token. Older than MedGemma 2 and text only " +
            "(no images or audio). Community mirror of the official Google LiteRT file, pinned to a fixed " +
            "version and checked with SHA-256 after download.",
    )

    val GEMMA_4_E2B = ModelSpec(
        id = "gemma-4-e2b-it",
        displayName = "Gemma 4 E2B (general, not medical)",
        repo = "litert-community/gemma-4-E2B-it-litert-lm",
        fileName = "gemma-4-E2B-it.litertlm",
        sizeBytes = 2_588_147_712,
        gated = false,
        medical = false,
        modalities = setOf(Modality.TEXT, Modality.IMAGE, Modality.AUDIO),
        baseModel = "google/gemma-4-E2B-it",
        format = "LiteRT-LM (.litertlm)",
        minRamGb = 5.5,
        recommendedRamGb = 7.0,
        minPhoneGb = 6,
        recommendedPhoneGb = 8,
        notes = "Smaller general-purpose model for low-memory phones. It is NOT medically tuned; " +
            "answers are less reliable for medical questions.",
    )

    /**
     * Best free on-device models for answering from web search results (tested with real Wikipedia,
     * PubMed and DuckDuckGo results: both answered correctly and cited the sources as [1], [2] …).
     * Apache 2.0, ungated, published by litert-community; pinned to a commit and SHA-256.
     */
    val QWEN_3_5_4B = ModelSpec(
        id = "qwen3.5-4b",
        displayName = "Qwen3.5 4B — best for web search (general)",
        repo = "litert-community/Qwen3.5-4B",
        fileName = "Qwen3.5-4B_mixed_int4_gpu_composite_v0200.litertlm",
        sizeBytes = 2_698_231_808,
        gated = false,
        medical = false,
        modalities = setOf(Modality.TEXT),
        baseModel = "Qwen/Qwen3.5-4B",
        format = "LiteRT-LM (.litertlm), mixed 4-bit, made for LiteRT-LM 0.20, text only",
        minRamGb = 5.5,
        recommendedRamGb = 7.0,
        minPhoneGb = 6,
        recommendedPhoneGb = 8,
        revision = "fbb2224ddec0ae5e4c834547c2e2fc326736477a",
        pinnedSha256 = "50bdbc9196d24b427e8b36175bec357dcb5200986f331f5ecd77ded009c187ef",
        maxContextTokens = 4096,
        notes = "Free, no login, Apache 2.0. Strong at reading web results and citing them. Not medically " +
            "tuned: turn on web search so it answers from Wikipedia and PubMed.",
    )

    val GEMMA_4_E4B = ModelSpec(
        id = "gemma-4-e4b-it",
        displayName = "Gemma 4 E4B — web search, images, audio (general)",
        repo = "litert-community/gemma-4-E4B-it-litert-lm",
        fileName = "gemma-4-E4B-it.litertlm",
        sizeBytes = 3_659_530_240,
        gated = false,
        medical = false,
        modalities = setOf(Modality.TEXT, Modality.IMAGE, Modality.AUDIO),
        baseModel = "google/gemma-4-E4B-it",
        format = "LiteRT-LM (.litertlm)",
        minRamGb = 7.0,
        recommendedRamGb = 10.5,
        minPhoneGb = 8,
        recommendedPhoneGb = 12,
        revision = "f254b5ba6e36f7d89cc7892e268e9877bc20f0a0",
        pinnedSha256 = "0b2a8980ce155fd97673d8e820b4d29d9c7d99b8fa6806f425d969b145bd52e0",
        notes = "Free, no login, Apache 2.0. Reads web results and cites them, and also reads images and " +
            "audio. Not medically tuned: turn on web search so it answers from Wikipedia and PubMed.",
    )

    /**
     * DeepSeek. The newest DeepSeek release (V4.1-Flash, 763B parameters) cannot run on a phone; the newest
     * official DeepSeek models small enough are the R1 distills, converted to LiteRT-LM by litert-community.
     * MIT licence, ungated. Pinned to a commit because litert-community has replaced these files before.
     * They reason inside <think>…</think> before answering; ThoughtFilter hides that.
     */
    val DEEPSEEK_R1_1_5B = ModelSpec(
        id = "deepseek-r1-distill-qwen-1.5b",
        displayName = "DeepSeek R1 Distill 1.5B (general, not medical)",
        repo = "litert-community/DeepSeek-R1-Distill-Qwen-1.5B",
        fileName = "DeepSeek-R1-Distill-Qwen-1.5B_multi-prefill-seq_q8_ekv4096.litertlm",
        sizeBytes = 1_833_451_520,
        gated = false,
        medical = false,
        modalities = setOf(Modality.TEXT),
        baseModel = "deepseek-ai/DeepSeek-R1-Distill-Qwen-1.5B",
        format = "LiteRT-LM (.litertlm), 8-bit, text only",
        minRamGb = 3.5,
        recommendedRamGb = 5.5,
        minPhoneGb = 4,
        recommendedPhoneGb = 6,
        revision = "1e4af2ff557cbb7b7ff12ff4b0a7a1fac1f126a5",
        pinnedSha256 = "69b35f01759eed765641ab4af589bbe98131fd2825662a086d9037409b8c1295",
        maxContextTokens = 4096,
        minOutputTokens = 2048, // measured: 1,000-1,400 tokens of reasoning before the answer
        reasoningWithoutOpenTag = true, // observed: reasoning, then "</think>", then the answer
        experimental = true,
        warning = "Tested before release: it stated wrong normal blood-pressure values and could not answer " +
            "in Bengali (the reply was repeated nonsense). Do not rely on it for health questions.",
        notes = "Free, no login, MIT licence. Small DeepSeek reasoning model for any phone. NOT medically " +
            "tuned and weak in Bengali; it thinks before answering, so replies take longer.",
    )

    val DEEPSEEK_R1_7B = ModelSpec(
        id = "deepseek-r1-distill-qwen-7b",
        displayName = "DeepSeek R1 Distill 7B (general, not medical)",
        repo = "litert-community/DeepSeek-R1-Distill-Qwen-7B",
        fileName = "DeepSeek-R1-Distill-Qwen-7B_q4_block32_ekv4096.litertlm",
        sizeBytes = 4_533_698_560,
        gated = false,
        medical = false,
        modalities = setOf(Modality.TEXT),
        baseModel = "deepseek-ai/DeepSeek-R1-Distill-Qwen-7B",
        format = "LiteRT-LM (.litertlm), 4-bit, text only",
        minRamGb = 10.5,
        recommendedRamGb = 11.0,
        minPhoneGb = 12,
        recommendedPhoneGb = 12,
        revision = "5729fc205e726768c1eb9c97308419bcbc85bd43",
        pinnedSha256 = "095880100e5af6261beab2f5d0ac8b79b48417714c862b0295e62f5da7a914ec",
        maxContextTokens = 4096,
        minOutputTokens = 2048, // measured: about 1,350 tokens per reply including reasoning
        warning = "Tested before release: good English structure, but it mis-staged a blood-pressure reading " +
            "and misunderstood a Bengali question, answering in English. Check medical facts with a clinician.",
        notes = "Free, no login, MIT licence. Stronger DeepSeek reasoning model, needs a 12 GB phone. " +
            "NOT medically tuned; best in English. It thinks before answering, so replies take longer.",
    )

    const val HAI_DEF_TERMS = "https://developers.google.com/health-ai-developer-foundations/terms"

    val all: List<ModelSpec> = listOf(
        MEDGEMMA_2_E4B, MEDGEMMA_15_4B_FREE, QWEN_3_5_4B, GEMMA_4_E4B, MEDGEMMA_2_E4B_TENSOR_G6, GEMMA_4_E2B,
        DEEPSEEK_R1_1_5B, DEEPSEEK_R1_7B,
    )

    fun byId(id: String): ModelSpec? = all.firstOrNull { it.id == id }

    /**
     * MedGemma 2 26B-A4B exists only as transformers weights (google/medgemma-2-26B-A4B-it).
     * There is no official LiteRT-LM build, so it cannot be downloaded for on-device use here.
     */
    const val MEDGEMMA_26B_NOTE = "MedGemma 2 26B-A4B (MoE) is published only as full-precision " +
        "transformers weights. No official LiteRT-LM build exists, so it cannot run on a phone with this " +
        "app. If you have a compatible .litertlm file, use Import."
}
