package com.nexo.binance.core.data.network

import android.util.Xml
import com.nexo.binance.core.data.local.LocalBotStore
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
    val activeSourceCount: Int,
    val macroCount: Int = 0
)

/**
 * Fetches live multi-source crypto & macro headlines (breaking 0-48h + 7-30d macro archive),
 * persists headlines in Room for 30-day rolling memory, and adds 30-day Fear & Greed trajectory.
 */
class CryptoNewsAggregator(
    private val localStore: LocalBotStore? = null,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .dns(Ipv4FirstDns)
        .retryOnConnectionFailure(true)
        .connectTimeout(7, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()
) {
    private data class RssSource(val name: String, val url: String, val limit: Int = 10)

    private val rssSources = listOf(
        RssSource("CoinDesk", "https://www.coindesk.com/arc/outboundfeeds/rss/", 10),
        RssSource("CoinTelegraph", "https://cointelegraph.com/rss", 10),
        RssSource("Decrypt", "https://decrypt.co/feed", 10),
        RssSource("CryptoSlate", "https://cryptoslate.com/feed/", 10),
        RssSource("TheBlock", "https://www.theblock.co/rss.xml", 10),
        RssSource("CNBC Macro", "https://www.cnbc.com/id/10000664/device/rss/rss.html", 10),
        RssSource(
            "Macro 30d",
            "https://news.google.com/rss/search?q=(Bitcoin+OR+Crypto+OR+FOMC+OR+Fed+OR+ETF)+when:30d&hl=en-US&gl=US&ceid=US:en",
            14
        )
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
                async { src.name to runCatching { fetchRss(src, now) }.getOrDefault(emptyList()) }
            }
            val fngJob = async { "Fear&Greed" to runCatching { fetchFearAndGreed30d(now) }.getOrDefault(emptyList()) }
            val binanceJob = async { "Binance" to runCatching { fetchBinanceAnnouncements(now) }.getOrDefault(emptyList()) }

            (rssJobs + fngJob + binanceJob).awaitAll()
        }

        val allFetched = perSourceLists.flatMap { it.second }
        runCatching { localStore?.saveNewsHeadlines(allFetched, now) }
        val archived = runCatching { localStore?.loadArchivedNews(daysBack = 30, limit = 80).orEmpty() }.getOrDefault(emptyList())

        val (balanced, macroCount) = NewsHistorySupport.buildBalancedFeed(perSourceLists, archived, now)
        val activeSourceCount = perSourceLists.count { it.second.isNotEmpty() }

        val result = NewsAggregationResult(
            headlines = balanced,
            activeSourceCount = activeSourceCount,
            macroCount = macroCount
        )
        if (result.headlines.isNotEmpty()) {
            cachedResult = result
            cachedAtMs = System.currentTimeMillis()
        }
        result
    }

    private fun fetchRss(src: RssSource, nowMs: Long): List<NewsHeadline> {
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
                                if (desc.isEmpty()) desc = sanitizeText(safeNextText(parser), 170)
                            "pubdate", "published", "updated" ->
                                if (pubDate.isEmpty()) pubDate = sanitizeText(safeNextText(parser), 44)
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    val tag = parser.name?.lowercase().orEmpty()
                    if ((tag == "item" || tag == "entry") && inItem) {
                        inItem = false
                        if (title.isNotBlank()) {
                            val ts = NewsHistorySupport.parseTimestampMs(pubDate, nowMs)
                            out += NewsHeadline(
                                title = title,
                                source = src.name,
                                summary = desc,
                                publishedAt = pubDate,
                                publishedAtMs = ts,
                                ageTag = NewsHistorySupport.formatAgeTag(ts, nowMs)
                            )
                        }
                    }
                }
            }
            event = parser.next()
        }
        return out
    }

    private fun fetchFearAndGreed30d(nowMs: Long): List<NewsHeadline> {
        val body = getUrlText("https://api.alternative.me/fng/?limit=30") ?: return emptyList()
        val data = JSONObject(body).optJSONArray("data") ?: return emptyList()
        if (data.length() == 0) return emptyList()
        val cur = data.getJSONObject(0)
        val curVal = cur.optString("value", "?").toIntOrNull() ?: 50
        val cls = cur.optString("value_classification", "Neutral")
        val d7 = data.optJSONObject(minOf(6, data.length() - 1))?.optString("value")?.toIntOrNull() ?: curVal
        val d14 = data.optJSONObject(minOf(13, data.length() - 1))?.optString("value")?.toIntOrNull() ?: curVal
        val d30 = data.optJSONObject(data.length() - 1)?.optString("value")?.toIntOrNull() ?: curVal
        val avg30 = (0 until data.length()).mapNotNull { data.optJSONObject(it)?.optString("value")?.toIntOrNull() }.average()
        val dir = when {
            curVal >= d30 + 10 -> "Improving vs 30d"
            curVal <= d30 - 10 -> "Weakening vs 30d"
            else -> "Sideways vs 30d"
        }
        return listOf(
            NewsHeadline(
                title = "Crypto Fear & Greed: $curVal/100 ($cls) | 30d Trajectory: 30d=$d30 -> 14d=$d14 -> 7d=$d7 -> Now=$curVal (Avg30=${avg30.toInt()}, $dir)",
                source = "Fear&Greed",
                summary = "30-day macro sentiment trajectory from Alternative.me",
                publishedAt = "30d Trajectory",
                publishedAtMs = nowMs,
                ageTag = "Live/30d"
            )
        )
    }

    private fun fetchBinanceAnnouncements(nowMs: Long): List<NewsHeadline> {
        val out = mutableListOf<NewsHeadline>()
        for (page in 1..2) {
            val url = "https://www.binance.com/bapi/composite/v1/public/cms/article/list/query?type=1&pageNo=$page&pageSize=10"
            val body = getUrlText(url) ?: continue
            val catalogs = JSONObject(body).optJSONObject("data")?.optJSONArray("catalogs") ?: continue
            for (i in 0 until catalogs.length()) {
                val articles = catalogs.optJSONObject(i)?.optJSONArray("articles") ?: continue
                for (j in 0 until articles.length()) {
                    val art = articles.optJSONObject(j) ?: continue
                    val title = sanitizeText(art.optString("title"), 170)
                    val releaseMs = art.optLong("releaseDate", 0L).takeIf { it > 946_684_800_000L } ?: nowMs
                    if (title.isNotBlank()) {
                        out += NewsHeadline(
                            title = title,
                            source = "Binance",
                            summary = "",
                            publishedAt = NewsHistorySupport.formatAgeTag(releaseMs, nowMs),
                            publishedAtMs = releaseMs,
                            ageTag = NewsHistorySupport.formatAgeTag(releaseMs, nowMs)
                        )
                    }
                    if (out.size >= 8) return out
                }
            }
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

    private fun safeNextText(parser: XmlPullParser): String = runCatching { parser.nextText() }.getOrDefault("")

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
        private const val MAX_FEED_BYTES = 260_000
        private val HTML_TAG_REGEX = Regex("<[^>]*>")
        private val MULTI_SPACE_REGEX = Regex("\\s+")
    }
}
