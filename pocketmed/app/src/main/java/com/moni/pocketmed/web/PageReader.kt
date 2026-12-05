package com.moni.pocketmed.web

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.io.IOException

data class PageText(val url: String, val title: String, val text: String)

/**
 * Downloads one web page and turns it into plain text for the model (a simple scraper):
 * HTTPS only, at most [maxBytes], HTML or plain text only. Scripts, styles, navigation, forms and
 * similar page furniture are removed; the main article is preferred when the page marks one.
 * Page text is untrusted: the chat wraps it as a document the model must not take instructions from.
 */
class PageReader(private val client: OkHttpClient, private val maxBytes: Long = 3L * 1024 * 1024) {

    suspend fun read(url: String): PageText = withContext(Dispatchers.IO) {
        if (!url.startsWith("https://")) throw IOException("only https:// links can be opened")
        val req = Request.Builder().url(url).header("User-Agent", WebSearch.BROWSER_UA)
            .header("Accept", "text/html,application/xhtml+xml,text/plain;q=0.9").build()
        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            val finalUrl = r.request.url.toString()
            if (!finalUrl.startsWith("https://")) throw IOException("the link redirected to an insecure page")
            val type = r.body.contentType()
            val mime = type?.let { "${it.type}/${it.subtype}" } ?: "text/html"
            if (mime !in setOf("text/html", "application/xhtml+xml", "text/plain"))
                throw IOException("not a web page ($mime)")
            val len = r.body.contentLength()
            if (len > maxBytes) throw IOException("page too large")
            val bytes = r.body.source().let { src ->
                src.request(maxBytes + 1)
                val n = minOf(src.buffer.size, maxBytes)
                src.buffer.readByteArray(n)
            }
            val charset = type?.charset() ?: Charsets.UTF_8
            val body = String(bytes, charset)
            if (mime == "text/plain") PageText(finalUrl, finalUrl, clean(body))
            else extract(body, finalUrl)
        }
    }

    companion object {
        private val JUNK = "script, style, noscript, template, svg, canvas, iframe, form, button, input, select, " +
            "nav, header, footer, aside, [role=navigation], [role=banner], [role=contentinfo], [aria-hidden=true], " +
            ".cookie, .cookies, .advert, .ads, .sidebar, .share, .social, .newsletter"

        /** Extracts readable text from HTML. Public for tests. */
        fun extract(html: String, url: String): PageText {
            val doc = Jsoup.parse(html, url)
            val title = doc.title().ifBlank { doc.selectFirst("h1")?.text().orEmpty() }.ifBlank { url }
            doc.select(JUNK).remove()
            val root: Element = doc.selectFirst("article") ?: doc.selectFirst("main")
                ?: doc.selectFirst("[role=main]") ?: doc.body() ?: doc
            val sb = StringBuilder()
            root.select("h1, h2, h3, h4, p, li, td, th, pre, blockquote, dt, dd").forEach { e ->
                // Skip containers whose text is already taken from a nested block.
                // (select() also matches the element itself, so look for a *nested* block.)
                if (e.tagName() !in setOf("p", "h1", "h2", "h3", "h4") &&
                    e.select("p, li, h1, h2, h3, h4").any { it !== e }) return@forEach
                val t = e.text().trim()
                if (t.isEmpty()) return@forEach
                when (e.tagName()) {
                    "h1", "h2", "h3", "h4" -> sb.append("\n## ").append(t).append('\n')
                    "li" -> sb.append("- ").append(t).append('\n')
                    else -> sb.append(t).append('\n')
                }
            }
            val text = sb.toString().ifBlank { root.text() }
            return PageText(url, title, clean(text))
        }

        fun clean(s: String): String = s.replace(' ', ' ')
            .lines().map { it.trim().replace(Regex("[ \\t]+"), " ") }
            .fold(mutableListOf<String>()) { acc, l -> if (!(l.isEmpty() && acc.lastOrNull()?.isEmpty() == true)) acc += l; acc }
            .joinToString("\n").trim()

        private val URL = Regex("""https?://[^\s<>"'()\[\]]+""")

        /** Links in a chat message, trailing punctuation removed. */
        fun findUrls(text: String): List<String> =
            URL.findAll(text).map { it.value.trimEnd('.', ',', ';', ':', '!', '?') }.distinct().toList()
    }
}
