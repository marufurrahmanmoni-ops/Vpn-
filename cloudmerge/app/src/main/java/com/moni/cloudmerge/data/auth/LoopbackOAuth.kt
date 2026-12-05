package com.moni.cloudmerge.data.auth

import com.moni.cloudmerge.data.drive.DriveJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import kotlin.coroutines.coroutineContext

/** A user's own OAuth client, created in their Google Cloud project as type "Desktop app". */
data class OAuthClient(val clientId: String, val clientSecret: String?) {
    init {
        require(clientId.isNotBlank()) { "client ID is empty" }
    }

    /** Google client IDs look like `1234-abc.apps.googleusercontent.com`. */
    val looksValid: Boolean get() = CLIENT_ID_RE.matches(clientId.trim())

    companion object {
        /**
         * Reads the `client_secret_….json` file that Google Cloud Console offers for download after
         * creating an OAuth client. Only "Desktop app" clients (key `installed`) work with the
         * loopback sign-in; a "Web application" client is refused with an explanation.
         */
        fun fromClientJson(text: String): OAuthClient {
            val root = runCatching { com.moni.cloudmerge.data.drive.DriveJson.parseToJsonElement(text) as kotlinx.serialization.json.JsonObject }
                .getOrElse { throw IllegalArgumentException("This is not a Google client JSON file") }
            fun str(o: kotlinx.serialization.json.JsonObject, k: String) = (o[k] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
            val installed = root["installed"] as? kotlinx.serialization.json.JsonObject
            if (installed == null) {
                if (root["web"] != null) throw IllegalArgumentException("This is a \"Web application\" client. Create a \"Desktop app\" client instead.")
                throw IllegalArgumentException("This is not a Google client JSON file")
            }
            val id = str(installed, "client_id") ?: throw IllegalArgumentException("The file has no client_id")
            val c = OAuthClient(id, str(installed, "client_secret")?.ifEmpty { null })
            require(c.looksValid) { "This does not look like a Google client ID (…apps.googleusercontent.com)" }
            return c
        }

        private val CLIENT_ID_RE = Regex("^[0-9]+-[A-Za-z0-9_]+\\.apps\\.googleusercontent\\.com$")
    }
}

data class OAuthTokens(val accessToken: String, val expiresInSec: Long, val refreshToken: String?)

data class OAuthEndpoints(
    val authorize: String = "https://accounts.google.com/o/oauth2/v2/auth",
    val token: String = "https://oauth2.googleapis.com/token",
    val revoke: String = "https://oauth2.googleapis.com/revoke",
)

/** The refresh token was revoked, expired (7 days for unpublished "Testing" projects) or belongs to another client. */
class InvalidGrantException(message: String) : IOException(message)

/** The user pressed "Cancel" on Google's page, or Google refused the request. */
class AuthorizationDeniedException(val error: String) : IOException("Google returned: $error")

@Serializable
private data class TokenResponse(
    @SerialName("access_token") val accessToken: String? = null,
    @SerialName("expires_in") val expiresIn: Long? = null,
    @SerialName("refresh_token") val refreshToken: String? = null,
    val error: String? = null,
    @SerialName("error_description") val errorDescription: String? = null,
)

/**
 * OAuth 2.0 for installed apps, as Google documents it for "Desktop app" clients
 * (https://developers.google.com/identity/protocols/oauth2/native-app):
 * the system browser opens Google's own sign-in page, Google redirects to a one-shot HTTP
 * listener on 127.0.0.1, and the code is exchanged with PKCE (S256).
 *
 * The app never sees the user's password. The browser is the user's real browser (not a WebView),
 * so Google's own protections apply.
 */
class LoopbackOAuth(
    private val http: OkHttpClient,
    private val endpoints: OAuthEndpoints = OAuthEndpoints(),
    private val random: SecureRandom = SecureRandom(),
) {

    /** Opens the listener and builds the URL to show in the browser. Close it when done. */
    fun start(client: OAuthClient, scopes: List<String>, loginHint: String? = null): Session {
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val verifier = randomToken(64)
        val state = randomToken(24)
        val redirect = "http://127.0.0.1:${server.localPort}"
        val url = endpoints.authorize.toHttpUrl().newBuilder()
            .addQueryParameter("client_id", client.clientId.trim())
            .addQueryParameter("redirect_uri", redirect)
            .addQueryParameter("response_type", "code")
            .addQueryParameter("scope", scopes.joinToString(" "))
            .addQueryParameter("code_challenge", challenge(verifier))
            .addQueryParameter("code_challenge_method", "S256")
            .addQueryParameter("state", state)
            .addQueryParameter("access_type", "offline")
            // Adding a scope later (Google Photos) keeps the ones granted before.
            .addQueryParameter("include_granted_scopes", "true")
            // "consent" makes Google return a refresh token again when an account is reconnected.
            .addQueryParameter("prompt", "consent select_account")
            .apply { loginHint?.let { addQueryParameter("login_hint", it) } }
            .build().toString()
        return Session(client, server, verifier, state, redirect, url)
    }

    inner class Session internal constructor(
        val client: OAuthClient,
        private val server: ServerSocket,
        internal val verifier: String,
        internal val state: String,
        val redirectUri: String,
        val authorizationUrl: String,
    ) : Closeable {

        /**
         * Waits for the browser's redirect, then exchanges the code. Requests that are not the
         * redirect (for example `/favicon.ico`) are answered with 404 and ignored.
         */
        suspend fun awaitTokens(timeoutMs: Long = 10 * 60_000L): OAuthTokens {
            val code = awaitCode(timeoutMs)
            return exchange(client, code, verifier, redirectUri)
        }

        internal suspend fun awaitCode(timeoutMs: Long): String = withContext(Dispatchers.IO) {
            val deadline = System.currentTimeMillis() + timeoutMs
            server.soTimeout = 1000
            var code: String? = null
            while (code == null) {
                coroutineContext.ensureActive()
                if (System.currentTimeMillis() > deadline) throw SocketTimeoutException("No answer from the browser")
                val socket = try { server.accept() } catch (_: SocketTimeoutException) { continue }
                code = socket.use { handle(it) }
            }
            code
        }

        /** Answers one browser request; returns the code if this was the redirect, null otherwise. */
        private fun handle(s: java.net.Socket): String? {
            s.soTimeout = 10_000
            val line = s.getInputStream().bufferedReader(Charsets.ISO_8859_1).readLine().orEmpty()
            val target = line.split(' ').getOrNull(1).orEmpty()
            val path = target.substringBefore('?')
            val params = parseQuery(target.substringAfter('?', ""))
            val out = s.getOutputStream()
            fun reply(status: String, body: String) {
                val bytes = body.toByteArray(Charsets.UTF_8)
                out.write(("HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\n" +
                    "Cache-Control: no-store\r\nConnection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1))
                out.write(bytes); out.flush()
            }
            if (path != "/" || (params["code"] == null && params["error"] == null)) {
                reply("404 Not Found", "")
                return null
            }
            if (params["state"] != state) {
                // A stray or forged request: refuse it and keep waiting for the real redirect.
                reply("400 Bad Request", page("This sign-in link is not valid. Start again in CloudMerge."))
                return null
            }
            params["error"]?.let {
                reply("200 OK", page("Sign-in was cancelled. You can close this tab. / সাইন-ইন বাতিল হয়েছে।"))
                throw AuthorizationDeniedException(it)
            }
            reply("200 OK", page("Signed in. Return to CloudMerge. / সাইন-ইন সম্পন্ন — CloudMerge-এ ফিরে যান।"))
            return params.getValue("code")
        }

        override fun close() { runCatching { server.close() } }
    }

    suspend fun exchange(client: OAuthClient, code: String, verifier: String, redirectUri: String): OAuthTokens =
        token(FormBody.Builder()
            .add("grant_type", "authorization_code")
            .add("code", code)
            .add("code_verifier", verifier)
            .add("redirect_uri", redirectUri)
            .add("client_id", client.clientId.trim())
            .apply { client.clientSecret?.takeIf { it.isNotBlank() }?.let { add("client_secret", it.trim()) } }
            .build())

    suspend fun refresh(client: OAuthClient, refreshToken: String): OAuthTokens =
        token(FormBody.Builder()
            .add("grant_type", "refresh_token")
            .add("refresh_token", refreshToken)
            .add("client_id", client.clientId.trim())
            .apply { client.clientSecret?.takeIf { it.isNotBlank() }?.let { add("client_secret", it.trim()) } }
            .build())

    /** Revokes a refresh token (and with it every access token issued from it). */
    suspend fun revoke(token: String): Unit = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(endpoints.revoke).post(FormBody.Builder().add("token", token).build()).build()
        http.newCall(req).execute().close()
    }

    private suspend fun token(body: FormBody): OAuthTokens = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(endpoints.token).post(body).build()
        http.newCall(req).execute().use { resp ->
            val text = resp.body.string()
            val parsed = runCatching { DriveJson.decodeFromString(TokenResponse.serializer(), text) }.getOrNull()
            if (!resp.isSuccessful || parsed?.accessToken == null) {
                val err = parsed?.error ?: "http_${resp.code}"
                // Never include the response body or request in the message: it could hold tokens.
                if (err == "invalid_grant") throw InvalidGrantException("Google no longer accepts this sign-in (invalid_grant)")
                throw IOException("Token request failed: $err ${parsed?.errorDescription.orEmpty()}".trim())
            }
            OAuthTokens(parsed.accessToken, parsed.expiresIn ?: 3600, parsed.refreshToken)
        }
    }

    private fun randomToken(bytes: Int): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(bytes).also(random::nextBytes))

    companion object {
        fun challenge(verifier: String): String = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

        internal fun parseQuery(q: String): Map<String, String> = q.split('&').filter { it.isNotEmpty() }.associate {
            val k = it.substringBefore('=')
            val v = it.substringAfter('=', "")
            URLDecoder.decode(k, "UTF-8") to URLDecoder.decode(v, "UTF-8")
        }

        private fun page(message: String) =
            "<!doctype html><html><head><meta name=viewport content=\"width=device-width\"><title>CloudMerge</title></head>" +
                "<body style=\"font-family:sans-serif;padding:2em;text-align:center\"><h2>CloudMerge</h2><p>$message</p></body></html>"
    }
}
