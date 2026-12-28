package com.nexo.binance.core.data.network

import android.util.Xml
import com.nexo.binance.core.model.NewsHeadline
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.util.concurrent.TimeUnit

data class NewsAggregationResult(
    val headlines: List<NewsHeadline>,
    val activeSourceCount: Int
)

/**
 * Fetches live multi-source crypto & macro headlines concurrently with strict timeouts,
 * allowlisted HTTPS feeds, HTML sanitization, deduplication, and 5-minute caching.
 */
class CryptoNewsAggregator(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .dns(Ipv4FirstDns)
        .retryOnConnectionFailure(true)
        .connectTimeout(7, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()
) {
    private data class RssSource(val name: String, val url: String, val limit: Int = 4)

    private val rssSources = listOf(
        RssSource("CoinDesk", "https://www.coindesk.com/arc/outboundfeeds/rss/", 4),
        RssSource("CoinTelegraph", "https://cointelegraph.com/rss", 4),
        RssSource("Decrypt", "https://decrypt.co/feed", 4),
        RssSource("CryptoSlate", "https://cryptoslate.com/feed/", 4),
        RssSource("TheBlock", "https://www.theblock.co/rss.xml", 4),
        RssSource("CNBC Macro", "https://www.cnbc.com/id/10000664/device/rss/rss.html", 4)
    )

    @Volatile
    private var cachedResult: NewsAggregationResult? = null

    @Volatile
    private var cachedAtMs: Long = 0L

    suspend fun fetchMultiSourceNews(forceRefresh: Boolean = false): NewsAggregationResult = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val cached = cachedResult
        if (!forceRefresh && cached != null && (now - cachedAtMs) < CACHE_TTL_MS && cached.headlines.isNotEmpty()) {
            return@withContext cached
        }

        val perSourceLists: List<Pair<String, List<NewsHeadline>>> = supervisorScope {
            val rssJobs = rssSources.map { src ->
                async {
                    src.name to runCatching { fetchRss(src) }.getOrDefault(emptyList())
                }
            }
            val fngJob = async { "Fear&Greed" to runCatching { fetchFearAndGreed() }.getOrDefault(emptyList()) }
            val binanceJob = async { "Binance" to runCatching { fetchBinanceAnnouncements() }.getOrDefault(emptyList()) }

            (rssJobs + fngJob + binanceJob).awaitAll()
        }

        val nonEmptySources = perSourceLists.filter { it.second.isNotEmpty() }
        val activeSourceCount = nonEmptySources.size
        val interleaved = mutableListOf<NewsHeadline>()
        val seenKeys = HashSet<String>()

        val maxLen = nonEmptySources.maxOfOrNull { it.second.size } ?: 0
        for (idx in 0 until maxLen) {
            for ((_, items) in nonEmptySources) {
                val item = items.getOrNull(idx) ?: continue
                val dedupKey = item.title.lowercase().replace(NON_ALNUM_REGEX, "").take(48)
                if (dedupKey.isNotEmpty() && seenKeys.add(dedupKey)) {
                    interleaved += item
                    if (interleaved.size >= MAX_TOTAL_HEADLINES) break
                }
            }
            if (interleaved.size >= MAX_TOTAL_HEADLINES) break
        }

        val result = NewsAggregationResult(
            headlines = interleaved,
            activeSourceCount = activeSourceCount
        )
        if (result.headlines.isNotEmpty()) {
            cachedResult = result
            cachedAtMs = System.currentTimeMillis()
        }
        result
    }

    private fun fetchRss(src: RssSource): List<NewsHeadline> {
        val body = getUrlText(src.url) ?: return emptyList()
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(StringReader(body))

        val out = mutableListOf<NewsHeadline>()
        var inItem = false
        var title = ""
        var desc = ""
        var pubDate = ""
        var event = parser.eventType

        while (event != XmlPullParser.END_DOCUMENT && out.size < src.limit) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val tag = parser.name?.lowercase().orEmpty()
                    if (tag == "item" || tag == "entry") {
                        inItem = true
                        title = ""
                        desc = ""
                        pubDate = ""
                    } else if (inItem) {
                        when (tag) {
                            "title" -> title = sanitizeText(safeNextText(parser), 170)
                            "description", "summary", "content" ->
                                if (desc.isEmpty()) desc = sanitizeText(safeNextText(parser), 180)
                            "pubdate", "published", "updated" ->
                                if (pubDate.isEmpty()) pubDate = sanitizeText(safeNextText(parser), 36)
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    val tag = parser.name?.lowercase().orEmpty()
                    if ((tag == "item" || tag == "entry") && inItem) {
                        inItem = false
                        if (title.isNotBlank()) {
                            out += NewsHeadline(
                                title = title,
                                source = src.name,
                                summary = desc,
                                publishedAt = pubDate
                            )
                        }
                    }
                }
            }
            event = parser.next()
        }
        return out
    }

    private fun fetchFearAndGreed(): List<NewsHeadline> {
        val body = getUrlText("https://api.alternative.me/fng/?limit=2") ?: return emptyList()
        val data = JSONObject(body).optJSONArray("data") ?: return emptyList()
        if (data.length() == 0) return emptyList()
        val cur = data.getJSONObject(0)
        val value = cur.optString("value", "?")
        val cls = cur.optString("value_classification", "Neutral")
        val prevVal = if (data.length() > 1) data.getJSONObject(1).optString("value", "") else ""
        val prevSuffix = if (prevVal.isNotEmpty()) " (prev: $prevVal)" else ""
        return listOf(
            NewsHeadline(
                title = "Crypto Fear & Greed Index: $value/100 ($cls)$prevSuffix",
                source = "Fear&Greed",
                summary = "Market-wide sentiment barometer from Alternative.me",
                publishedAt = "Live"
            )
        )
    }

    private fun fetchBinanceAnnouncements(): List<NewsHeadline> {
        val url = "https://www.binance.com/bapi/composite/v1/public/cms/article/list/query?type=1&pageNo=1&pageSize=6"
        val body = getUrlText(url) ?: return emptyList()
        val catalogs = JSONObject(body).optJSONObject("data")?.optJSONArray("catalogs") ?: return emptyList()
        val out = mutableListOf<NewsHeadline>()
        for (i in 0 until catalogs.length()) {
            val articles = catalogs.optJSONObject(i)?.optJSONArray("articles") ?: continue
            for (j in 0 until articles.length()) {
                val art = articles.optJSONObject(j) ?: continue
                val title = sanitizeText(art.optString("title"), 170)
                if (title.isNotBlank()) {
                    out += NewsHeadline(
                        title = title,
                        source = "Binance",
                        summary = "",
                        publishedAt = "Recent"
                    )
                }
                if (out.size >= 3) break
            }
            if (out.size >= 3) break
        }
        return out
    }

    private fun getUrlText(url: String): String? {
        if (!url.startsWith("https://")) return null
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "BotFT-Android/1.0")
            .header("Accept", "application/rss+xml, application/xml, application/json, text/xml")
            .get()
            .build()
        return client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) null else resp.body?.string()?.take(MAX_FEED_BYTES)
        }
    }

    private fun safeNextText(parser: XmlPullParser): String =
        runCatching { parser.nextText() }.getOrDefault("")

    private fun sanitizeText(raw: String, maxLen: Int): String = raw
        .replace(HTML_TAG_REGEX, " ")
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace(MULTI_SPACE_REGEX, " ")
        .trim()
        .take(maxLen)

    companion object {
        private const val CACHE_TTL_MS = 300_000L
        private const val MAX_TOTAL_HEADLINES = 24
        private const val MAX_FEED_BYTES = 220_000
        private val HTML_TAG_REGEX = Regex("<[^>]*>")
        private val MULTI_SPACE_REGEX = Regex("\\s+")
        private val NON_ALNUM_REGEX = Regex("[^a-z0-9]")
    }
}
