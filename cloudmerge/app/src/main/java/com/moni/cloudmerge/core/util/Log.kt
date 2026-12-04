package com.moni.cloudmerge.core.util

import android.util.Log

/**
 * The only logger used by the app. Every message passes through [redact], which strips bearer
 * tokens, OAuth access tokens (ya29.*), upload session ids and e-mail addresses, so secrets cannot
 * reach logcat even by mistake. Release builds additionally strip d/i logs via R8.
 */
object SafeLog {
    private const val TAG = "CloudMerge"
    private val patterns = listOf(
        Regex("(?i)bearer\\s+[A-Za-z0-9._\\-]+") to "Bearer <redacted>",
        Regex("ya29\\.[A-Za-z0-9._\\-]+") to "<token>",
        Regex("(?i)(access_token|refresh_token|upload_id)=[^&\\s]+") to "$1=<redacted>",
        Regex("[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}") to "<email>",
    )

    fun redact(message: String): String = patterns.fold(message) { acc, (re, rep) -> re.replace(acc, rep) }

    fun d(msg: String) { runCatching { Log.d(TAG, redact(msg)) } }
    fun w(msg: String, t: Throwable? = null) { runCatching { Log.w(TAG, redact(msg + (t?.let { ": " + it.javaClass.simpleName + " " + (it.message ?: "") } ?: ""))) } }
    fun e(msg: String, t: Throwable? = null) { runCatching { Log.e(TAG, redact(msg + (t?.let { ": " + it.javaClass.simpleName + " " + (it.message ?: "") } ?: ""))) } }
}
