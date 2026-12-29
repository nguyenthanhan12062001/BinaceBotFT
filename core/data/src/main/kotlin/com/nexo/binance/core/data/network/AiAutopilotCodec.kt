package com.nexo.binance.core.data.network

import com.nexo.binance.core.model.AiEntryDecision
import com.nexo.binance.core.model.AiNewsGateStatus
import com.nexo.binance.core.model.AiPositionWatchAdvice
import com.nexo.binance.core.model.AiPostTradeAudit
import com.nexo.binance.core.model.AiRegimeProposal
import com.nexo.binance.core.model.AiWatchAction
import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.ClosedTradeRecord
import com.nexo.binance.core.data.runtime.AiSkillId
import com.nexo.binance.core.data.runtime.AiSkillLoader
import com.nexo.binance.core.model.OrderflowSnapshot
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.PositionSlot
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.core.model.SymbolMarketSnapshot
import com.nexo.binance.core.model.TrendCandle
import org.json.JSONObject
import java.util.Locale

/**
 * Prompts and strict-JSON decoders for Autonomous Bot AI tasks:
 * Pre-Entry Filter, Position Watcher, Regime Auto-Tuner, and Post-Trade Coach + Mistake Learning.
 */
internal object AiAutopilotCodec {

    fun buildPreEntryPrompt(
        symbol: String,
        side: PositionSide,
        strategy: StrategyId,
        signalFrame: List<AnalyzedCandle>,
        trendFrame: List<TrendCandle>?,
        newsStatus: AiNewsGateStatus?,
        fundingRate: Double?,
        spreadPct: Double?,
        memoryContext: String = "",
        orderflow: OrderflowSnapshot? = null
    ): String {
        val last = signalFrame.lastOrNull()
        val tail = signalFrame.takeLast(8).joinToString(" | ") { ac ->
            val c = ac.candle
            "O=${fmt(c.open)} H=${fmt(c.high)} L=${fmt(c.low)} C=${fmt(c.close)} V=${fmt(c.volume)} RSI=${ac.rsi?.let(::fmt) ?: "-"} ADX=${ac.adx?.let(::fmt) ?: "-"}"
        }
        val srWindow = signalFrame.takeLast(20)
        val support = srWindow.minOfOrNull { it.candle.low }
        val resistance = srWindow.maxOfOrNull { it.candle.high }
        val srLine = if (support != null && resistance != null) "S=${fmt(support)} R=${fmt(resistance)}" else "N/A"
        val tr = trendFrame?.lastOrNull()
        val trendInfo = tr?.let {
            "Close=${fmt(it.candle.close)} EMA=${it.trendEma?.let(::fmt) ?: "-"} Slope=${it.slope?.let { s -> String.format(Locale.US, "%.4f", s) } ?: "-"}"
        } ?: "N/A"
        val newsLine = newsStatus?.let { "${it.riskLevel.name}/${it.sentiment.name}: ${it.summaryVi}" } ?: "NORMAL"
        val memBlock = if (memoryContext.isNotBlank()) "\n$memoryContext\n" else ""
        val flowLine = orderflow?.let { f ->
            "OI_chg=${f.oiChangePct?.let { "${fmt(it)}%" } ?: "-"}, TakerB/S=${f.takerBuySellRatio?.let(::fmt) ?: "-"}, TopL/S=${f.topTraderLongRatio?.let(::fmt) ?: "-"}, Fund7dAvg=${f.fundingAvg7d?.let { String.format(Locale.US, "%.4f%%", it * 100) } ?: "-"}, Liq1m(L/S)=${fmt(f.liqLongUsd1m)}/${fmt(f.liqShortUsd1m)}$"
        } ?: "N/A"
        val skill = AiSkillLoader.bundleFor(AiSkillId.ENTRY_AUDIT, AiSkillId.ORDERFLOW, AiSkillId.RISK_FEE_GUARD)
        val skillBlock = if (skill.isNotBlank()) "$skill\n\n" else ""

        return """
${skillBlock}You are BotFT Pre-Entry Risk Filter. Decide whether to ALLOW or SKIP this validated signal, and scale risk down conservatively (0.5 to 1.0, never above 1.0).
Respect MISTAKE warnings AND favor verified WIN_PATTERN edges when orderflow & fees agree.

SIGNAL: $symbol ${side.id} via ${strategy.displayLabel}
LAST METRICS: ATR=${last?.atrPct?.let { fmt(it * 100) } ?: "-"}% RSI=${last?.rsi?.let(::fmt) ?: "-"} ADX=${last?.adx?.let(::fmt) ?: "-"} VWAP=${last?.vwap?.let(::fmt) ?: "-"}
SWING S/R (20 bars): $srLine
TELEMETRY: Funding=${fundingRate?.let { String.format(Locale.US, "%.4f%%", it * 100) } ?: "-"}, Spread=${spreadPct?.let { String.format(Locale.US, "%.4f%%", it * 100) } ?: "-"}
ORDERFLOW: $flowLine
HIGHER TF TREND: $trendInfo
RECENT BARS: $tail
NEWS CONTEXT: $newsLine
$memBlock
Return STRICT JSON only:
{
  "allow": true | false,
  "riskScale": 0.5..1.0,
  "confidence": 0..100,
  "reason_vi": "1 câu ngắn tiếng Việt",
  "invalidation_thesis_vi": "Điều kiện giá/chỉ báo cụ thể làm mất hiệu lực lệnh"
}
        """.trimIndent()
    }

    fun parseEntryDecision(json: JSONObject): AiEntryDecision = AiEntryDecision(
        allow = json.optBoolean("allow", true),
        riskScale = json.optDouble("riskScale", 1.0).coerceIn(0.5, 1.0),
        confidence = json.optInt("confidence", 60).coerceIn(0, 100),
        reasonVi = json.optString("reason_vi", "OK"),
        invalidationThesisVi = json.optString("invalidation_thesis_vi", "")
    )

    fun buildPositionWatcherPrompt(
        slots: Map<String, PositionSlot>,
        analyzedBySymbol: Map<String, List<AnalyzedCandle>>,
        newsStatus: AiNewsGateStatus?,
        memoryContext: String = ""
    ): String {
        val slotsText = slots.entries.joinToString("\n") { (key, slot) ->
            val last = analyzedBySymbol[slot.symbol]?.lastOrNull()
            val curR = if (slot.entryPrice.toDouble() > 0 && slot.plan.slPct > 0) {
                val dir = if (slot.side == PositionSide.LONG) 1.0 else -1.0
                ((slot.markPrice.toDouble() / slot.entryPrice.toDouble()) - 1.0) * dir / slot.plan.slPct
            } else 0.0
            "- $key [${slot.strategy.displayLabel}]: entry=${slot.entryPrice.toPlainString()} mark=${slot.markPrice.toPlainString()} R=${fmt(curR)} BE=${slot.plan.breakevenMoved} RSI=${last?.rsi?.let(::fmt) ?: "-"} ADX=${last?.adx?.let(::fmt) ?: "-"}"
        }
        val newsLine = newsStatus?.let { "${it.riskLevel.name}/${it.sentiment.name}: ${it.summaryVi}" } ?: "No breaking alert"
        val memBlock = if (memoryContext.isNotBlank()) "\n$memoryContext\n" else ""

        val skill = AiSkillLoader.bundleFor(AiSkillId.EXIT_BLUEPRINT)
        val skillBlock = if (skill.isNotBlank()) "$skill\n\n" else ""

        return """
${skillBlock}You are BotFT Active Position Watcher. Protect open positions conservatively.
Rules:
- Use "HOLD" by default unless price/structure/past-mistake pattern warrants action.
- Use "MOVE_BE" only if position is comfortably > +0.5R and breakeven is false.
- Use "TIGHTEN_TRAIL" if profit > +1.0R or momentum is slowing.
- Use "CLOSE_EARLY" ONLY with confidence >= 80 during severe reversal or HIGH news shock.

OPEN POSITIONS:
$slotsText

NEWS: $newsLine
$memBlock
Return STRICT JSON only:
{
  "advices": [
    {"slotKey": "BTCUSDT:LONG", "action": "HOLD"|"MOVE_BE"|"TIGHTEN_TRAIL"|"CLOSE_EARLY", "confidence": 0..100, "reason_vi": "1 câu ngắn"}
  ]
}
        """.trimIndent()
    }

    fun parsePositionWatchList(json: JSONObject): List<AiPositionWatchAdvice> {
        val arr = json.optJSONArray("advices") ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val key = obj.optString("slotKey").trim()
                if (key.isEmpty()) continue
                add(
                    AiPositionWatchAdvice(
                        slotKey = key,
                        action = AiWatchAction.fromRaw(obj.optString("action", "HOLD")),
                        confidence = obj.optInt("confidence", 50).coerceIn(0, 100),
                        reasonVi = obj.optString("reason_vi", "")
                    )
                )
            }
        }
    }

    fun buildRegimeTunerPrompt(
        cfg: BotConfig,
        snapshots: List<SymbolMarketSnapshot>,
        newsStatus: AiNewsGateStatus?,
        recentSkipHints: List<String>,
        memoryContext: String = ""
    ): String {
        val snapDesc = snapshots.joinToString("\n") { s ->
            "- ${s.symbol}: ATR=${s.atrRegimeLabel} (${s.atrPct?.let { fmt(it * 100) } ?: "-"}%), ADX=${s.adx?.let(::fmt) ?: "-"}, RSI=${s.rsi?.let(::fmt) ?: "-"}, Hint=${s.skipHint}"
        }.ifBlank { "No snapshot" }
        val skips = recentSkipHints.takeLast(8).joinToString("; ").ifBlank { "None" }
        val newsLine = newsStatus?.let { "${it.riskLevel.name}/${it.sentiment.name}: ${it.summaryVi}" } ?: "NORMAL"
        val memBlock = if (memoryContext.isNotBlank()) "\n$memoryContext\n" else ""

        val skill = AiSkillLoader.bundleFor(AiSkillId.BACKTEST_AUDIT, AiSkillId.RISK_FEE_GUARD)
        val skillBlock = if (skill.isNotBlank()) "$skill\n\n" else ""

        return """
${skillBlock}You are BotFT Regime Auto-Tuner. Recommend optimal BotConfig adjustments for the current market regime, avoiding configs that failed in LONG-TERM MEMORY and leaning into verified WIN_PATTERNs. Your proposal will be backtest-verified automatically before being applied.
Allowed targetInterval: "1m", "5m", "15m".
Allowed strategies: "TREND", "MOMENTUM", "MEAN_REVERSION", "SQUEEZE", "LIQUIDITY_SWEEP", "VWAP_REVERSION", "VOLATILITY_SPIKE".

CURRENT CONFIG: tf=${cfg.signalInterval}, strategies=${cfg.activeStrategies.joinToString { it.name }}, fee=${cfg.entryOrderType.name}
LIVE SNAPSHOTS:
$snapDesc
RECENT SKIP HINTS: $skips
NEWS & MACRO: $newsLine
$memBlock
Return STRICT JSON only:
{
  "regimeLabel": "TRENDING"|"RANGE"|"LOW_VOL"|"HIGH_VOL",
  "targetInterval": "1m"|"5m"|"15m",
  "targetStrategies": ["TREND", "SQUEEZE"],
  "useMakerFee": true|false,
  "reason_vi": "1-2 câu giải thích lý do điều chỉnh"
}
        """.trimIndent()
    }

    fun parseRegimeProposal(json: JSONObject, fallback: BotConfig): AiRegimeProposal {
        val interval = json.optString("targetInterval", fallback.signalInterval)
            .takeIf { it in setOf("1m", "5m", "15m") } ?: fallback.signalInterval
        val arr = json.optJSONArray("targetStrategies")
        val strats = buildSet {
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val raw = arr.optString(i).trim()
                    StrategyId.entries.firstOrNull {
                        it.name.equals(raw, true) || it.id.equals(raw, true)
                    }?.let(::add)
                }
            }
        }.ifEmpty { fallback.activeStrategies }

        return AiRegimeProposal(
            regimeLabel = json.optString("regimeLabel", "ADAPTIVE"),
            targetInterval = interval,
            targetStrategies = strats,
            useMakerFee = json.optBoolean("useMakerFee", true),
            reasonVi = json.optString("reason_vi", ""),
            generatedAtMs = System.currentTimeMillis()
        )
    }

    fun buildPostTradeAuditPrompt(
        trades: List<ClosedTradeRecord>,
        cfg: BotConfig,
        memoryContext: String = ""
    ): String {
        val sample = trades.take(20).joinToString("\n") { t ->
            val exc = if (t.mfePct > 0.0 || t.maePct > 0.0) " mfe=+${fmt(t.mfePct)}% mae=-${fmt(t.maePct)}%" else ""
            "- ${t.symbol} ${t.side.id} [${t.strategy.displayLabel}] tf=${t.signalInterval.ifBlank { cfg.signalInterval }} fee=${t.feeTier} net=${fmt(t.netPnl)} feeCost=${fmt(t.feeUsdt)}$exc reason=${t.exitReason}"
        }
        val stats = com.nexo.binance.core.engine.AnalyticsCalculator.compute(trades, cfg.paperBalance.toDouble())
        val diagLine = "DIAGNOSTICS: Win=${fmt(stats.winRatePct)}% PF=${fmt(stats.profitFactor)} AvgMFE=+${fmt(stats.avgMfePct)}% AvgMAE=-${fmt(stats.avgMaePct)}% FeeDrag=${fmt(stats.feeDragPct)}% Expectancy=${String.format(java.util.Locale.US, "%+.2fR", stats.expectancyR)}"
        val memBlock = if (memoryContext.isNotBlank()) "\n$memoryContext\n" else ""

        val lossStreak = trades.take(3).count { it.netPnl < 0 } >= 2
        val skill = if (lossStreak) {
            AiSkillLoader.bundleFor(AiSkillId.BIAS_JOURNAL, AiSkillId.DRAWDOWN_BREAKER)
        } else {
            AiSkillLoader.bundleFor(AiSkillId.BIAS_JOURNAL)
        }
        val skillBlock = if (skill.isNotBlank()) "$skill\n\n" else ""

        return """
${skillBlock}You are BotFT Post-Trade Coach & Dual Learner. Audit BOTH:
1) Loss causes (fee drag, chasing, premature exits vs AvgMFE, tight SL stopped by AvgMAE, fighting trend/liquidation).
2) Strong winning edges (what generated clean profitable R trades so we can repeat them!).
Allowed suggestedInterval: null | "1m" | "5m" | "15m".
Allowed strategies: "TREND", "MOMENTUM", "MEAN_REVERSION", "SQUEEZE", "LIQUIDITY_SWEEP", "VWAP_REVERSION", "VOLATILITY_SPIKE".

CURRENT CONFIG: tf=${cfg.signalInterval}, strategies=${cfg.activeStrategies.joinToString { it.name }}, entryOrder=${cfg.entryOrderType.name}, makerTp=${cfg.makerTpEnabled}, runner=${cfg.runnerModeEnabled}
$diagLine
RECENT CLOSED TRADES (${trades.size} total, showing up to 20):
$sample
$memBlock
Return STRICT JSON only (concise Vietnamese):
{
  "summary_vi": "Nhận xét nhanh hiệu suất, tỷ lệ thắng/phí và điểm sáng",
  "root_cause_vi": "Nguyên nhân chính gây lỗ HOẶC lợi thế tạo lãi lớn nổi bật",
  "recommendation_vi": "Đề xuất chỉnh khung thời gian, chiến lược hoặc Maker fee",
  "suggestedInterval": null | "1m" | "5m" | "15m",
  "suggestedStrategies": ["TREND", "VWAP_REVERSION"] | null,
  "suggestedMaker": true | false | null,
  "learned_category": "WIN_PATTERN" | "MISTAKE" | "LESSON",
  "learned_rule_vi": "1 câu quy tắc ngắn gọn (rút từ sai lầm hoặc mẫu lãi tốt) để ghi nhớ dài hạn",
  "learned_rule_scope": "ALL:ALL" | "BTCUSDT:TREND" | "ETHUSDT:MEAN_REVERSION"
}
        """.trimIndent()
    }

    fun parsePostTradeAudit(json: JSONObject): AiPostTradeAudit {
        val interval = if (json.isNull("suggestedInterval")) null
        else json.optString("suggestedInterval").takeIf { it in setOf("1m", "5m", "15m") }

        val stratsArr = if (json.isNull("suggestedStrategies")) null else json.optJSONArray("suggestedStrategies")
        val strats = stratsArr?.let { arr ->
            buildSet {
                for (i in 0 until arr.length()) {
                    val raw = arr.optString(i).trim()
                    StrategyId.entries.firstOrNull {
                        it.name.equals(raw, true) || it.id.equals(raw, true)
                    }?.let(::add)
                }
            }.takeIf { it.isNotEmpty() }
        }
        val maker = if (json.isNull("suggestedMaker")) null else json.optBoolean("suggestedMaker")
        val rule = json.optString("learned_rule_vi", "").trim().takeIf { it.isNotBlank() && it != "null" }
        val scope = json.optString("learned_rule_scope", "").trim().takeIf { it.isNotBlank() && it != "null" }
        val cat = json.optString("learned_category", "").trim().uppercase().takeIf { it in setOf("WIN_PATTERN", "MISTAKE", "LESSON") }

        return AiPostTradeAudit(
            summaryVi = json.optString("summary_vi", ""),
            rootCauseVi = json.optString("root_cause_vi", ""),
            recommendationVi = json.optString("recommendation_vi", ""),
            suggestedInterval = interval,
            suggestedStrategies = strats,
            suggestedMaker = maker,
            learnedRuleVi = rule,
            learnedRuleScope = scope,
            learnedCategory = cat,
            generatedAtMs = System.currentTimeMillis()
        )
    }

    private fun fmt(v: Double): String = String.format(Locale.US, "%.2f", v)
}
