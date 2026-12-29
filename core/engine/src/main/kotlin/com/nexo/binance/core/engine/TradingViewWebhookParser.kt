package com.nexo.binance.core.engine

import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.core.model.WebhookSignal
import java.security.MessageDigest

/**
 * Pure Kotlin strict JSON parser & constant-time token validator for TradingView webhooks.
 * Avoids android/org.json dependencies so it is 100% JVM unit-testable.
 */
object TradingViewWebhookParser {
    private val FIELD_STR = """"([a-zA-Z0-9_]+)"\s*:\s*"([^"]*)"""".toRegex()
    private val FIELD_NUM = """"([a-zA-Z0-9_]+)"\s*:\s*(-?\d+(?:\.\d+)?)""".toRegex()
    private val SYMBOL_REGEX = """^[A-Z0-9]{4,16}$""".toRegex()

    fun parseAndValidate(rawJson: String, expectedToken: String = ""): Result<WebhookSignal> = runCatching {
        val trimmed = rawJson.trim()
        require(trimmed.startsWith("{") && trimmed.endsWith("}")) { "Payload phải là JSON object" }
        val strMap = FIELD_STR.findAll(trimmed).associate { it.groupValues[1] to it.groupValues[2].trim() }
        val numMap = FIELD_NUM.findAll(trimmed).associate { it.groupValues[1] to it.groupValues[2].toDoubleOrNull() }

        require(expectedToken.isNotBlank()) { "Chưa cấu hình webhook token" }
        val given = strMap["token"].orEmpty()
        val match = MessageDigest.isEqual(given.toByteArray(Charsets.UTF_8), expectedToken.toByteArray(Charsets.UTF_8))
        require(match) { "Sai webhook token" }

        val symbol = (strMap["symbol"] ?: strMap["ticker"].orEmpty()).uppercase().replace(".P", "")
        require(SYMBOL_REGEX.matches(symbol) && (symbol.endsWith("USDT") || symbol.endsWith("USDC"))) {
            "Symbol USDT/USDC không hợp lệ: $symbol"
        }

        val rawSide = (strMap["side"] ?: strMap["action"].orEmpty()).uppercase()
        val side = when (rawSide) {
            "BUY", "LONG" -> PositionSide.LONG
            "SELL", "SHORT" -> PositionSide.SHORT
            else -> error("side/action phải là LONG/SHORT/BUY/SELL")
        }

        val strat = strMap["strategy"]?.let { StrategyId.fromId(it) } ?: StrategyId.TREND
        val price = numMap["price"]?.takeIf { it > 0.0 }
        val slPct = numMap["slPct"]?.takeIf { it in 0.001..0.10 }
        val tpPct = numMap["tpPct"]?.takeIf { it in 0.002..0.30 }
        WebhookSignal(
            symbol = symbol,
            side = side,
            strategy = strat,
            priceHint = price,
            slPct = slPct,
            tpPct = tpPct,
            source = strMap["source"]?.ifBlank { "TradingView" } ?: "TradingView"
        )
    }
}
