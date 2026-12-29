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

data class AiBreakerStatus(
    val tripped: Boolean = false,
    val reason: String = "",
    val remainingSec: Long = 0L,
    val authLocked: Boolean = false
)

/**
 * Sliding 1-hour + 24-hour quota guard, priority reservation, and Circuit Breaker
 * for Gemini Free Tier. Prevents HTTP 429 saturation and lets the bot fall back
 * seamlessly to PURE_BOT mode without crashing or stalling trades.
 */
class AiQuotaManager(
    private val maxCallsPerHour: Int = 18,
    private val maxCallsPerDay: Int = 120,
    private val minFilterGapMs: Long = 45_000L
) {
    private val hourTimestamps = ArrayDeque<Long>()
    private val dayTimestamps = ArrayDeque<Long>()
    private val lastFilterByKey = mutableMapOf<String, Long>()

    private var consecutive429 = 0
    private var consecutiveNetErr = 0
    private var breakerUntilMs = 0L
    private var breakerReasonText = ""
    private var authLocked = false

    @Synchronized
    fun breakerStatus(nowMs: Long = System.currentTimeMillis()): AiBreakerStatus {
        if (authLocked) {
            return AiBreakerStatus(
                tripped = true,
                reason = breakerReasonText.ifBlank { "API key lỗi (401/403)" },
                remainingSec = Long.MAX_VALUE,
                authLocked = true
            )
        }
        val remMs = breakerUntilMs - nowMs
        if (remMs > 0L) {
            return AiBreakerStatus(
                tripped = true,
                reason = breakerReasonText,
                remainingSec = (remMs + 999L) / 1000L,
                authLocked = false
            )
        }
        return AiBreakerStatus()
    }

    @Synchronized
    fun isBreakerTripped(nowMs: Long = System.currentTimeMillis()): Boolean = breakerStatus(nowMs).tripped

    @Synchronized
    fun recordSuccess() {
        consecutive429 = 0
        consecutiveNetErr = 0
        if (!authLocked) {
            breakerUntilMs = 0L
            breakerReasonText = ""
        }
    }

    @Synchronized
    fun recordHttp429(nowMs: Long = System.currentTimeMillis()): Long {
        consecutive429++
        val cooldownMs = when {
            consecutive429 <= 1 -> 5 * 60_000L
            consecutive429 == 2 -> 15 * 60_000L
            else -> 60 * 60_000L
        }
        breakerUntilMs = nowMs + cooldownMs
        breakerReasonText = "HTTP 429 (chạm trần Gemini, lần $consecutive429)"
        return cooldownMs
    }

    @Synchronized
    fun recordAuthFailure(code: Int) {
        authLocked = true
        breakerReasonText = "API Key bị từ chối (HTTP $code)"
    }

    @Synchronized
    fun recordNetworkFailure(nowMs: Long = System.currentTimeMillis()): Boolean {
        consecutiveNetErr++
        if (consecutiveNetErr >= 3) {
            breakerUntilMs = nowMs + 10 * 60_000L
            breakerReasonText = "3 lỗi mạng/timeout liên tiếp"
            consecutiveNetErr = 0
            return true
        }
        return false
    }

    @Synchronized
    fun resetBreaker() {
        consecutive429 = 0
        consecutiveNetErr = 0
        breakerUntilMs = 0L
        breakerReasonText = ""
        authLocked = false
    }

    @Synchronized
    fun tryAcquire(priority: AiQuotaPriority, dedupKey: String? = null, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (isBreakerTripped(nowMs)) return false
        prune(nowMs)
        if (dedupKey != null && priority == AiQuotaPriority.BACKGROUND_FILTER) {
            val prev = lastFilterByKey[dedupKey] ?: 0L
            if (nowMs - prev < minFilterGapMs) return false
        }
        val hourCap = when (priority) {
            AiQuotaPriority.BACKGROUND_FILTER -> maxCallsPerHour - 5
            AiQuotaPriority.STANDARD_AUTO -> maxCallsPerHour - 2
            AiQuotaPriority.CRITICAL_OR_MANUAL -> maxCallsPerHour
        }
        val dayCap = when (priority) {
            AiQuotaPriority.BACKGROUND_FILTER -> maxCallsPerDay - 20
            AiQuotaPriority.STANDARD_AUTO -> maxCallsPerDay - 8
            AiQuotaPriority.CRITICAL_OR_MANUAL -> maxCallsPerDay
        }
        if (hourTimestamps.size >= hourCap) {
            if (priority == AiQuotaPriority.BACKGROUND_FILTER) {
                breakerUntilMs = maxOf(breakerUntilMs, nowMs + 5 * 60_000L)
                breakerReasonText = "Chạm trần quota giờ (${hourTimestamps.size}/$maxCallsPerHour)"
            }
            return false
        }
        if (dayTimestamps.size >= dayCap) {
            breakerUntilMs = maxOf(breakerUntilMs, nowMs + 30 * 60_000L)
            breakerReasonText = "Chạm trần quota ngày (${dayTimestamps.size}/$maxCallsPerDay)"
            return false
        }
        hourTimestamps.addLast(nowMs)
        dayTimestamps.addLast(nowMs)
        if (dedupKey != null) lastFilterByKey[dedupKey] = nowMs
        return true
    }

    @Synchronized
    fun statusSummary(nowMs: Long = System.currentTimeMillis()): String {
        prune(nowMs)
        val br = breakerStatus(nowMs)
        val base = "AI ${hourTimestamps.size}/$maxCallsPerHour/h • ${dayTimestamps.size}/$maxCallsPerDay/d"
        return if (br.tripped) "$base [NGẮT]" else base
    }

    @Synchronized
    fun dailySummary(nowMs: Long = System.currentTimeMillis()): String {
        prune(nowMs)
        return "${hourTimestamps.size}/$maxCallsPerHour/h | ${dayTimestamps.size}/$maxCallsPerDay/d"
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
        val hourCut = nowMs - 3_600_000L
        while (hourTimestamps.isNotEmpty() && hourTimestamps.first() < hourCut) {
            hourTimestamps.removeFirst()
        }
        val dayCut = nowMs - 86_400_000L
        while (dayTimestamps.isNotEmpty() && dayTimestamps.first() < dayCut) {
            dayTimestamps.removeFirst()
        }
    }
}
