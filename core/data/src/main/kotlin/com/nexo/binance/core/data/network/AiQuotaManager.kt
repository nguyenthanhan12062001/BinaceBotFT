package com.nexo.binance.core.data.network

enum class AiModelTrack {
    FAST,
    DEEP
}

enum class AiQuotaPriority {
    BACKGROUND_FILTER,
    STANDARD_AUTO,
    CRITICAL_OR_MANUAL
}

/**
 * Sliding 1-hour quota guard + dual-model track selector for Gemini Free Tier.
 * Prevents HTTP 429 saturation by reserving tail capacity for high-priority checks
 * and routing fast filter/watcher calls to Flash-Lite models.
 */
class AiQuotaManager(
    private val maxCallsPerHour: Int = 18,
    private val minFilterGapMs: Long = 45_000L
) {
    private val timestamps = ArrayDeque<Long>()
    private val lastFilterByKey = mutableMapOf<String, Long>()

    @Synchronized
    fun tryAcquire(priority: AiQuotaPriority, dedupKey: String? = null, nowMs: Long = System.currentTimeMillis()): Boolean {
        prune(nowMs)
        if (dedupKey != null && priority == AiQuotaPriority.BACKGROUND_FILTER) {
            val prev = lastFilterByKey[dedupKey] ?: 0L
            if (nowMs - prev < minFilterGapMs) return false
        }
        val cap = when (priority) {
            AiQuotaPriority.BACKGROUND_FILTER -> maxCallsPerHour - 4
            AiQuotaPriority.STANDARD_AUTO -> maxCallsPerHour - 2
            AiQuotaPriority.CRITICAL_OR_MANUAL -> maxCallsPerHour
        }
        if (timestamps.size >= cap) return false
        timestamps.addLast(nowMs)
        if (dedupKey != null) lastFilterByKey[dedupKey] = nowMs
        return true
    }

    @Synchronized
    fun statusSummary(nowMs: Long = System.currentTimeMillis()): String {
        prune(nowMs)
        return "AI Quota: ${timestamps.size}/$maxCallsPerHour req/h"
    }

    fun candidateOrder(
        track: AiModelTrack,
        preferredModel: String,
        autoDiscovered: String?,
        defaults: List<String>
    ): List<String> {
        val out = LinkedHashSet<String>()
        val pref = preferredModel.trim()
        when (track) {
            AiModelTrack.FAST -> {
                listOf("gemini-3.5-flash-lite", "gemini-2.5-flash-lite").forEach { out += it }
                if (pref.isNotEmpty()) out += pref
                autoDiscovered?.takeIf { it.isNotEmpty() }?.let { out += it }
                out.addAll(defaults)
            }
            AiModelTrack.DEEP -> {
                if (pref.isNotEmpty()) out += pref
                listOf("gemini-helium", "gemini-4-hydrogen", "gemini-3.8-flash", "gemini-3.5-flash-lite").forEach { out += it }
                autoDiscovered?.takeIf { it.isNotEmpty() }?.let { out += it }
                out.addAll(defaults)
            }
        }
        return out.toList()
    }

    private fun prune(nowMs: Long) {
        val cutoff = nowMs - 3_600_000L
        while (timestamps.isNotEmpty() && timestamps.first() < cutoff) {
            timestamps.removeFirst()
        }
    }
}
