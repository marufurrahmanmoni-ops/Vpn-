package com.moni.pocketmed.web

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.io.IOException

enum class WebSource { WIKIPEDIA, PUBMED, WEB }

/** One search hit. [text] is the content given to the model (an extract, an abstract or page text). */
data class WebResult(
    val source: WebSource,
    val title: String,
    val url: String,
    val snippet: String,
    val text: String,
)

data class SearchOutcome(val results: List<WebResult>, val errors: List<String>)

/**
 * Web search for the chat. Runs only when the user switched web access on in Settings and asked for it.
 *
 * - Wikipedia: the official MediaWiki search API and the REST page-summary API (no key).
 *   Bengali questions search bn.wikipedia.org first.
 * - PubMed: NCBI E-utilities esearch + efetch (no key; abstracts of medical research papers).
 * - General web: DuckDuckGo's HTML results page, read like a browser would. There is no key and no
 *   official API, so the page layout can change and break this, and DuckDuckGo may block automated
 *   requests; failures are reported to the user, never hidden. The top results are then opened with
 *   [PageReader].
 *
 * The question is sent to these services; nothing else from the chat is.
 */
class WebSearch(
    private val client: OkHttpClient,
    private val reader: PageReader,
    private val wikiBase: (lang: String) -> String = { "https://$it.wikipedia.org" },
    private val pubmedBase: String = "https://eutils.ncbi.nlm.nih.gov",
    private val ddgUrl: String = "https://html.duckduckgo.com/html/",
) {
    suspend fun search(query: String, sources: Set<WebSource>, bengali: Boolean): SearchOutcome = coroutineScope {
        val jobs = sources.map { src ->
            async(Dispatchers.IO) {
                src to runCatching {
                    when (src) {
                        WebSource.WIKIPEDIA -> wikipedia(query, bengali)
                        WebSource.PUBMED -> pubmed(query)
                        WebSource.WEB -> web(query)
                    }
                }
            }
        }
        val results = mutableListOf<WebResult>()
        val errors = mutableListOf<String>()
        jobs.map { it.await() }.sortedBy { it.first.ordinal }.forEach { (src, r) ->
            r.onSuccess { results += it }
                .onFailure { errors += "${label(src)}: ${it.message ?: it.javaClass.simpleName}" }
        }
        SearchOutcome(results, errors)
    }

    // ---- Wikipedia ------------------------------------------------------------------------------

    fun wikipedia(query: String, bengali: Boolean): List<WebResult> {
        val langs = if (bengali) listOf("bn", "en") else listOf("en")
        for (lang in langs) {
            val base = wikiBase(lang)
            val url = "$base/w/api.php".toHttpUrl().newBuilder()
                .addQueryParameter("action", "query").addQueryParameter("list", "search")
                .addQueryParameter("srsearch", query).addQueryParameter("srlimit", "2")
                .addQueryParameter("format", "json").addQueryParameter("utf8", "1").build()
            val titles = parseWikiSearch(get(url.toString()))
            if (titles.isEmpty()) continue
            return titles.mapNotNull { t ->
                runCatching {
                    val enc = java.net.URLEncoder.encode(t.replace(' ', '_'), "UTF-8").replace("+", "%20")
                    parseWikiSummary(get("$base/api/rest_v1/page/summary/$enc"), "$base/wiki/$enc")
                }.getOrNull()
            }
        }
        return emptyList()
    }

    // ---- PubMed ---------------------------------------------------------------------------------

    fun pubmed(query: String): List<WebResult> {
        // PubMed requires every term to match, so question words ("what should I do") return nothing.
        val term = keywords(query).ifBlank { return emptyList() }
        val search = "$pubmedBase/entrez/eutils/esearch.fcgi".toHttpUrl().newBuilder()
            .addQueryParameter("db", "pubmed").addQueryParameter("term", term)
            .addQueryParameter("retmax", "3").addQueryParameter("retmode", "json")
            .addQueryParameter("sort", "relevance").build()
        val ids = parsePubmedIds(get(search.toString()))
        if (ids.isEmpty()) return emptyList()
        val fetch = "$pubmedBase/entrez/eutils/efetch.fcgi".toHttpUrl().newBuilder()
            .addQueryParameter("db", "pubmed").addQueryParameter("id", ids.joinToString(","))
            .addQueryParameter("rettype", "abstract").addQueryParameter("retmode", "xml").build()
        return parsePubmedArticles(get(fetch.toString()))
    }

    // ---- General web ----------------------------------------------------------------------------

    suspend fun web(query: String): List<WebResult> {
        val req = Request.Builder().url(ddgUrl).header("User-Agent", BROWSER_UA)
            .post(FormBody.Builder().add("q", query).build()).build()
        val html = withContext(Dispatchers.IO) {
            client.newCall(req).execute().use { r ->
                if (!r.isSuccessful) throw IOException("search page returned HTTP ${r.code}")
                r.body.string()
            }
        }
        val hits = parseDuckDuckGo(html)
        if (hits.isEmpty()) throw IOException(
            if (looksBlocked(html)) "the search engine blocked the automated request; try again later"
            else "no results (the search page may have changed)"
        )
        // Open the top pages at the same time and keep the first two that could be read, in result
        // order; the others keep their snippet.
        val pages = coroutineScope {
            hits.take(OPEN_TRIES).map { h -> async(Dispatchers.IO) { runCatching { reader.read(h.url) }.getOrNull() } }.awaitAll()
        }
        var opened = 0
        return hits.take(5).mapIndexed { i, h ->
            val page = pages.getOrNull(i)
            if (opened < 2 && page != null && page.text.length > 200) { opened++; h.copy(text = page.text) } else h
        }
    }

    private fun get(url: String): String {
        val req = Request.Builder().url(url).header("User-Agent", API_UA).build()
        client.newCall(req).execute().use { r ->
            if (r.code == 429) throw IOException("too many requests, try again in a minute")
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            return r.body.string()
        }
    }

    companion object {
        /** Identifies the app to the API operators, as Wikimedia and NCBI ask. No personal data. */
        /** Pages opened in parallel from the general web results. */
        const val OPEN_TRIES = 3
        const val API_UA = "PocketMedAI/0.5 (Android on-device medical assistant)"
        const val BROWSER_UA = "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0 Mobile Safari/537.36"
        private val json = Json { ignoreUnknownKeys = true }

        fun label(s: WebSource) = when (s) {
            WebSource.WIKIPEDIA -> "Wikipedia"
            WebSource.PUBMED -> "PubMed"
            WebSource.WEB -> "Web"
        }

        private val STOP = setOf(
            "a", "an", "the", "is", "are", "was", "were", "be", "been", "am", "i", "me", "my", "you", "your", "it", "its",
            "of", "to", "in", "on", "at", "for", "with", "and", "or", "but", "if", "so", "do", "does", "did", "doing",
            "what", "which", "who", "whom", "when", "where", "why", "how", "should", "could", "would", "can", "will",
            "shall", "may", "might", "must", "this", "that", "these", "those", "there", "here", "about", "from", "by",
            "as", "into", "than", "then", "too", "very", "just", "also", "any", "some", "much", "many", "more", "most",
            "have", "has", "had", "having", "get", "got", "please", "tell", "explain", "mean", "means", "normal", "ok",
            "okay", "high", "low", "bad", "good", "need", "know", "want", "help", "since", "days", "day", "week", "weeks",
        )

        /** Meaningful words of a question, for search engines that require every term to match. */
        fun keywords(query: String): String =
            query.lowercase().split(Regex("[^\\p{L}\\p{M}\\p{N}-]+"))
                .filter { it.length > 1 && it !in STOP && !it.all { c -> c.isDigit() || c == '-' } }
                .distinct().take(8).joinToString(" ")

        fun parseWikiSearch(body: String): List<String> {
            val q = (json.parseToJsonElement(body) as JsonObject)["query"]?.jsonObject ?: return emptyList()
            return q["search"]?.jsonArray.orEmpty().mapNotNull { it.jsonObject["title"]?.jsonPrimitive?.content }
        }

        fun parseWikiSummary(body: String, fallbackUrl: String): WebResult? {
            val o = json.parseToJsonElement(body).jsonObject
            val title = o["title"]?.jsonPrimitive?.content ?: return null
            val extract = o["extract"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } ?: return null
            val url = o["content_urls"]?.jsonObject?.get("mobile")?.jsonObject?.get("page")?.jsonPrimitive?.content
                ?: fallbackUrl
            return WebResult(WebSource.WIKIPEDIA, title, url, extract.take(240), extract)
        }

        fun parsePubmedIds(body: String): List<String> =
            json.parseToJsonElement(body).jsonObject["esearchresult"]?.jsonObject?.get("idlist")?.jsonArray.orEmpty()
                .map { it.jsonPrimitive.content }.filter { it.all(Char::isDigit) }

        fun parsePubmedArticles(xml: String): List<WebResult> =
            Jsoup.parse(xml, "", Parser.xmlParser()).select("PubmedArticle").mapNotNull { a ->
                val pmid = a.selectFirst("MedlineCitation > PMID")?.text() ?: return@mapNotNull null
                val title = a.selectFirst("ArticleTitle")?.text().orEmpty().ifBlank { "PubMed $pmid" }
                val abstract = a.select("Abstract > AbstractText").joinToString("\n") { t ->
                    val label = t.attr("Label")
                    (if (label.isNotBlank()) "$label: " else "") + t.text()
                }
                val journal = a.selectFirst("Journal > Title")?.text().orEmpty()
                val year = a.selectFirst("JournalIssue PubDate Year")?.text()
                    ?: a.selectFirst("JournalIssue PubDate MedlineDate")?.text().orEmpty()
                val meta = listOf(journal, year).filter { it.isNotBlank() }.joinToString(", ")
                val text = buildString {
                    append(title); if (meta.isNotBlank()) append(" ($meta)")
                    append("\n").append(abstract.ifBlank { "[No abstract available]" })
                }
                WebResult(WebSource.PUBMED, title, "https://pubmed.ncbi.nlm.nih.gov/$pmid/", abstract.take(240), text)
            }

        /** Parses DuckDuckGo's HTML results page (no JavaScript). Ads are skipped. */
        fun parseDuckDuckGo(html: String): List<WebResult> =
            Jsoup.parse(html).select("div.result").filterNot { it.hasClass("result--ad") }.mapNotNull { r ->
                val a = r.selectFirst("a.result__a") ?: return@mapNotNull null
                val url = realUrl(a.attr("href")) ?: return@mapNotNull null
                if (!url.startsWith("https://")) return@mapNotNull null
                val snippet = r.selectFirst(".result__snippet")?.text().orEmpty()
                WebResult(WebSource.WEB, a.text(), url, snippet, snippet)
            }.distinctBy { it.url }

        /** DuckDuckGo sometimes wraps links as //duckduckgo.com/l/?uddg=<encoded url>. */
        fun realUrl(href: String): String? {
            if (href.isBlank()) return null
            val abs = if (href.startsWith("//")) "https:$href" else href
            if ("duckduckgo.com/l/" in abs) {
                val u = runCatching { abs.toHttpUrl().queryParameter("uddg") }.getOrNull() ?: return null
                return u
            }
            if ("duckduckgo.com/y.js" in abs) return null // ad redirect
            return abs
        }

        fun looksBlocked(html: String): Boolean =
            Regex("anomaly|captcha|unusual traffic", RegexOption.IGNORE_CASE).containsMatchIn(html) &&
                !html.contains("result__a")
    }
}
