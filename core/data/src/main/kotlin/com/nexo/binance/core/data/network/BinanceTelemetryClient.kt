package com.nexo.binance.core.data.network

import com.nexo.binance.core.model.OrderflowSnapshot
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal

data class AccountCommissionRates(
    val symbol: String,
    val makerRate: BigDecimal,
    val takerRate: BigDecimal
)

data class QuantRuleStatus(
    val isLocked: Boolean,
    val warningMessage: String?
)

data class LeverageBracketCheck(
    val symbol: String,
    val maxLeverage: Int,
    val maxNotionalUsd: Double
)

/**
 * Fetches Binance USD-M derivatives intelligence (OI, taker buy/sell ratio,
 * top-trader long/short ratio, 7d funding avg) and signed account guardrails
 * (commission rates, UFR quantitative trading rules, leverage brackets).
 */
class BinanceTelemetryClient(
    private val restClient: BinanceFuturesClient
) {
    suspend fun fetchOrderflow(symbol: String, period: String = "15m"): OrderflowSnapshot {
        val safePeriod = period.takeIf { it in VALID_PERIODS } ?: "15m"
        val oiChangePct = runCatching {
            val raw = restClient.executePublic(
                "/futures/data/openInterestHist",
                mapOf("symbol" to symbol, "period" to safePeriod, "limit" to "2")
            )
            val arr = JSONArray(raw)
            if (arr.length() >= 2) {
                val prev = arr.getJSONObject(0).optString("sumOpenInterestValue").toDoubleOrNull() ?: 0.0
                val last = arr.getJSONObject(arr.length() - 1).optString("sumOpenInterestValue").toDoubleOrNull() ?: 0.0
                if (prev > 0.0) (last - prev) / prev * 100.0 else null
            } else null
        }.onFailure { if (it is CancellationException) throw it }.getOrNull()

        val takerRatio = runCatching {
            val raw = restClient.executePublic(
                "/futures/data/takerlongshortRatio",
                mapOf("symbol" to symbol, "period" to safePeriod, "limit" to "1")
            )
            val arr = JSONArray(raw)
            if (arr.length() > 0) arr.getJSONObject(arr.length() - 1).optString("buySellRatio").toDoubleOrNull() else null
        }.onFailure { if (it is CancellationException) throw it }.getOrNull()

        val topTraderLongRatio = runCatching {
            val raw = restClient.executePublic(
                "/futures/data/topLongShortPositionRatio",
                mapOf("symbol" to symbol, "period" to safePeriod, "limit" to "1")
            )
            val arr = JSONArray(raw)
            if (arr.length() > 0) {
                val obj = arr.getJSONObject(arr.length() - 1)
                val longAcc = obj.optString("longAccount").toDoubleOrNull()?.takeIf { it in 0.0..1.0 }
                if (longAcc != null) {
                    longAcc
                } else {
                    val lsr = obj.optString("longShortRatio").toDoubleOrNull()
                    if (lsr != null && lsr > 0.0) lsr / (1.0 + lsr) else null
                }
            } else null
        }.onFailure { if (it is CancellationException) throw it }.getOrNull()

        val fundingAvg7d = runCatching {
            val raw = restClient.executePublic(
                "/fapi/v1/fundingRate",
                mapOf("symbol" to symbol, "limit" to "21")
            )
            val arr = JSONArray(raw)
            val vals = (0 until arr.length()).mapNotNull { i ->
                arr.getJSONObject(i).optString("fundingRate").toDoubleOrNull()
            }
            if (vals.isNotEmpty()) vals.average() else null
        }.onFailure { if (it is CancellationException) throw it }.getOrNull()

        return OrderflowSnapshot(
            symbol = symbol,
            oiChangePct = oiChangePct,
            takerBuySellRatio = takerRatio,
            topTraderLongRatio = topTraderLongRatio,
            fundingAvg7d = fundingAvg7d,
            updatedAtMs = System.currentTimeMillis()
        )
    }

    suspend fun fetchCommissionRate(symbol: String): AccountCommissionRates? {
        if (!restClient.hasCredentials()) return null
        return runCatching {
            val raw = restClient.executeSigned("GET", "/fapi/v1/commissionRate", mapOf("symbol" to symbol))
            val obj = JSONObject(raw)
            val maker = BigDecimal(obj.getString("makerCommissionRate"))
            val taker = BigDecimal(obj.getString("takerCommissionRate"))
            AccountCommissionRates(symbol = symbol, makerRate = maker, takerRate = taker)
        }.onFailure { if (it is CancellationException) throw it }.getOrNull()
    }

    suspend fun fetchQuantitativeRules(symbol: String? = null): QuantRuleStatus? {
        if (!restClient.hasCredentials()) return null
        return runCatching {
            val params = if (!symbol.isNullOrBlank()) mapOf("symbol" to symbol) else emptyMap()
            val raw = restClient.executeSigned("GET", "/fapi/v1/apiTradingStatus", params)
            val obj = JSONObject(raw)
            val indicators = obj.optJSONObject("indicators") ?: return@runCatching QuantRuleStatus(false, null)
            val flagged = mutableListOf<String>()
            var locked = false
            val keys = indicators.keys()
            while (keys.hasNext()) {
                val sym = keys.next()
                val arr = indicators.optJSONArray(sym) ?: continue
                for (i in 0 until arr.length()) {
                    val ind = arr.optJSONObject(i) ?: continue
                    val isLockedNow = ind.optBoolean("isLocked", false)
                    val valNum = ind.optDouble("value", 0.0)
                    val trigger = ind.optDouble("triggerValue", Double.MAX_VALUE)
                    val type = ind.optString("indicator", "RULE")
                    if (isLockedNow) {
                        locked = true
                        flagged += "$sym:$type LOCKED"
                    } else if (trigger > 0.0 && trigger < Double.MAX_VALUE && valNum >= trigger * 0.8) {
                        flagged += "$sym:$type ${(valNum / trigger * 100).toInt()}%"
                    }
                }
            }
            QuantRuleStatus(
                isLocked = locked,
                warningMessage = flagged.take(3).joinToString(", ").takeIf { it.isNotBlank() }
            )
        }.onFailure { if (it is CancellationException) throw it }.getOrNull()
    }

    suspend fun fetchLeverageBrackets(symbol: String): LeverageBracketCheck? {
        if (!restClient.hasCredentials()) return null
        return runCatching {
            val raw = restClient.executeSigned("GET", "/fapi/v1/leverageBracket", mapOf("symbol" to symbol))
            val arr = if (raw.trimStart().startsWith("[")) JSONArray(raw) else JSONArray().put(JSONObject(raw))
            if (arr.length() == 0) return@runCatching null
            val first = arr.getJSONObject(0)
            val brackets = first.optJSONArray("brackets") ?: return@runCatching null
            if (brackets.length() == 0) return@runCatching null
            val top = brackets.getJSONObject(0)
            LeverageBracketCheck(
                symbol = symbol,
                maxLeverage = top.optInt("initialLeverage", 1),
                maxNotionalUsd = top.optDouble("notionalCap", 0.0)
            )
        }.onFailure { if (it is CancellationException) throw it }.getOrNull()
    }

    suspend fun fetchFundingHistory(symbol: String, startTimeMs: Long, endTimeMs: Long): List<Pair<Long, Double>> =
        runCatching {
            val raw = restClient.executePublic(
                "/fapi/v1/fundingRate",
                mapOf(
                    "symbol" to symbol,
                    "startTime" to startTimeMs.toString(),
                    "endTime" to endTimeMs.toString(),
                    "limit" to "1000"
                )
            )
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val obj = arr.getJSONObject(i)
                val ts = obj.optLong("fundingTime", 0L)
                val rate = obj.optString("fundingRate").toDoubleOrNull()
                if (ts > 0L && rate != null) ts to rate else null
            }
        }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList())

    suspend fun fetchLiquidationPrices(): Map<String, java.math.BigDecimal> {
        if (!restClient.hasCredentials()) return emptyMap()
        return runCatching {
            val raw = restClient.executeSigned("GET", "/fapi/v2/positionRisk", emptyMap())
            val arr = JSONArray(raw)
            val out = mutableMapOf<String, java.math.BigDecimal>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val amt = obj.optString("positionAmt").toDoubleOrNull() ?: 0.0
                if (kotlin.math.abs(amt) <= 0.0) continue
                val sym = obj.optString("symbol")
                val liq = obj.optString("liquidationPrice").toBigDecimalOrNull()
                if (sym.isNotBlank() && liq != null && liq > java.math.BigDecimal.ZERO) {
                    out[sym] = liq
                }
            }
            out
        }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyMap())
    }

    companion object {
        private val VALID_PERIODS = setOf("5m", "15m", "30m", "1h", "2h", "4h")
    }
}
