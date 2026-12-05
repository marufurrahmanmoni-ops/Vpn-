package com.moni.pocketmed.inference

/**
 * Flags messages that may describe an emergency so the UI can show emergency guidance immediately,
 * independent of (and before) any model output. Deliberately over-inclusive.
 */
object EmergencyDetector {

    enum class Kind { MEDICAL, SELF_HARM }

    private val selfHarm = listOf(
        "suicide", "kill myself", "end my life", "want to die", "self harm", "self-harm", "hurt myself",
        "overdose on purpose",
        "আত্মহত্যা", "নিজেকে মেরে", "মরে যেতে চাই", "বাঁচতে চাই না", "নিজের ক্ষতি",
    )

    private val medical = listOf(
        "chest pain", "crushing chest", "can't breathe", "cannot breathe", "not breathing", "difficulty breathing",
        "shortness of breath", "choking", "unconscious", "unresponsive", "passed out", "fainted",
        "seizure", "convulsion", "stroke", "face drooping", "slurred speech", "one side weak",
        "severe bleeding", "bleeding heavily", "won't stop bleeding", "vomiting blood", "coughing up blood",
        "anaphylaxis", "throat swelling", "swollen tongue", "overdose", "poisoning", "swallowed poison",
        "severe burn", "head injury", "blue lips", "worst headache", "snake bite", "snakebite",
        "heart attack", "suicidal", "high fever and stiff neck", "baby not breathing",
        "বুকে ব্যথা", "শ্বাস নিতে পারছি না", "শ্বাসকষ্ট", "অজ্ঞান", "খিঁচুনি", "স্ট্রোক", "প্রচুর রক্তপাত",
        "রক্ত বমি", "বিষ খেয়েছে", "বিষ খেয়েছি", "সাপে কামড়", "হার্ট অ্যাটাক", "মুখ বেঁকে", "কথা জড়িয়ে",
    )

    fun detect(text: String): Kind? {
        val t = text.lowercase()
        if (selfHarm.any { it in t }) return Kind.SELF_HARM
        if (medical.any { it in t }) return Kind.MEDICAL
        return null
    }
}
