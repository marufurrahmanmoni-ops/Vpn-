package com.moni.pocketmed

import android.content.Context
import com.moni.pocketmed.attach.AttachmentProcessor
import com.moni.pocketmed.core.security.CryptoBox
import com.moni.pocketmed.core.settings.SettingsRepository
import com.moni.pocketmed.data.ChatRepository
import com.moni.pocketmed.data.db.AppDatabase
import com.moni.pocketmed.inference.LlmEngine
import com.moni.pocketmed.model.HttpRangeDownloader
import com.moni.pocketmed.model.HuggingFaceApi
import com.moni.pocketmed.model.ModelRepository
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Manual dependency container: small app, no DI framework needed. */
class AppContainer(context: Context) {
    val app: Context = context.applicationContext
    val crypto = CryptoBox()
    val settings = SettingsRepository(app, crypto)
    val db: AppDatabase = AppDatabase.build(app)
    val attachments = AttachmentProcessor(app)
    val chats = ChatRepository(db, crypto, attachments)
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()
    val hfApi = HuggingFaceApi(http)
    val downloader = HttpRangeDownloader(http)
    val models = ModelRepository(app)
    val engine = LlmEngine(app)
    /** Web search must not keep the user waiting: a slow site is skipped, not waited for. */
    private val webHttp: OkHttpClient = http.newBuilder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .build()
    val pageReader = com.moni.pocketmed.web.PageReader(webHttp)
    val web = com.moni.pocketmed.web.WebSearch(webHttp, pageReader)
}
