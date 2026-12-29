package com.nexo.binance.core.data.runtime

import android.content.Context
import java.util.concurrent.ConcurrentHashMap

enum class AiSkillId(val fileName: String) {
    ROUTER("SKILL_ROUTER.md"),
    ORDERFLOW("skill_orderflow_read.md"),
    ENTRY_AUDIT("skill_entry_audit.md"),
    EXIT_BLUEPRINT("skill_exit_blueprint.md"),
    RISK_FEE_GUARD("skill_risk_fee_guard.md"),
    DRAWDOWN_BREAKER("skill_drawdown_breaker.md"),
    BIAS_JOURNAL("skill_bias_journal.md"),
    MACRO_REGIME("skill_macro_regime.md"),
    BACKTEST_AUDIT("skill_backtest_audit.md")
}

/**
 * Loads compact domain skills from `assets/ai_skills/` with in-memory caching
 * so each Gemini hook only pays tokens for the specific skill(s) it needs.
 */
object AiSkillLoader {
    private val cache = ConcurrentHashMap<AiSkillId, String>()

    @Volatile private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    fun bundleFor(vararg skills: AiSkillId): String {
        val loaded = skills.distinct().mapNotNull { id ->
            load(id).takeIf { it.isNotBlank() }
        }
        return loaded.joinToString("\n\n").trim()
    }

    fun load(id: AiSkillId): String {
        cache[id]?.let { return it }
        val ctx = appContext ?: return ""
        val text = runCatching {
            ctx.assets.open("ai_skills/${id.fileName}").bufferedReader().use { it.readText().trim() }
        }.getOrDefault("")
        if (text.isNotBlank()) cache[id] = text
        return text
    }

    fun clearCacheForTest() {
        cache.clear()
    }
}
