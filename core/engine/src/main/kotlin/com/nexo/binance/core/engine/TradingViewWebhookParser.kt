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
    private val SYMBOL_REGEX = """^[A-Z0-9]{4,16}$""".toRegex()

    fun parseAndValidate(rawJson: String, expectedToken: String = ""): Result<WebhookSignal> = runCatching {
        val fields = parseTopLevelObject(rawJson.trim())
        val strMap = fields.mapNotNull { (k, v) -> (v as? String)?.let { k to it.trim() } }.toMap()
        val numMap = fields.mapNotNull { (k, v) -> (v as? Double)?.let { k to it } }.toMap()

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
        val price = numMap["price"]?.takeIf { it > 0.0 && it.isFinite() }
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

    private fun parseTopLevelObject(json: String): Map<String, Any?> {
        var idx = 0
        fun skipWs() {
            while (idx < json.length && json[idx].isWhitespace()) idx++
        }
        fun parseString(): String {
            require(idx < json.length && json[idx] == '"') { "JSON string không hợp lệ" }
            idx++
            val sb = StringBuilder()
            while (idx < json.length) {
                val c = json[idx++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        require(idx < json.length) { "Escape JSON không hoàn chỉnh" }
                        when (val esc = json[idx++]) {
                            '"', '\\', '/' -> sb.append(esc)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                require(idx + 4 <= json.length) { "Unicode escape JSON không hợp lệ" }
                                val code = json.substring(idx, idx + 4).toInt(16)
                                sb.append(code.toChar())
                                idx += 4
                            }
                            else -> error("Ký tự escape JSON không hỗ trợ: \\$esc")
                        }
                    }
                    else -> sb.append(c)
                }
            }
            error("Thiếu dấu đóng ngoặc kép trong JSON")
        }
        fun skipNested() {
            val open = json[idx++]
            val close = if (open == '{') '}' else ']'
            var depth = 1
            while (idx < json.length && depth > 0) {
                val c = json[idx]
                when (c) {
                    '"' -> parseString()
                    open -> { depth++; idx++ }
                    close -> { depth--; idx++ }
                    else -> idx++
                }
            }
            require(depth == 0) { "Object/array JSON không đóng đúng" }
        }
        fun parseNumber(): Double {
            val start = idx
            if (idx < json.length && json[idx] == '-') idx++
            while (idx < json.length && json[idx].isDigit()) idx++
            if (idx < json.length && json[idx] == '.') {
                idx++
                while (idx < json.length && json[idx].isDigit()) idx++
            }
            if (idx < json.length && (json[idx] == 'e' || json[idx] == 'E')) {
                idx++
                if (idx < json.length && (json[idx] == '+' || json[idx] == '-')) idx++
                while (idx < json.length && json[idx].isDigit()) idx++
            }
            return json.substring(start, idx).toDoubleOrNull() ?: error("Số JSON không hợp lệ")
        }
        fun parseValue(): Any? {
            skipWs()
            require(idx < json.length) { "Thiếu giá trị JSON" }
            return when (val c = json[idx]) {
                '"' -> parseString()
                '{', '[' -> { skipNested(); null }
                't' -> { require(json.startsWith("true", idx)); idx += 4; true }
                'f' -> { require(json.startsWith("false", idx)); idx += 5; false }
                'n' -> { require(json.startsWith("null", idx)); idx += 4; null }
                '-', in '0'..'9' -> parseNumber()
                else -> error("Token JSON không hợp lệ tại vị trí $idx: $c")
            }
        }

        skipWs()
        require(idx < json.length && json[idx] == '{') { "Payload phải là JSON object" }
        idx++
        val out = linkedMapOf<String, Any?>()
        skipWs()
        if (idx < json.length && json[idx] == '}') {
            idx++
            skipWs()
            require(idx == json.length) { "Dư ký tự sau JSON object" }
            return out
        }
        while (true) {
            skipWs()
            val key = parseString()
            require(key !in out) { "Trùng key JSON: $key" }
            skipWs()
            require(idx < json.length && json[idx] == ':') { "Thiếu ':' sau key JSON" }
            idx++
            out[key] = parseValue()
            skipWs()
            require(idx < json.length) { "Payload JSON bị cắt" }
            when (json[idx++]) {
                ',' -> continue
                '}' -> break
                else -> error("Thiếu ',' hoặc '}' trong JSON")
            }
        }
        skipWs()
        require(idx == json.length) { "Dư ký tự sau JSON object" }
        return out
    }
}
