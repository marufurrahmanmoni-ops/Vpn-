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

    const val HAI_DEF_TERMS = "https://developers.google.com/health-ai-developer-foundations/terms"

    val all: List<ModelSpec> = listOf(MEDGEMMA_2_E4B, MEDGEMMA_15_4B_FREE, MEDGEMMA_2_E4B_TENSOR_G6, GEMMA_4_E2B)

    fun byId(id: String): ModelSpec? = all.firstOrNull { it.id == id }

    /**
     * MedGemma 2 26B-A4B exists only as transformers weights (google/medgemma-2-26B-A4B-it).
     * There is no official LiteRT-LM build, so it cannot be downloaded for on-device use here.
     */
    const val MEDGEMMA_26B_NOTE = "MedGemma 2 26B-A4B (MoE) is published only as full-precision " +
        "transformers weights. No official LiteRT-LM build exists, so it cannot run on a phone with this " +
        "app. If you have a compatible .litertlm file, use Import."
}
