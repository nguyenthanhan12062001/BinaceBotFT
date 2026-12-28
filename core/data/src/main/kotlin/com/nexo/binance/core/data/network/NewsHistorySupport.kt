package com.nexo.binance.core.data.network

import com.nexo.binance.core.model.NewsHeadline
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

internal object NewsHistorySupport {
    private const val DAY_MS = 86_400_000L
    private const val RECENT_WINDOW_MS = 48 * 3_600_000L
    private const val MAX_ARCHIVE_WINDOW_MS = 30L * DAY_MS

    private val NON_ALNUM = Regex("[^a-z0-9]")

    private val DATE_PATTERNS = listOf(
        "EEE, dd MMM yyyy HH:mm:ss Z",
        "EEE, dd MMM yyyy HH:mm:ss z",
        "dd MMM yyyy HH:mm:ss Z",
        "yyyy-MM-dd'T'HH:mm:ss'Z'",
        "yyyy-MM-dd'T'HH:mm:ssXXX",
        "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
        "yyyy-MM-dd HH:mm:ss"
    )

    fun parseTimestampMs(raw: String, fallbackMs: Long = System.currentTimeMillis()): Long {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return fallbackMs
        trimmed.toLongOrNull()?.let { num ->
            return if (num > 1_000_000_000_000L) num else num * 1000L
        }
        val normalized = trimmed
            .replace("GMT", "+0000")
            .replace("UTC", "+0000")
            .replace(Regex("([+-]\\d{2}):(\\d{2})$"), "$1$2")

        for (pattern in DATE_PATTERNS) {
            val parsed = runCatching {
                SimpleDateFormat(pattern, Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                    isLenient = true
                }.parse(normalized)?.time
            }.getOrNull()
            if (parsed != null && parsed > 946_684_800_000L) return parsed
        }
        return fallbackMs
    }

    fun formatAgeTag(publishedAtMs: Long, nowMs: Long): String {
        if (publishedAtMs <= 0L) return "Live"
        val diff = (nowMs - publishedAtMs).coerceAtLeast(0L)
        val hours = diff / 3_600_000L
        val days = diff / DAY_MS
        return when {
            hours < 1L -> "<1h"
            hours < 48L -> "${hours}h"
            else -> "${days}d"
        }
    }

    fun dedupKey(title: String): String =
        title.lowercase().replace(NON_ALNUM, "").take(56)

    /**
     * Merges live multi-source headlines with 30-day local archive into a balanced 2-horizon stream:
     * - Recent/Breaking (<= 48h): up to 14 newest headlines (incl. Fear&Greed trajectory)
     * - Macro Archive (3–30d): up to 14 evenly-sampled headlines across 3-7d, 7-15d, and 15-30d buckets
     */
    fun buildBalancedFeed(
        livePerSource: List<Pair<String, List<NewsHeadline>>>,
        archived: List<NewsHeadline>,
        nowMs: Long
    ): Pair<List<NewsHeadline>, Int> {
        val seen = HashSet<String>()
        val recentInterleaved = mutableListOf<NewsHeadline>()
        val macroPool = mutableListOf<NewsHeadline>()

        val nonEmpty = livePerSource.filter { it.second.isNotEmpty() }
        val maxLen = nonEmpty.maxOfOrNull { it.second.size } ?: 0

        for (idx in 0 until maxLen) {
            for ((_, list) in nonEmpty) {
                val raw = list.getOrNull(idx) ?: continue
                val key = dedupKey(raw.title)
                if (key.isBlank() || !seen.add(key)) continue
                val ts = if (raw.publishedAtMs > 0L) raw.publishedAtMs else nowMs
                val item = raw.copy(
                    publishedAtMs = ts,
                    ageTag = raw.ageTag.ifBlank { formatAgeTag(ts, nowMs) }
                )
                val age = nowMs - ts
                if (age <= RECENT_WINDOW_MS || raw.source == "Fear&Greed") {
                    recentInterleaved += item
                } else if (age <= MAX_ARCHIVE_WINDOW_MS) {
                    macroPool += item
                }
            }
        }

        for (raw in archived) {
            val key = dedupKey(raw.title)
            if (key.isBlank() || !seen.add(key)) continue
            val ts = if (raw.publishedAtMs > 0L) raw.publishedAtMs else continue
            val age = nowMs - ts
            if (age in (RECENT_WINDOW_MS + 1)..MAX_ARCHIVE_WINDOW_MS) {
                macroPool += raw.copy(ageTag = formatAgeTag(ts, nowMs))
            }
        }

        val recent = recentInterleaved.take(14)
        val sortedMacro = macroPool.sortedByDescending { it.publishedAtMs }
        val w3to7 = sortedMacro.filter { nowMs - it.publishedAtMs in (RECENT_WINDOW_MS + 1)..(7L * DAY_MS) }.take(5)
        val w7to15 = sortedMacro.filter { nowMs - it.publishedAtMs in (7L * DAY_MS + 1)..(15L * DAY_MS) }.take(5)
        val w15to30 = sortedMacro.filter { nowMs - it.publishedAtMs in (15L * DAY_MS + 1)..MAX_ARCHIVE_WINDOW_MS }.take(4)

        val pickedMacro = (w3to7 + w7to15 + w15to30).toMutableList()
        if (pickedMacro.size < 14) {
            val already = pickedMacro.mapTo(HashSet()) { dedupKey(it.title) }
            for (m in sortedMacro) {
                if (pickedMacro.size >= 14) break
                if (already.add(dedupKey(m.title))) pickedMacro += m
            }
        }
        return (recent + pickedMacro) to pickedMacro.size
    }
}
