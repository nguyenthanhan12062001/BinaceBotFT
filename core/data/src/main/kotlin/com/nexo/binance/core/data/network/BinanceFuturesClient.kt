package com.nexo.binance.core.data.network

import com.nexo.binance.core.engine.ExchangeClient
import com.nexo.binance.core.engine.ExchangeException
import com.nexo.binance.core.engine.HedgeModeParams
import com.nexo.binance.core.engine.OrderStatusInfo
import com.nexo.binance.core.engine.TradeFillSummary
import com.nexo.binance.core.model.BotMode
import com.nexo.binance.core.model.Candle
import com.nexo.binance.core.model.ExchangeFilter
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.ProtectionOrder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

data class BinanceTimeSync(
    val offsetMs: Long,
    val latencyMs: Long
)

/**
 * Direct Binance USD-M Futures REST client supporting Live & Testnet,
 * Hedge Mode, Algo Conditional Orders, server time sync (-1021 protection),
 * and safe 429/418 backoff (never auto-retrying ambiguous market entries).
 */
class BinanceFuturesClient(
    private val mode: BotMode,
    private val apiKey: String = "",
    private val apiSecret: String = "",
    private val symbols: List<String> = listOf("BTCUSDT", "ETHUSDT"),
    private val leverage: Int = 2,
    private val httpClient: OkHttpClient = defaultClient(),
    private val leverageProvider: () -> Int = { leverage },
    private val useDemoTestnet: Boolean = true,
    private val onWarning: (String) -> Unit = {}
) : ExchangeClient {

    private val baseUrl: String = when (mode) {
        BotMode.TESTNET -> if (useDemoTestnet) "https://demo-fapi.binance.com" else "https://testnet.binancefuture.com"
        BotMode.LIVE, BotMode.PAPER -> "https://fapi.binance.com"
    }

    @Volatile private var timeOffsetMs: Long = 0L
    @Volatile private var hedgeModeState: Boolean = true
    override val isHedgeMode: Boolean get() = hedgeModeState
    @Volatile var lastLatencyMs: Long = 0L
        private set

    fun currentOffsetMs(): Long = timeOffsetMs
    internal fun botMode(): BotMode = mode
    internal fun restBaseUrl(): String = baseUrl
    internal fun usesDemoTestnet(): Boolean = useDemoTestnet
    internal fun hasCredentials(): Boolean = apiKey.isNotBlank() && apiSecret.isNotBlank()
    internal fun apiKeyValue(): String = apiKey

    suspend fun syncServerTime(): BinanceTimeSync = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        val body = executePublic("/fapi/v1/time", emptyMap())
        val end = System.currentTimeMillis()
        val serverTime = JSONObject(body).getLong("serverTime")
        val latency = (end - start).coerceAtLeast(1L)
        val offset = serverTime - ((start + end) / 2L)
        timeOffsetMs = offset
        lastLatencyMs = latency
        BinanceTimeSync(offsetMs = offset, latencyMs = latency)
    }

    suspend fun fetchExchangeFilters(targetSymbols: List<String>): Map<String, ExchangeFilter> =
        withContext(Dispatchers.IO) {
            val root = JSONObject(executePublic("/fapi/v1/exchangeInfo", emptyMap()))
            val arr = root.getJSONArray("symbols")
            val wanted = targetSymbols.toSet()
            val out = mutableMapOf<String, ExchangeFilter>()
            for (i in 0 until arr.length()) {
                val item = arr.getJSONObject(i)
                val sym = item.getString("symbol")
                if (sym !in wanted) continue
                val filters = item.getJSONArray("filters")
                var lot: JSONObject? = null
                var marketLot: JSONObject? = null
                var priceFilter: JSONObject? = null
                var minNotional: JSONObject? = null
                for (j in 0 until filters.length()) {
                    val f = filters.getJSONObject(j)
                    when (f.getString("filterType")) {
                        "LOT_SIZE" -> lot = f
                        "MARKET_LOT_SIZE" -> marketLot = f
                        "PRICE_FILTER" -> priceFilter = f
                        "MIN_NOTIONAL" -> minNotional = f
                    }
                }
                val activeLot = marketLot ?: lot ?: continue
                val pf = priceFilter ?: continue
                out[sym] = ExchangeFilter(
                    symbol = sym,
                    stepSize = BigDecimal(activeLot.getString("stepSize")),
                    minQty = BigDecimal(activeLot.getString("minQty")),
                    maxQty = BigDecimal(activeLot.getString("maxQty")),
                    tickSize = BigDecimal(pf.getString("tickSize")),
                    minNotional = BigDecimal(minNotional?.optString("notional", "0") ?: "0")
                )
            }
            out
        }

    suspend fun fetchKlines(
        symbol: String,
        interval: String,
        limit: Int = 180,
        startTimeMs: Long? = null,
        endTimeMs: Long? = null,
        dropForming: Boolean = true
    ): List<Candle> = withContext(Dispatchers.IO) {
        val params = linkedMapOf(
            "symbol" to symbol,
            "interval" to interval,
            "limit" to limit.toString()
        )
        startTimeMs?.let { params["startTime"] = it.toString() }
        endTimeMs?.let { params["endTime"] = it.toString() }
        val raw = executePublic("/fapi/v1/klines", params)
        val arr = JSONArray(raw)
        val parsed = ArrayList<Candle>(arr.length())
        for (i in 0 until arr.length()) {
            val row = arr.getJSONArray(i)
            parsed += Candle(
                openTimeMs = row.getLong(0),
                open = row.getString(1).toDouble(),
                high = row.getString(2).toDouble(),
                low = row.getString(3).toDouble(),
                close = row.getString(4).toDouble(),
                volume = row.getString(5).toDouble(),
                closeTimeMs = row.getLong(6)
            )
        }
        if (dropForming && parsed.size > 1) parsed.dropLast(1) else parsed
    }

    suspend fun testConnection(): Result<String> = runCatching {
        val sync = syncServerTime()
        if (mode == BotMode.PAPER || apiKey.isBlank() || apiSecret.isBlank()) {
            "Public OK • ${sync.latencyMs}ms • offset ${sync.offsetMs}ms"
        } else {
            val eq = equityBalance()
            "Signed OK • Equity ${eq.setScale(2, java.math.RoundingMode.HALF_UP)} USDT • ${sync.latencyMs}ms"
        }
    }.onFailure { if (it is CancellationException) throw it }

    override suspend fun setup() {
        syncServerTime()
        val modeJson = JSONObject(executeSigned("GET", "/fapi/v1/positionSide/dual", emptyMap()))
        var dual = modeJson.optBoolean("dualSidePosition", false)
        if (!dual) {
            try {
                executeSigned("POST", "/fapi/v1/positionSide/dual", mapOf("dualSidePosition" to "true"))
                dual = true
            } catch (exc: ExchangeException.Rejected) {
                when (exc.code) {
                    -4059 -> dual = true
                    -4067, -4068 -> dual = false
                    else -> throw exc
                }
            }
        }
        hedgeModeState = dual
        setupSymbols(symbols)
    }

    override suspend fun refreshPositionMode(): Boolean {
        val modeJson = JSONObject(executeSigned("GET", "/fapi/v1/positionSide/dual", emptyMap()))
        val dual = modeJson.optBoolean("dualSidePosition", false)
        hedgeModeState = dual
        return dual
    }

    suspend fun setupSymbols(targetSymbols: List<String>) {
        val targetLeverage = leverageProvider().coerceIn(1, 20)
        val busy = runCatching { positions().keys.map { it.first }.toSet() }.getOrDefault(emptySet())
        for (sym in targetSymbols) {
            if (sym in busy) continue
            runCatching {
                executeSigned("POST", "/fapi/v1/leverage", mapOf("symbol" to sym, "leverage" to targetLeverage.toString()))
            }.onFailure { exc ->
                if (exc is CancellationException) throw exc
                onWarning("Không đặt được đòn bẩy ${targetLeverage}x cho $sym: ${exc.message}")
            }
            try {
                executeSigned("POST", "/fapi/v1/marginType", mapOf("symbol" to sym, "marginType" to "ISOLATED"))
            } catch (exc: ExchangeException.Rejected) {
                if (exc.code != -4046) {
                    onWarning("CẢNH BÁO: Không chuyển được $sym sang ISOLATED margin (${exc.message}) — kiểm tra sàn ngay!")
                }
            } catch (exc: CancellationException) {
                throw exc
            } catch (exc: Exception) {
                onWarning("CẢNH BÁO: Lỗi đổi margin $sym sang ISOLATED (${exc.message}) — có thể đang ở CROSS!")
            }
        }
    }

    override suspend fun price(symbol: String): BigDecimal = withContext(Dispatchers.IO) {
        val raw = executePublic("/fapi/v1/ticker/price", mapOf("symbol" to symbol))
        BigDecimal(JSONObject(raw).getString("price"))
    }

    suspend fun fetchFundingInfo(symbol: String): Pair<Double?, Long?> = withContext(Dispatchers.IO) {
        runCatching {
            val raw = executePublic("/fapi/v1/premiumIndex", mapOf("symbol" to symbol))
            val obj = JSONObject(raw)
            val rate = obj.optString("lastFundingRate").takeIf { it.isNotBlank() }?.toDoubleOrNull()
            val nextTs = obj.optLong("nextFundingTime", 0L).takeIf { it > 0L }
            rate to nextTs
        }.onFailure { if (it is CancellationException) throw it }.getOrDefault(null to null)
    }

    suspend fun fetchFundingRate(symbol: String): Double? = fetchFundingInfo(symbol).first

    data class BookTickerQuote(
        val bid: Double,
        val ask: Double,
        val spreadPct: Double,
        val bidQty: Double?,
        val askQty: Double?
    )

    suspend fun fetchBookTickerQuote(symbol: String): BookTickerQuote? = withContext(Dispatchers.IO) {
        runCatching {
            val raw = executePublic("/fapi/v1/ticker/bookTicker", mapOf("symbol" to symbol))
            val obj = JSONObject(raw)
            val bid = obj.optString("bidPrice").toDoubleOrNull() ?: return@runCatching null
            val ask = obj.optString("askPrice").toDoubleOrNull() ?: return@runCatching null
            val bidQty = obj.optString("bidQty").toDoubleOrNull()
            val askQty = obj.optString("askQty").toDoubleOrNull()
            val mid = (bid + ask) / 2.0
            if (mid > 0.0 && ask >= bid) {
                BookTickerQuote(bid, ask, (ask - bid) / mid, bidQty, askQty)
            } else null
        }.onFailure { if (it is CancellationException) throw it }.getOrNull()
    }

    suspend fun fetchBookSpread(symbol: String): Double? = fetchBookTickerQuote(symbol)?.spreadPct

    override suspend fun equityBalance(): BigDecimal {
        val raw = executeSigned("GET", "/fapi/v2/account", emptyMap())
        val obj = JSONObject(raw)
        if (!obj.has("totalMarginBalance") || obj.isNull("totalMarginBalance")) {
            throw IllegalStateException("Binance response missing totalMarginBalance")
        }
        val equity = BigDecimal(obj.getString("totalMarginBalance"))
        if (equity <= BigDecimal.ZERO) {
            throw IllegalStateException("Invalid account equity: $equity")
        }
        return equity
    }

    override suspend fun positions(): Map<Pair<String, PositionSide>, Pair<BigDecimal, BigDecimal>> {
        val raw = executeSigned("GET", "/fapi/v2/positionRisk", emptyMap())
        return BinanceAccountReader.parsePositionsMap(raw)
    }

    override suspend fun market(
        symbol: String,
        side: PositionSide,
        qty: BigDecimal,
        clientOrderId: String,
        close: Boolean
    ) {
        val rawParams = if (close) {
            HedgeModeParams.reduceParams(symbol, side, qty, clientOrderId)
        } else {
            HedgeModeParams.entryParams(symbol, side, qty, clientOrderId)
        }
        executeSigned("POST", "/fapi/v1/order", adaptParams(rawParams, isReduce = close), allowRateRetry = false)
    }

    override suspend fun bestBidAsk(symbol: String): Pair<BigDecimal, BigDecimal>? = withContext(Dispatchers.IO) {
        runCatching {
            val raw = executePublic("/fapi/v1/ticker/bookTicker", mapOf("symbol" to symbol))
            val obj = JSONObject(raw)
            val bid = BigDecimal(obj.getString("bidPrice"))
            val ask = BigDecimal(obj.getString("askPrice"))
            if (bid > BigDecimal.ZERO && ask >= bid) bid to ask else null
        }.onFailure { if (it is CancellationException) throw it }.getOrNull()
    }

    override val supportsMakerLimitTp: Boolean get() = true

    override suspend fun placeLimitTp(
        symbol: String,
        side: PositionSide,
        qty: BigDecimal,
        price: BigDecimal,
        clientOrderId: String
    ): String {
        val params = adaptParams(HedgeModeParams.limitTpParams(symbol, side, qty, price, clientOrderId), isReduce = true)
        val raw = executeSigned("POST", "/fapi/v1/order", params, allowRateRetry = false)
        return runCatching { JSONObject(raw).optString("status", "NEW") }.getOrDefault("NEW")
    }

    override suspend fun limitMakerEntry(
        symbol: String,
        side: PositionSide,
        qty: BigDecimal,
        price: BigDecimal,
        clientOrderId: String
    ): String {
        val params = adaptParams(HedgeModeParams.limitMakerEntryParams(symbol, side, qty, price, clientOrderId))
        val raw = executeSigned("POST", "/fapi/v1/order", params, allowRateRetry = false)
        return runCatching { JSONObject(raw).optString("status", "NEW") }.getOrDefault("NEW")
    }

    override suspend fun orderStatus(symbol: String, clientOrderId: String): String? =
        orderStatusInfo(symbol, clientOrderId)?.status

    override suspend fun orderStatusInfo(symbol: String, clientOrderId: String): OrderStatusInfo? = try {
        val raw = executeSigned(
            "GET",
            "/fapi/v1/order",
            mapOf("symbol" to symbol, "origClientOrderId" to clientOrderId)
        )
        val obj = JSONObject(raw)
        OrderStatusInfo(
            status = obj.getString("status"),
            executedQty = obj.optString("executedQty", "0").toBigDecimalOrNull() ?: BigDecimal.ZERO,
            avgPrice = obj.optString("avgPrice", "0").toBigDecimalOrNull() ?: BigDecimal.ZERO
        )
    } catch (exc: ExchangeException.Rejected) {
        if (exc.code == -2013) null else throw exc
    }

    override suspend fun protections(symbol: String, side: PositionSide): List<ProtectionOrder> {
        val raw = executeSigned("GET", "/fapi/v1/openAlgoOrders", mapOf("symbol" to symbol))
        val arr = if (raw.trimStart().startsWith("[")) JSONArray(raw) else {
            JSONObject(raw).optJSONArray("orders") ?: JSONArray()
        }
        val out = mutableListOf<ProtectionOrder>()
        val closeSide = if (side == PositionSide.LONG) "SELL" else "BUY"
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val cid = o.optString("clientAlgoId", "")
            val pSide = o.optString("positionSide")
            val sideMatches = pSide == side.id || (!isHedgeMode && (pSide == "BOTH" || pSide.isEmpty()) && o.optString("side") == closeSide)
            val triggerRaw = o.optString("triggerPrice").ifEmpty { o.optString("stopPrice", "0") }
            if (sideMatches && cid.startsWith(PREFIX)) {
                out += ProtectionOrder(
                    id = o.get("algoId").toString(),
                    symbol = symbol,
                    side = side,
                    type = o.optString("orderType").ifEmpty { o.optString("type") },
                    triggerPrice = triggerRaw.toBigDecimalOrNull() ?: BigDecimal.ZERO,
                    clientAlgoId = cid,
                    createdAtMs = o.optLong("createTime", 0L),
                    qty = o.optString("quantity", "0").toBigDecimalOrNull() ?: BigDecimal.ZERO
                )
            }
        }
        runCatching {
            val openRaw = executeSigned("GET", "/fapi/v1/openOrders", mapOf("symbol" to symbol))
            val openArr = JSONArray(openRaw)
            for (i in 0 until openArr.length()) {
                val o = openArr.getJSONObject(i)
                val cid = o.optString("clientOrderId", "")
                val pSide = o.optString("positionSide")
                val sideMatches = pSide == side.id || (!isHedgeMode && (pSide == "BOTH" || pSide.isEmpty()))
                if (o.optString("type") == "LIMIT" && sideMatches &&
                    o.optString("side") == closeSide && cid.startsWith(PREFIX)
                ) {
                    val limitPx = o.optString("price", "0").toBigDecimalOrNull() ?: BigDecimal.ZERO
                    out += ProtectionOrder(
                        id = "LIMIT:${o.get("orderId")}",
                        symbol = symbol, side = side, type = "LIMIT",
                        triggerPrice = limitPx,
                        clientAlgoId = cid, createdAtMs = o.optLong("time", 0L),
                        qty = o.optString("origQty", "0").toBigDecimalOrNull() ?: BigDecimal.ZERO
                    )
                }
            }
        }.onFailure { exc ->
            if (exc is CancellationException) throw exc
            onWarning("Không tải được danh sách lệnh LIMIT TP đang mở cho $symbol: ${exc.message}")
        }
        return out
    }

    override suspend fun protect(
        symbol: String,
        side: PositionSide,
        orderType: String,
        triggerPrice: BigDecimal,
        clientAlgoId: String
    ) {
        val params = adaptParams(HedgeModeParams.protectionParams(symbol, side, orderType, triggerPrice, clientAlgoId), isReduce = true)
        executeSigned("POST", "/fapi/v1/algoOrder", params)
    }

    override suspend fun protectWithQty(
        symbol: String,
        side: PositionSide,
        orderType: String,
        triggerPrice: BigDecimal,
        qty: BigDecimal,
        clientAlgoId: String
    ) {
        if (qty <= BigDecimal.ZERO) {
            protect(symbol, side, orderType, triggerPrice, clientAlgoId)
            return
        }
        val params = HedgeModeParams.qtyProtectionParams(
            symbol = symbol,
            side = side,
            orderType = orderType,
            triggerPrice = triggerPrice,
            qty = qty,
            clientAlgoId = clientAlgoId,
            hedgeMode = isHedgeMode
        )
        executeSigned("POST", "/fapi/v1/algoOrder", params)
    }

    override suspend fun cancelProtection(symbol: String, orderId: String) {
        if (orderId.startsWith("LIMIT:")) {
            executeSigned("DELETE", "/fapi/v1/order", mapOf("symbol" to symbol, "orderId" to orderId.removePrefix("LIMIT:")))
        } else {
            executeSigned("DELETE", "/fapi/v1/algoOrder", mapOf("symbol" to symbol, "algoId" to orderId))
        }
    }

    override suspend fun cancelOrder(symbol: String, clientOrderId: String) {
        executeSigned(
            "DELETE",
            "/fapi/v1/order",
            mapOf("symbol" to symbol, "origClientOrderId" to clientOrderId)
        )
    }

    @Volatile private var lastBnbUsdtPrice: BigDecimal? = null

    override suspend fun tradeResult(
        symbol: String,
        side: PositionSide,
        clientOrderId: String,
        sinceMs: Long
    ): TradeFillSummary? {
        val now = System.currentTimeMillis() + timeOffsetMs
        val entryOrder = runCatching {
            val rawOrder = executeSigned("GET", "/fapi/v1/order", mapOf("symbol" to symbol, "origClientOrderId" to clientOrderId))
            JSONObject(rawOrder)
        }.getOrNull()
        val entryOrderId = entryOrder?.optLong("orderId", -1L)?.takeIf { it > 0L }
        val entryTimeMs = entryOrder?.optLong("time", -1L)?.takeIf { it > 0L } ?: sinceMs
        val entryExecQty = entryOrder?.optString("executedQty")?.toBigDecimalOrNull()?.takeIf { it > BigDecimal.ZERO }

        val windowMs = 6L * 86_400_000L // Strictly < 7 days per Binance userTrades limit (2.4)
        var cursor = (entryTimeMs - 500L).coerceAtLeast(0L)
        val closeSide = if (side == PositionSide.LONG) "SELL" else "BUY"
        var sawClose = false
        var net = BigDecimal.ZERO
        var feeTotal = BigDecimal.ZERO
        var exitPx = BigDecimal.ZERO
        var exitNotionalSum = BigDecimal.ZERO
        var closedQtySum = BigDecimal.ZERO
        var openQtySum = BigDecimal.ZERO
        val seenIds = mutableSetOf<Long>()

        while (cursor <= now) {
            val end = minOf(now, cursor + windowMs)
            val raw = executeSigned(
                "GET",
                "/fapi/v1/userTrades",
                mapOf("symbol" to symbol, "startTime" to cursor.toString(), "endTime" to end.toString(), "limit" to "1000")
            )
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val t = arr.getJSONObject(i)
                val tid = t.optLong("id", -1L)
                if (tid >= 0L && !seenIds.add(tid)) continue
                val tTime = t.optLong("time", 0L)
                val tOrderId = t.optLong("orderId", -1L)
                if (entryOrderId != null && tOrderId in 1L until entryOrderId && tTime < entryTimeMs) continue
                val pSide = t.optString("positionSide")
                if (pSide != side.id && !(!isHedgeMode && (pSide == "BOTH" || pSide.isEmpty()))) continue
                val tQty = t.optString("qty", "0").toBigDecimalOrNull() ?: BigDecimal.ZERO
                val tPx = t.optString("price", "0").toBigDecimalOrNull() ?: BigDecimal.ZERO
                val isCloseFill = t.optString("side") == closeSide
                if (isCloseFill) {
                    val qtyCap = if (openQtySum > BigDecimal.ZERO) openQtySum else entryExecQty
                    if (qtyCap != null && closedQtySum >= qtyCap && openQtySum > BigDecimal.ZERO) continue
                    sawClose = true
                    closedQtySum += tQty
                    exitNotionalSum += tPx * tQty
                    exitPx = tPx
                } else {
                    if (entryOrderId != null && tOrderId != entryOrderId && tTime < entryTimeMs) continue
                    openQtySum += tQty
                }
                var fee = t.optString("commission", "0").toBigDecimalOrNull() ?: BigDecimal.ZERO
                if (t.optString("commissionAsset") == "BNB") {
                    val bnbPx = runCatching { price("BNBUSDT") }
                        .onSuccess { lastBnbUsdtPrice = it }
                        .getOrNull() ?: lastBnbUsdtPrice
                    if (bnbPx == null) {
                        onWarning("Không lấy được giá BNBUSDT để quy đổi phí lệnh $symbol — tạm tính 0")
                    }
                    fee *= (bnbPx ?: BigDecimal.ZERO)
                }
                feeTotal += fee
                net += (t.optString("realizedPnl", "0").toBigDecimalOrNull() ?: BigDecimal.ZERO) - fee
            }
            if (end >= now) break
            cursor = end + 1L
        }
        if (closedQtySum > BigDecimal.ZERO && exitNotionalSum > BigDecimal.ZERO) {
            exitPx = exitNotionalSum.divide(closedQtySum, 10, RoundingMode.HALF_UP)
        }

        // 2.4: Include realized FUNDING_FEE income during position lifetime.
        var fundingFee = BigDecimal.ZERO
        runCatching {
            val rawInc = executeSigned(
                "GET",
                "/fapi/v1/income",
                mapOf(
                    "symbol" to symbol,
                    "incomeType" to "FUNDING_FEE",
                    "startTime" to entryTimeMs.toString(),
                    "endTime" to now.toString(),
                    "limit" to "1000"
                )
            )
            val incArr = JSONArray(rawInc)
            for (i in 0 until incArr.length()) {
                val item = incArr.getJSONObject(i)
                val ts = item.optLong("time", entryTimeMs)
                if (ts in entryTimeMs..now) {
                    fundingFee += item.optString("income", "0").toBigDecimalOrNull() ?: BigDecimal.ZERO
                }
            }
        }.onFailure { exc ->
            if (exc is CancellationException) throw exc
            onWarning("Không tải được phí funding cho $symbol: ${exc.message}")
        }
        net += fundingFee
        return if (sawClose) TradeFillSummary(net, feeTotal, exitPx, fundingFee) else null
    }

    internal suspend fun executePublic(path: String, params: Map<String, String>): String =
        withContext(Dispatchers.IO) {
            val urlBuilder = (baseUrl + path).toHttpUrl().newBuilder()
            params.forEach { (k, v) -> urlBuilder.addQueryParameter(k, v) }
            val builtUrl = urlBuilder.build()
            executeWithBackoff(allowRetry = true) { Request.Builder().url(builtUrl).get().build() }
        }

    internal suspend fun executeSigned(
        method: String,
        path: String,
        params: Map<String, String>,
        allowRateRetry: Boolean = true
    ): String = withContext(Dispatchers.IO) {
        if (mode == BotMode.PAPER) {
            throw ExchangeException.Rejected("Signed Binance calls are blocked in PAPER mode")
        }
        if (apiKey.isBlank() || apiSecret.isBlank()) {
            throw ExchangeException.Rejected("Missing Binance API key/secret")
        }
        executeWithBackoff(allowRetry = allowRateRetry) {
            // Re-sign with a fresh timestamp on every retry attempt to avoid -1021 recvWindow drift.
            val queryMap = LinkedHashMap<String, String>(params)
            queryMap["recvWindow"] = "5000"
            queryMap["timestamp"] = (System.currentTimeMillis() + timeOffsetMs).toString()

            val queryString = queryMap.entries.joinToString("&") { (k, v) ->
                "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
            }
            val signature = hmacSha256(queryString, apiSecret)
            val fullQuery = "$queryString&signature=$signature"
            val url = "$baseUrl$path?$fullQuery"

            val builder = Request.Builder()
                .url(url)
                .header("X-MBX-APIKEY", apiKey)
            when (method) {
                "POST" -> builder.post("".toRequestBody("application/x-www-form-urlencoded".toMediaType())).build()
                "DELETE" -> builder.delete().build()
                else -> builder.get().build()
            }
        }
    }

    private suspend fun executeWithBackoff(allowRetry: Boolean, buildRequest: () -> Request): String {
        val maxAttempts = if (allowRetry) 3 else 1
        var delayMs = 800L
        var lastError: Throwable? = null
        for (attempt in 1..maxAttempts) {
            val req = buildRequest()
            val t0 = System.currentTimeMillis()
            try {
                httpClient.newCall(req).execute().use { resp ->
                    lastLatencyMs = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                    val body = resp.body?.string().orEmpty()
                    if (resp.isSuccessful) return body

                    if ((resp.code == 429 || resp.code == 418) && attempt < maxAttempts) {
                        delay(delayMs)
                        delayMs *= 2
                        continue
                    }

                    val code = runCatching { JSONObject(body).optInt("code", 0) }.getOrDefault(0).takeIf { it != 0 }
                    val msg = runCatching { JSONObject(body).optString("msg", body) }.getOrDefault(body)
                    // P0-4: HTTP 408 timeout, -1007 timeout, and 503 unknown error MUST be Ambiguous (reconcile, never resend).
                    if (resp.code == 408 || resp.code == 503 || code == -1007 || (code == -1000 && msg.contains("unknown", true))) {
                        throw ExchangeException.Ambiguous("Binance HTTP ${resp.code} [$code]: $msg", code = code)
                    }
                    if (code != null && code in REJECT_CODES) {
                        throw ExchangeException.Rejected("Binance [$code]: $msg", code = code)
                    }
                    if (resp.code in 400..499) {
                        throw ExchangeException.Rejected("Binance HTTP ${resp.code}: $msg", code = code)
                    }
                    throw ExchangeException.Ambiguous("Binance HTTP ${resp.code}: $msg", code = code)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ExchangeException.Rejected) {
                throw e
            } catch (e: Exception) {
                lastError = e
                if (attempt >= maxAttempts) throw ExchangeException.Ambiguous(e.message ?: "Network error", cause = e)
                delay(delayMs)
                delayMs *= 2
            }
        }
        throw ExchangeException.Ambiguous(lastError?.message ?: "Request failed", cause = lastError)
    }

    private fun adaptParams(params: Map<String, String>, isReduce: Boolean = false): Map<String, String> {
        if (isHedgeMode) return params
        val out = LinkedHashMap<String, String>(params)
        out["positionSide"] = "BOTH"
        if (isReduce && out["closePosition"] != "true") out["reduceOnly"] = "true"
        return out
    }

    private fun hmacSha256(data: String, secret: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(data.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val PREFIX = "FVB7"
        private val REJECT_CODES = setOf(
            -1013, -1102, -1106, -1111, -1116, -2013, -2019, -2021, -2022, -4003, -4046, -4059, -4061, -4067, -4068, -4130, -4164, -5022
        )

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .build()
    }
}
