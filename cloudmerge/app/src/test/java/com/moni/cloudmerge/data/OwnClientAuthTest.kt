package com.moni.cloudmerge.data

import com.moni.cloudmerge.core.util.SafeLog
import com.moni.cloudmerge.data.auth.AuthorizationDeniedException
import com.moni.cloudmerge.data.auth.InvalidGrantException
import com.moni.cloudmerge.data.auth.LoopbackOAuth
import com.moni.cloudmerge.data.auth.OAuthClient
import com.moni.cloudmerge.data.auth.OAuthEndpoints
import com.moni.cloudmerge.data.auth.OAuthTokens
import com.moni.cloudmerge.data.auth.OwnClientAuth
import com.moni.cloudmerge.data.auth.SecretStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** Own-client OAuth: loopback redirect, PKCE, token exchange/refresh and storage, against a local fake token server. */
class OwnClientAuthTest {
    private lateinit var google: MockWebServer
    private lateinit var oauth: LoopbackOAuth
    private val browser = OkHttpClient.Builder().followRedirects(false).build()
    private val client = OAuthClient("123456-abcdef.apps.googleusercontent.com", "GOCSPX-secret")

    private class MemoryStore : SecretStore {
        val map = HashMap<String, String>()
        override fun read(name: String) = map[name]
        override fun write(name: String, value: String?) { if (value == null) map.remove(name) else map[name] = value }
        override fun names(prefix: String) = map.keys.filter { it.startsWith(prefix) }
    }

    @Before fun setUp() {
        google = MockWebServer(); google.start()
        oauth = LoopbackOAuth(OkHttpClient(), OAuthEndpoints(
            authorize = "https://accounts.google.com/o/oauth2/v2/auth",
            token = google.url("/token").toString(),
            revoke = google.url("/revoke").toString(),
        ))
    }

    @After fun tearDown() = google.close()

    private fun json(code: Int, body: String) = MockResponse.Builder().code(code).body(body).addHeader("Content-Type", "application/json").build()

    /** What the browser does after Google redirects: a plain GET to the loopback listener. */
    private fun visit(url: String): Int = browser.newCall(Request.Builder().url(url).build()).execute().use { it.code }

    private fun form(body: String) = body.split('&').associate { it.substringBefore('=') to java.net.URLDecoder.decode(it.substringAfter('='), "UTF-8") }

    // Golden value computed independently (Python hashlib + urlsafe_b64encode, padding stripped).
    @Test fun pkceChallengeIsBase64UrlSha256() {
        assertEquals("bwWFMyPfdG9qreDhH2lmftFx_dFeLDalzcT1gb_j68g", LoopbackOAuth.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r7wW1gFWFOEjXk"))
    }

    @Test fun clientIdValidation() {
        assertTrue(client.looksValid)
        assertFalse(OAuthClient("my-client", null).looksValid)
        assertFalse(OAuthClient("123-abc.apps.googleusercontent.com.evil.com", null).looksValid)
    }

    @Test fun fullLoopbackFlowExchangesCodeWithPkce() = runBlocking {
        google.enqueue(json(200, """{"access_token":"ya29.access","expires_in":3599,"refresh_token":"1//refresh","token_type":"Bearer"}"""))
        oauth.start(client, listOf("https://www.googleapis.com/auth/drive"), loginHint = "user@example.com").use { session ->
            val auth = session.authorizationUrl.toHttpUrl()
            assertEquals("accounts.google.com", auth.host)
            assertEquals(client.clientId, auth.queryParameter("client_id"))
            assertEquals("code", auth.queryParameter("response_type"))
            assertEquals("S256", auth.queryParameter("code_challenge_method"))
            assertEquals("offline", auth.queryParameter("access_type"))
            assertEquals("user@example.com", auth.queryParameter("login_hint"))
            val redirect = auth.queryParameter("redirect_uri")!!
            assertTrue(redirect, redirect.startsWith("http://127.0.0.1:"))
            val state = auth.queryParameter("state")!!

            val result = async(Dispatchers.IO) { session.awaitTokens(timeoutMs = 20_000) }
            withContext(Dispatchers.IO) {
                assertEquals(404, visit("$redirect/favicon.ico"))
                assertEquals(400, visit("$redirect/?code=forged&state=wrong")) // ignored, keeps waiting
                assertEquals(200, visit("$redirect/?code=4%2Fthe-code&state=$state&scope=drive"))
            }
            val tokens = result.await()
            assertEquals("ya29.access", tokens.accessToken)
            assertEquals("1//refresh", tokens.refreshToken)

            val sent = form(google.takeRequest().body!!.utf8())
            assertEquals("authorization_code", sent["grant_type"])
            assertEquals("4/the-code", sent["code"])
            assertEquals(redirect, sent["redirect_uri"])
            assertEquals("GOCSPX-secret", sent["client_secret"])
            assertEquals(auth.queryParameter("code_challenge"), LoopbackOAuth.challenge(sent.getValue("code_verifier")))
        }
    }

    @Test fun cancelledConsentIsReported() = runBlocking {
        oauth.start(client, listOf("drive")).use { session ->
            val state = session.authorizationUrl.toHttpUrl().queryParameter("state")
            val result = async(Dispatchers.IO) { runCatching { session.awaitTokens(timeoutMs = 20_000) } }
            withContext(Dispatchers.IO) { visit("${session.redirectUri}/?error=access_denied&state=$state") }
            val e = result.await().exceptionOrNull()
            assertTrue("$e", e is AuthorizationDeniedException)
            assertEquals(0, google.requestCount) // nothing was exchanged
        }
    }

    @Test fun ownClientAuthRefreshesCachesRotatesAndRevokes() = runBlocking {
        val store = MemoryStore()
        var now = 1_000_000L
        val own = OwnClientAuth(oauth, store) { now }
        own.saveClient(client.clientId, client.clientSecret)
        assertEquals(client, own.client.value)

        own.saveCredential("a@example.com", client, OAuthTokens("ya29.first", 3600, "1//r1"))
        assertTrue(own.hasCredential("A@example.com")) // ids are case-insensitive
        assertTrue("file names must not contain the e-mail", store.map.keys.none { it.contains("example") })
        assertTrue("stored values are only in the (encrypting) store", store.map.values.any { it.contains("1//r1") })
        assertEquals("ya29.first", own.accessToken("a@example.com"))
        assertEquals(0, google.requestCount)

        // Expired: refreshes with the stored grant, keeps a rotated refresh token.
        now += 3600_000
        google.enqueue(json(200, """{"access_token":"ya29.second","expires_in":3599,"refresh_token":"1//r2"}"""))
        assertEquals("ya29.second", own.accessToken("a@example.com"))
        val sent = form(google.takeRequest().body!!.utf8())
        assertEquals("refresh_token", sent["grant_type"])
        assertEquals("1//r1", sent["refresh_token"])
        assertEquals(client.clientId, sent["client_id"])
        assertTrue(store.map.values.any { it.contains("1//r2") })

        // Revoked at Google: invalid_grant surfaces as InvalidGrantException.
        now += 3600_000
        google.enqueue(json(400, """{"error":"invalid_grant","error_description":"Token has been expired or revoked."}"""))
        try { own.accessToken("a@example.com"); fail() } catch (_: InvalidGrantException) {}

        google.enqueue(json(200, "{}"))
        own.revoke("a@example.com")
        assertFalse(own.hasCredential("a@example.com"))
        google.takeRequest() // the rejected refresh
        val revoke = google.takeRequest()
        assertEquals("/revoke", revoke.url.encodedPath)
        assertEquals("1//r2", form(revoke.body!!.utf8())["token"])

        own.wipe()
        assertNull(own.client.value)
        assertTrue(store.map.isEmpty())
    }

    @Test fun refreshTokenIsRequired() {
        val own = OwnClientAuth(oauth, MemoryStore())
        try { own.saveCredential("a", client, OAuthTokens("x", 3600, null)); fail() } catch (_: IllegalStateException) {}
    }

    @Test fun secretsAreRedactedFromLogs() {
        val msg = SafeLog.redact("""refresh 1//0gAbCdEfGhIjKlMnOpQrStUv secret GOCSPX-AbC_123 code=4/xyz {"refresh_token": "abc", "access_token":"def"}""")
        listOf("1//0gAb", "GOCSPX-AbC", "4/xyz", "\"abc\"", "\"def\"").forEach { assertFalse("$it leaked: $msg", msg.contains(it)) }
    }

    @Test fun builtInClientIsUsedUntilTheUserSetsTheirOwn() {
        val builtIn = OAuthClient("111-builtin.apps.googleusercontent.com", "GOCSPX-builtin")
        val own = OwnClientAuth(oauth, MemoryStore(), builtIn)
        assertEquals(builtIn, own.browserClient())
        own.begin(null).use { s -> assertEquals(builtIn, s.client); assertTrue(s.authorizationUrl.contains("111-builtin")) }
        own.saveClient(client.clientId, client.clientSecret)
        assertEquals("the user's own client wins", client, own.browserClient())
        own.clearClient()
        assertEquals(builtIn, own.browserClient())
        assertNull(OwnClientAuth(oauth, MemoryStore()).browserClient())
    }

    @Test fun clientJsonFromGoogleCloudConsoleIsRead() {
        val desktop = """{"installed":{"client_id":"123-abc.apps.googleusercontent.com","project_id":"p","auth_uri":"https://accounts.google.com/o/oauth2/auth","token_uri":"https://oauth2.googleapis.com/token","client_secret":"GOCSPX-xyz","redirect_uris":["http://localhost"]}}"""
        assertEquals(OAuthClient("123-abc.apps.googleusercontent.com", "GOCSPX-xyz"), OAuthClient.fromClientJson(desktop))
        assertEquals(null, OAuthClient.fromClientJson("""{"installed":{"client_id":"123-abc.apps.googleusercontent.com"}}""").clientSecret)
        for (bad in listOf("""{"web":{"client_id":"123-abc.apps.googleusercontent.com","client_secret":"s"}}""", "not json", "{}", """{"installed":{"client_id":"nope"}}""")) {
            try { OAuthClient.fromClientJson(bad); fail(bad) } catch (e: IllegalArgumentException) { assertTrue(e.message!!.isNotBlank()) }
        }
        try { OAuthClient.fromClientJson("""{"web":{"client_id":"1-a.apps.googleusercontent.com"}}"""); fail() } catch (e: IllegalArgumentException) { assertTrue(e.message!!.contains("Desktop app")) }
    }

    @Test fun limitedAccessAsksOnlyForCloudMergesOwnFiles() {
        val own = OwnClientAuth(oauth, MemoryStore(), client)
        fun scopes(a: com.moni.cloudmerge.domain.model.DriveAccess) =
            own.begin(null, OwnClientAuth.scopesFor(a)).use { it.authorizationUrl.toHttpUrl().queryParameter("scope")!!.split(' ').toSet() }
        assertEquals(setOf("https://www.googleapis.com/auth/drive.file"), scopes(com.moni.cloudmerge.domain.model.DriveAccess.LIMITED))
        assertEquals(setOf("https://www.googleapis.com/auth/drive"), scopes(com.moni.cloudmerge.domain.model.DriveAccess.FULL))
        assertEquals(listOf("https://www.googleapis.com/auth/drive.file", "email", "profile"),
            com.moni.cloudmerge.data.auth.GoogleAuthManager.scopesFor(com.moni.cloudmerge.domain.model.DriveAccess.LIMITED).map { it.scopeUri })
        assertEquals(com.moni.cloudmerge.domain.model.DriveAccess.FULL, com.moni.cloudmerge.domain.model.DriveAccess.of(null))
    }
}
