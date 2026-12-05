package com.moni.pocketmed.core.settings

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.moni.pocketmed.core.security.CryptoBox
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "settings")

enum class ThemeMode { SYSTEM, LIGHT, DARK, AMOLED }
enum class BackendPref { AUTO, GPU, CPU, NPU }
enum class PerformanceMode { LOW_MEMORY, BALANCED, HIGH_PERFORMANCE, BATTERY_SAVER }

data class AppSettings(
    val onboardingDone: Boolean = false,
    val disclaimerAccepted: Boolean = false,
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val fontScale: Float = 1f,
    val backend: BackendPref = BackendPref.AUTO,
    val performanceMode: PerformanceMode = PerformanceMode.BALANCED,
    /** 0 = derive from performance mode + RAM. */
    val contextTokens: Int = 0,
    val temperature: Float = 0.7f,
    val topK: Int = 40,
    val topP: Float = 0.95f,
    val maxOutputTokens: Int = 1024,
    val activeModelId: String? = null,
    val appLock: Boolean = false,
    val maxAttachmentMb: Int = 50,
    val pdfMaxPages: Int = 6,
    val wifiOnlyDownloads: Boolean = true,
    val speechRate: Float = 1f,
    /** Web search and reading links. Off by default: the app is offline unless the user turns this on. */
    val webEnabled: Boolean = false,
    val webWikipedia: Boolean = true,
    val webPubmed: Boolean = true,
    val webGeneral: Boolean = true,
    /** Ask for short, direct answers: fewer words to generate, so the answer finishes much sooner. */
    val shortAnswers: Boolean = true,
    /** Load the model when the chat opens instead of on the first send. */
    val preloadModel: Boolean = true,
)

class SettingsRepository(private val context: Context, private val crypto: CryptoBox) {

    private object K {
        val onboarding = booleanPreferencesKey("onboarding_done")
        val disclaimer = booleanPreferencesKey("disclaimer_accepted")
        val theme = stringPreferencesKey("theme")
        val fontScale = floatPreferencesKey("font_scale")
        val backend = stringPreferencesKey("backend")
        val perf = stringPreferencesKey("perf_mode")
        val ctx = intPreferencesKey("context_tokens")
        val temp = floatPreferencesKey("temperature")
        val topK = intPreferencesKey("top_k")
        val topP = floatPreferencesKey("top_p")
        val maxOut = intPreferencesKey("max_output")
        val activeModel = stringPreferencesKey("active_model")
        val appLock = booleanPreferencesKey("app_lock")
        val maxAttach = intPreferencesKey("max_attach_mb")
        val pdfPages = intPreferencesKey("pdf_max_pages")
        val wifiOnly = booleanPreferencesKey("wifi_only")
        val speechRate = floatPreferencesKey("speech_rate")
        val hfToken = stringPreferencesKey("hf_token_enc")
        val web = booleanPreferencesKey("web_enabled")
        val webWiki = booleanPreferencesKey("web_wikipedia")
        val webPubmed = booleanPreferencesKey("web_pubmed")
        val webGeneral = booleanPreferencesKey("web_general")
        val shortAnswers = booleanPreferencesKey("short_answers")
        val preload = booleanPreferencesKey("preload_model")
    }

    val settings: Flow<AppSettings> = context.dataStore.data.map { p -> p.toSettings() }

    suspend fun current(): AppSettings = settings.first()

    private fun Preferences.toSettings() = AppSettings(
        onboardingDone = this[K.onboarding] ?: false,
        disclaimerAccepted = this[K.disclaimer] ?: false,
        theme = enumOr(this[K.theme], ThemeMode.SYSTEM),
        fontScale = this[K.fontScale] ?: 1f,
        backend = enumOr(this[K.backend], BackendPref.AUTO),
        performanceMode = enumOr(this[K.perf], PerformanceMode.BALANCED),
        contextTokens = this[K.ctx] ?: 0,
        temperature = this[K.temp] ?: 0.7f,
        topK = this[K.topK] ?: 40,
        topP = this[K.topP] ?: 0.95f,
        maxOutputTokens = this[K.maxOut] ?: 1024,
        activeModelId = this[K.activeModel],
        appLock = this[K.appLock] ?: false,
        maxAttachmentMb = this[K.maxAttach] ?: 50,
        pdfMaxPages = this[K.pdfPages] ?: 6,
        wifiOnlyDownloads = this[K.wifiOnly] ?: true,
        speechRate = this[K.speechRate] ?: 1f,
        webEnabled = this[K.web] ?: false,
        webWikipedia = this[K.webWiki] ?: true,
        webPubmed = this[K.webPubmed] ?: true,
        webGeneral = this[K.webGeneral] ?: true,
        shortAnswers = this[K.shortAnswers] ?: true,
        preloadModel = this[K.preload] ?: true,
    )

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        context.dataStore.edit { p ->
            val n = transform(p.toSettings())
            p[K.onboarding] = n.onboardingDone
            p[K.disclaimer] = n.disclaimerAccepted
            p[K.theme] = n.theme.name
            p[K.fontScale] = n.fontScale
            p[K.backend] = n.backend.name
            p[K.perf] = n.performanceMode.name
            p[K.ctx] = n.contextTokens
            p[K.temp] = n.temperature
            p[K.topK] = n.topK
            p[K.topP] = n.topP
            p[K.maxOut] = n.maxOutputTokens
            if (n.activeModelId != null) p[K.activeModel] = n.activeModelId else p.remove(K.activeModel)
            p[K.appLock] = n.appLock
            p[K.maxAttach] = n.maxAttachmentMb
            p[K.pdfPages] = n.pdfMaxPages
            p[K.wifiOnly] = n.wifiOnlyDownloads
            p[K.speechRate] = n.speechRate
            p[K.web] = n.webEnabled
            p[K.webWiki] = n.webWikipedia
            p[K.webPubmed] = n.webPubmed
            p[K.webGeneral] = n.webGeneral
            p[K.shortAnswers] = n.shortAnswers
            p[K.preload] = n.preloadModel
        }
    }

    /** Hugging Face access token, encrypted with the Keystore key. */
    suspend fun hfToken(): String? =
        context.dataStore.data.first()[K.hfToken]?.let { crypto.decrypt(it) }?.takeIf { it.isNotBlank() }

    val hasHfToken: Flow<Boolean> = context.dataStore.data.map { !it[K.hfToken].isNullOrEmpty() }

    suspend fun setHfToken(token: String?) {
        context.dataStore.edit { p ->
            if (token.isNullOrBlank()) p.remove(K.hfToken) else p[K.hfToken] = crypto.encrypt(token.trim())
        }
    }

    suspend fun clearAll() {
        context.dataStore.edit { it.clear() }
    }

    private inline fun <reified E : Enum<E>> enumOr(v: String?, def: E): E =
        v?.let { s -> enumValues<E>().firstOrNull { it.name == s } } ?: def
}
