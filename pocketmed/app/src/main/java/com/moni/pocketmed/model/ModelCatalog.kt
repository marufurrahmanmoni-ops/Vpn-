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
) {
    val url: String get() = "https://huggingface.co/$repo/resolve/main/$fileName"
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
        experimental = true,
        notes = "Only for Pixel phones with Tensor G6. If NPU initialisation fails, use the standard build.",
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

    val all: List<ModelSpec> = listOf(MEDGEMMA_2_E4B, MEDGEMMA_2_E4B_TENSOR_G6, GEMMA_4_E2B)

    fun byId(id: String): ModelSpec? = all.firstOrNull { it.id == id }

    /**
     * MedGemma 2 26B-A4B exists only as transformers weights (google/medgemma-2-26B-A4B-it).
     * There is no official LiteRT-LM build, so it cannot be downloaded for on-device use here.
     */
    const val MEDGEMMA_26B_NOTE = "MedGemma 2 26B-A4B (MoE) is published only as full-precision " +
        "transformers weights. No official LiteRT-LM build exists, so it cannot run on a phone with this " +
        "app. If you have a compatible .litertlm file, use Import."
}
