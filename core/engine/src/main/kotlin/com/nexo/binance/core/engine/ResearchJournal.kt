package com.nexo.binance.core.engine

import com.nexo.binance.core.model.ClosedTradeRecord
import com.nexo.binance.core.model.SignalAuditRecord
import java.util.Locale

data class ResearchBucketStats(
    val dimension: String,
    val key: String,
    val trades: Int,
    val winRatePct: Double,
    val profitFactor: Double,
    val netPnl: Double,
    val sufficientSamples: Boolean
)

data class AiResearchDigest(
    val lookbackDays: Int,
    val totalTrades: Int,
    val minSamples: Int,
    val sufficientOverall: Boolean,
    val netPnl: Double,
    val winRatePct: Double,
    val profitFactor: Double,
    val buckets: List<ResearchBucketStats>,
    val warningsVi: List<String>
) {
    fun toSummaryTextVi(): String = buildString {
        appendLine("Báo cáo nghiên cứu ${lookbackDays} ngày: $totalTrades lệnh | WR ${fmt1(winRatePct)}% | PF ${fmt2(profitFactor)} | Net ${fmt2(netPnl)}")
        if (!sufficientOverall) {
            appendLine("Cảnh báo: Mới có $totalTrades/$minSamples lệnh — CHƯA ĐỦ MẪU để tối ưu tham số.")
        }
        buckets.filter { it.sufficientSamples }.take(6).forEach { b ->
            appendLine("• [${b.dimension}] ${b.key}: ${b.trades} lệnh | WR ${fmt1(b.winRatePct)}% | PF ${fmt2(b.profitFactor)} | Net ${fmt2(b.netPnl)}")
        }
    }.trim()

    private fun fmt1(v: Double) = String.format(Locale.US, "%.1f", v)
    private fun fmt2(v: Double) = String.format(Locale.US, "%.2f", v)
}

object ResearchJournal {
    fun exportSignalAuditCsv(records: List<SignalAuditRecord>): String = buildString {
        appendLine("timestamp_ms,symbol,side,strategy,regime,taken,reason,expected_price,fill_price,slippage_pct,fee_usdt,funding_usdt,mfe_pct,mae_pct,result_r,atr_pct,adx,rsi,cost_r,sl_pct,tp_pct,funding_rate,spread_pct,oi_change_pct,taker_ratio,ai_allowed,ai_latency_ms,ai_reason")
        for (r in records) {
            appendLine(
                listOf(
                    r.timestampMs,
                    csv(r.symbol),
                    csv(r.side?.id.orEmpty()),
                    csv(r.strategy?.id.orEmpty()),
                    csv(r.regime),
                    r.taken,
                    csv(r.reason),
                    num(r.expectedPrice),
                    num(r.fillPrice),
                    num(r.slippagePct),
                    num(r.feeUsdt),
                    num(r.fundingUsdt),
                    num(r.mfePct),
                    num(r.maePct),
                    optNum(r.resultR),
                    optNum(r.atrPct),
                    optNum(r.adx),
                    optNum(r.rsi),
                    optNum(r.costR),
                    optNum(r.slPct),
                    optNum(r.tpPct),
                    optNum(r.fundingRate),
                    optNum(r.spreadPct),
                    optNum(r.oiChangePct),
                    optNum(r.takerRatio),
                    r.aiAllowed?.toString().orEmpty(),
                    r.aiLatencyMs?.toString().orEmpty(),
                    csv(r.aiReason)
                ).joinToString(",")
            )
        }
    }

    fun buildWeeklyDigest(
        trades: List<ClosedTradeRecord>,
        nowMs: Long = System.currentTimeMillis(),
        lookbackDays: Int = 7,
        minSamples: Int = 30
    ): AiResearchDigest {
        val cutoff = nowMs - lookbackDays.coerceAtLeast(1) * 86_400_000L
        val window = trades.filter { it.closeTimeMs >= cutoff }
        val overall = computeStats("ALL", "ALL", window, minSamples)

        val buckets = buildList {
            window.groupBy { it.strategy.displayLabel }.forEach { (k, list) ->
                add(computeStats("Chiến lược", k, list, minSamples))
            }
            window.groupBy { it.symbol }.forEach { (k, list) ->
                add(computeStats("Cặp", k, list, minSamples))
            }
            window.groupBy { it.regime.ifBlank { "UNKNOWN" } }.forEach { (k, list) ->
                add(computeStats("Regime", k, list, minSamples))
            }
        }.sortedWith(compareByDescending<ResearchBucketStats> { it.sufficientSamples }.thenByDescending { it.trades })

        val warnings = buildList {
            if (window.size < minSamples) {
                add("Tổng mẫu $lookbackDays ngày chỉ có ${window.size}/$minSamples lệnh — chưa đủ ý nghĩa thống kê.")
            }
            val thinBuckets = buckets.count { !it.sufficientSamples }
            if (thinBuckets > 0) {
                add("$thinBuckets nhóm dữ liệu có < $minSamples lệnh nên chưa được xếp hạng tối ưu.")
            }
            if (overall.sufficientSamples && overall.profitFactor < 1.0) {
                add("Profit Factor tổng < 1.0 (${String.format(Locale.US, "%.2f", overall.profitFactor)}) trong $lookbackDays ngày qua.")
            }
        }

        return AiResearchDigest(
            lookbackDays = lookbackDays,
            totalTrades = window.size,
            minSamples = minSamples,
            sufficientOverall = window.size >= minSamples,
            netPnl = overall.netPnl,
            winRatePct = overall.winRatePct,
            profitFactor = overall.profitFactor,
            buckets = buckets,
            warningsVi = warnings
        )
    }

    private fun computeStats(
        dimension: String,
        key: String,
        list: List<ClosedTradeRecord>,
        minSamples: Int
    ): ResearchBucketStats {
        if (list.isEmpty()) {
            return ResearchBucketStats(dimension, key, 0, 0.0, 0.0, 0.0, false)
        }
        val wins = list.count { it.netPnl > 0.0 }
        val grossWin = list.filter { it.netPnl > 0.0 }.sumOf { it.netPnl }
        val grossLoss = list.filter { it.netPnl < 0.0 }.sumOf { -it.netPnl }
        val net = list.sumOf { it.netPnl }
        val pf = when {
            grossLoss > 1e-9 -> grossWin / grossLoss
            grossWin > 0.0 -> 99.9
            else -> 0.0
        }
        return ResearchBucketStats(
            dimension = dimension,
            key = key,
            trades = list.size,
            winRatePct = wins.toDouble() / list.size * 100.0,
            profitFactor = pf,
            netPnl = net,
            sufficientSamples = list.size >= minSamples
        )
    }

    private fun csv(raw: String): String {
        val clean = raw.replace("\"", "\"\"").replace("\n", " ").replace("\r", " ")
        return if (',' in clean || '"' in clean) "\"$clean\"" else clean
    }

    private fun num(v: Double): String = if (v.isNaN() || v.isInfinite()) "" else String.format(Locale.US, "%.6f", v)
    private fun optNum(v: Double?): String = if (v == null || v.isNaN() || v.isInfinite()) "" else String.format(Locale.US, "%.6f", v)
}
