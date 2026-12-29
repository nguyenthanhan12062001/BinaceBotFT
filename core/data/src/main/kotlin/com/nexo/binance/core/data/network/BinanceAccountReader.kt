package com.nexo.binance.core.data.network

import com.nexo.binance.core.model.ExchangeAccountOverview
import com.nexo.binance.core.model.ExchangePositionSnapshot
import com.nexo.binance.core.model.PositionSide
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import kotlin.math.abs

/**
 * Parses and fetches live Binance USD-M account wallet/uPnL overview and
 * all active exchange positions (including pre-existing or out-of-watchlist pairs)
 * together with real exchange SL/TP order coverage.
 */
object BinanceAccountReader {

    fun parseAccountOverview(rawJson: String): ExchangeAccountOverview? = runCatching {
        val obj = JSONObject(rawJson)
        val totalEquity = obj.optString("totalMarginBalance").toDoubleOrNull() ?: return@runCatching null
        val wallet = obj.optString("totalWalletBalance").toDoubleOrNull()
        val uPnl = obj.optString("totalUnrealizedProfit").toDoubleOrNull()
        val resolvedWallet = wallet ?: (totalEquity - (uPnl ?: 0.0))
        val resolvedUpnl = uPnl ?: (totalEquity - resolvedWallet)
        ExchangeAccountOverview(
            totalEquityUsdt = totalEquity,
            walletBalanceUsdt = resolvedWallet,
            unrealizedPnlUsdt = resolvedUpnl
        )
    }.getOrNull()

    fun parsePositionsMap(rawJson: String): Map<Pair<String, PositionSide>, Pair<BigDecimal, BigDecimal>> {
        val arr = JSONArray(rawJson)
        val out = linkedMapOf<Pair<String, PositionSide>, Pair<BigDecimal, BigDecimal>>()
        for (i in 0 until arr.length()) {
            val p = arr.getJSONObject(i)
            val sym = p.optString("symbol").trim().uppercase()
            if (sym.isEmpty()) continue
            val rawAmt = p.optString("positionAmt").toBigDecimalOrNull() ?: continue
            val amt = rawAmt.abs()
            if (amt <= BigDecimal.ZERO) continue
            val side = resolvePositionSide(p.optString("positionSide"), rawAmt) ?: continue
            val entry = p.optString("entryPrice").toBigDecimalOrNull() ?: BigDecimal.ZERO
            out[sym to side] = amt to entry
        }
        return out
    }

    fun parsePositionSnapshots(rawJson: String): List<ExchangePositionSnapshot> {
        val arr = JSONArray(rawJson)
        val out = mutableListOf<ExchangePositionSnapshot>()
        for (i in 0 until arr.length()) {
            val p = arr.getJSONObject(i)
            val sym = p.optString("symbol").trim().uppercase()
            if (sym.isEmpty()) continue
            val rawAmt = p.optString("positionAmt").toBigDecimalOrNull() ?: continue
            if (rawAmt.abs() <= BigDecimal.ZERO) continue
            val side = resolvePositionSide(p.optString("positionSide"), rawAmt) ?: continue
            val qty = abs(rawAmt.toDouble())
            val entry = p.optString("entryPrice").toDoubleOrNull() ?: 0.0
            val mark = p.optString("markPrice").toDoubleOrNull() ?: entry
            val uPnl = p.optString("unRealizedProfit").toDoubleOrNull() ?: 0.0
            val lev = p.optString("leverage").toIntOrNull()?.coerceAtLeast(1) ?: 1
            val liq = p.optString("liquidationPrice").toDoubleOrNull() ?: 0.0
            val marginType = p.optString("marginType", "isolated")
            val isolatedWallet = p.optString("isolatedMargin").toDoubleOrNull()
                ?: p.optString("isolatedWallet").toDoubleOrNull()
                ?: if (lev > 0) (qty * mark) / lev else 0.0
            val notionalMargin = if (marginType.equals("isolated", true) && isolatedWallet > 0.0) {
                isolatedWallet
            } else {
                (qty * entry) / lev.coerceAtLeast(1)
            }
            out += ExchangePositionSnapshot(
                symbol = sym,
                side = side,
                qty = qty,
                entryPrice = entry,
                markPrice = mark,
                unrealizedPnl = uPnl,
                leverage = lev,
                marginUsdt = notionalMargin,
                liquidationPrice = liq,
                isolated = !marginType.equals("cross", true)
            )
        }
        return out
    }

    internal fun resolvePositionSide(rawPosSide: String, rawAmt: BigDecimal): PositionSide? =
        when (rawPosSide.trim().uppercase()) {
            "LONG" -> PositionSide.LONG
            "SHORT" -> PositionSide.SHORT
            "BOTH", "" -> when {
                rawAmt > BigDecimal.ZERO -> PositionSide.LONG
                rawAmt < BigDecimal.ZERO -> PositionSide.SHORT
                else -> null
            }
            else -> null
        }

    suspend fun fetchAccountOverview(client: BinanceFuturesClient): ExchangeAccountOverview? = try {
        val raw = client.executeSigned("GET", "/fapi/v2/account", emptyMap())
        parseAccountOverview(raw)
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
        null
    }

    suspend fun fetchExchangePositionSnapshots(client: BinanceFuturesClient): List<ExchangePositionSnapshot> = try {
        val raw = client.executeSigned("GET", "/fapi/v2/positionRisk", emptyMap())
        val base = parsePositionSnapshots(raw)
        if (base.isEmpty()) return emptyList()

        val algoRaw = runCatching { client.executeSigned("GET", "/fapi/v1/openAlgoOrders", emptyMap()) }.getOrNull()
        val openRaw = runCatching { client.executeSigned("GET", "/fapi/v1/openOrders", emptyMap()) }.getOrNull()
        val algoArr = algoRaw?.let { text ->
            runCatching {
                if (text.trimStart().startsWith("[")) JSONArray(text)
                else JSONObject(text).optJSONArray("orders") ?: JSONArray()
            }.getOrNull()
        } ?: JSONArray()
        val openArr = openRaw?.let { runCatching { JSONArray(it) }.getOrNull() } ?: JSONArray()

        base.map { pos ->
            val closeSide = if (pos.side == PositionSide.LONG) "SELL" else "BUY"
            var hasSl = false
            var hasTp = false
            var count = 0

            for (i in 0 until algoArr.length()) {
                val o = algoArr.optJSONObject(i) ?: continue
                if (!o.optString("symbol").equals(pos.symbol, true)) continue
                val pSide = o.optString("positionSide")
                if (pSide.isNotEmpty() && pSide != "BOTH" && pSide != pos.side.id) continue
                val type = o.optString("orderType").ifEmpty { o.optString("type") }.uppercase()
                count++
                if ("STOP" in type && "TAKE_PROFIT" !in type) hasSl = true
                if ("TAKE_PROFIT" in type) hasTp = true
            }
            for (i in 0 until openArr.length()) {
                val o = openArr.optJSONObject(i) ?: continue
                if (!o.optString("symbol").equals(pos.symbol, true)) continue
                val pSide = o.optString("positionSide")
                if (pSide.isNotEmpty() && pSide != "BOTH" && pSide != pos.side.id) continue
                val oSide = o.optString("side")
                val type = o.optString("type").uppercase()
                if (oSide == closeSide || "STOP" in type || "TAKE_PROFIT" in type) {
                    count++
                    if ("STOP" in type && "TAKE_PROFIT" !in type) hasSl = true
                    if ("TAKE_PROFIT" in type || (type == "LIMIT" && oSide == closeSide)) hasTp = true
                }
            }
            pos.copy(hasStopLoss = hasSl, hasTakeProfit = hasTp, openOrdersCount = count)
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
        emptyList()
    }
}
