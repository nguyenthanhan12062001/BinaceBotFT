package com.nexo.binance.core.data.local

import android.content.Context
import com.nexo.binance.core.model.BotMode
import com.nexo.binance.core.model.EngineState
import com.nexo.binance.core.model.ExitPlan
import com.nexo.binance.core.model.PaperStoreState
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.PositionSlot
import com.nexo.binance.core.model.ProtectionOrder
import com.nexo.binance.core.model.SlotStatus
import com.nexo.binance.core.model.StrategyId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.math.BigDecimal

/**
 * Atomic JSON state persistence mirroring core/state_manager.py (`state_v7_<mode>.json`).
 * Writes to temp file + fsync + atomic rename so crash never corrupts active slots.
 */
class AtomicStateStore(private val context: Context) {

    private fun fileFor(mode: BotMode): File = File(context.filesDir, "state_v7_${mode.id}.json")

    suspend fun load(mode: BotMode, defaultBalance: BigDecimal): EngineState = withContext(Dispatchers.IO) {
        val file = fileFor(mode)
        if (!file.exists()) {
            return@withContext EngineState(
                mode = mode,
                dayStartEquity = if (mode == BotMode.PAPER) defaultBalance else BigDecimal.ZERO,
                peakEquity = if (mode == BotMode.PAPER) defaultBalance else BigDecimal.ZERO,
                equityBaselineInitialized = (mode == BotMode.PAPER),
                paperState = PaperStoreState(realizedBalance = defaultBalance)
            )
        }
        runCatching {
            val root = JSONObject(file.readText(Charsets.UTF_8))
            val slotsJson = root.optJSONObject("slots") ?: JSONObject()
            val slots = mutableMapOf<String, PositionSlot>()
            for (k in slotsJson.keys()) {
                val o = slotsJson.getJSONObject(k)
                val p = o.getJSONObject("plan")
                slots[k] = PositionSlot(
                    key = k,
                    symbol = o.getString("symbol"),
                    side = PositionSide.valueOf(o.getString("side")),
                    status = SlotStatus.fromId(o.getString("status")),
                    strategy = StrategyId.fromId(o.getString("strategy")),
                    consensusCount = o.optInt("consensusCount", 1),
                    totalStrategies = o.optInt("totalStrategies", 1),
                    clientOrderId = o.getString("cid"),
                    openTimeMs = o.getLong("ms"),
                    closeClientOrderId = o.optString("closeCid").takeIf { it.isNotEmpty() },
                    closeTimeMs = if (o.has("closeMs")) o.getLong("closeMs") else null,
                    goneTimeMs = if (o.has("goneMs")) o.getLong("goneMs") else null,
                    closeReason = o.optString("reason").takeIf { it.isNotEmpty() },
                    qty = BigDecimal(o.optString("qty", "0")),
                    entryPrice = BigDecimal(o.optString("entry", "0")),
                    markPrice = BigDecimal(o.optString("mark", o.optString("entry", "0"))),
                    plan = ExitPlan(
                        slPct = p.getDouble("sl"),
                        tpPct = p.getDouble("tp"),
                        breakevenMoved = p.optBoolean("be", false),
                        breakevenConfirmed = p.optBoolean("beConfirmed", false),
                        partialTpTaken = p.optBoolean("pt", false),
                        scaledStep = p.optInt("scaledStep", 0),
                        trailingAnchorPrice = p.optDouble("trailAnchor", 0.0),
                        pyramidCount = p.optInt("pyramidCount", 0),
                        dcaCount = p.optInt("dcaCount", 0),
                        mfePct = p.optDouble("mfePct", 0.0),
                        maePct = p.optDouble("maePct", 0.0)
                    ),
                    riskUsdt = BigDecimal(o.optString("risk", "0")),
                    marginUsdt = BigDecimal(o.optString("margin", "0")),
                    riskMult = BigDecimal(o.optString("riskMult", "1")),
                    stopPrice = o.optString("stop").takeIf { it.isNotEmpty() }?.let { BigDecimal(it) },
                    targetPrice = o.optString("target").takeIf { it.isNotEmpty() }?.let { BigDecimal(it) },
                    regime = o.optString("regime", ""),
                    invalidationThesisVi = o.optString("invalidationThesis", ""),
                    lastDcaTimeMs = o.optLong("lastDcaMs", 0L)
                )
            }

            val paperObj = root.optJSONObject("paper")
            val paper = if (paperObj != null) decodePaper(paperObj, defaultBalance) else PaperStoreState(defaultBalance)

            val symCd = mutableMapOf<String, Long>()
            root.optJSONObject("symbolCooldowns")?.let { o -> for (k in o.keys()) symCd[k] = o.getLong(k) }
            val stratCd = mutableMapOf<String, Long>()
            root.optJSONObject("strategyCooldowns")?.let { o -> for (k in o.keys()) stratCd[k] = o.getLong(k) }
            val symLoss = mutableMapOf<String, Int>()
            root.optJSONObject("symbolLossStreaks")?.let { o -> for (k in o.keys()) symLoss[k] = o.getInt(k) }
            val stratLoss = mutableMapOf<String, Int>()
            root.optJSONObject("strategyLossStreaks")?.let { o -> for (k in o.keys()) stratLoss[k] = o.getInt(k) }
            val closedEq = mutableListOf<Double>()
            root.optJSONArray("closedTradeEquities")?.let { arr ->
                for (i in 0 until arr.length()) closedEq += arr.optDouble(i)
            }

            EngineState(
                schemaVersion = root.optInt("schemaVersion", 2),
                mode = mode,
                dayUtc = root.optString("day", ""),
                weekUtc = root.optString("week", ""),
                dayStartEquity = BigDecimal(root.optString("dayStart", defaultBalance.toPlainString())),
                weekStartEquity = BigDecimal(root.optString("weekStart", "0")),
                peakEquity = BigDecimal(root.optString("peak", defaultBalance.toPlainString())),
                equityBaselineInitialized = root.optBoolean("baselineInit", mode == BotMode.PAPER),
                tradesToday = root.optInt("tradesToday", 0),
                consecutiveLosses = root.optInt("losses", 0),
                cooldownUntilMs = root.optLong("cooldownUntilMs", 0L),
                symbolCooldowns = symCd,
                strategyCooldowns = stratCd,
                symbolLossStreaks = symLoss,
                strategyLossStreaks = stratLoss,
                haltReason = root.optString("halt").takeIf { it.isNotEmpty() },
                corruptedStateBackup = root.optString("corruptedBackup").takeIf { it.isNotEmpty() },
                lastHeartbeatMs = root.optLong("lastHeartbeatMs", 0L),
                closedTradeEquities = closedEq,
                slots = slots,
                paperState = paper
            )
        }.getOrElse { exc ->
            // P0-14: NEVER silently wipe corrupted state. Preserve file & boot in HALT state.
            val backupName = "${file.name}.corrupt.${System.currentTimeMillis()}"
            val backupFile = File(context.filesDir, backupName)
            runCatching { file.copyTo(backupFile, overwrite = true) }
            android.util.Log.e("AtomicStateStore", "Corrupt state file backed up to $backupName", exc)
            EngineState(
                mode = mode,
                dayStartEquity = if (mode == BotMode.PAPER) defaultBalance else BigDecimal.ZERO,
                peakEquity = if (mode == BotMode.PAPER) defaultBalance else BigDecimal.ZERO,
                equityBaselineInitialized = (mode == BotMode.PAPER),
                haltReason = "File trạng thái bị lỗi ($backupName) — đã sao lưu và tạm dừng an toàn",
                corruptedStateBackup = backupName,
                paperState = PaperStoreState(realizedBalance = defaultBalance)
            )
        }
    }

    suspend fun save(state: EngineState) = withContext(Dispatchers.IO) {
        val target = fileFor(state.mode)
        val tmp = File(context.filesDir, ".v7-state-${state.mode.id}.tmp")

        val root = JSONObject().apply {
            put("schemaVersion", state.schemaVersion)
            put("day", state.dayUtc)
            put("week", state.weekUtc)
            put("dayStart", state.dayStartEquity.toPlainString())
            put("weekStart", state.weekStartEquity.toPlainString())
            put("peak", state.peakEquity.toPlainString())
            put("baselineInit", state.equityBaselineInitialized)
            put("tradesToday", state.tradesToday)
            put("losses", state.consecutiveLosses)
            put("cooldownUntilMs", state.cooldownUntilMs)
            put("lastHeartbeatMs", state.lastHeartbeatMs)
            state.haltReason?.let { put("halt", it) }
            state.corruptedStateBackup?.let { put("corruptedBackup", it) }
            put("symbolCooldowns", JSONObject(state.symbolCooldowns))
            put("strategyCooldowns", JSONObject(state.strategyCooldowns))
            put("symbolLossStreaks", JSONObject(state.symbolLossStreaks))
            put("strategyLossStreaks", JSONObject(state.strategyLossStreaks))
            put("closedTradeEquities", JSONArray(state.closedTradeEquities))

            val slotsJson = JSONObject()
            for ((k, s) in state.slots) {
                slotsJson.put(
                    k,
                    JSONObject().apply {
                        put("symbol", s.symbol)
                        put("side", s.side.id)
                        put("status", s.status.id)
                        put("strategy", s.strategy.id)
                        put("consensusCount", s.consensusCount)
                        put("totalStrategies", s.totalStrategies)
                        put("cid", s.clientOrderId)
                        put("ms", s.openTimeMs)
                        s.closeClientOrderId?.let { put("closeCid", it) }
                        s.closeTimeMs?.let { put("closeMs", it) }
                        s.goneTimeMs?.let { put("goneMs", it) }
                        s.closeReason?.let { put("reason", it) }
                        put("qty", s.qty.toPlainString())
                        put("entry", s.entryPrice.toPlainString())
                        put("mark", s.markPrice.toPlainString())
                        put("risk", s.riskUsdt.toPlainString())
                        put("margin", s.marginUsdt.toPlainString())
                        put("riskMult", s.riskMult.toPlainString())
                        s.stopPrice?.let { put("stop", it.toPlainString()) }
                        s.targetPrice?.let { put("target", it.toPlainString()) }
                        put("regime", s.regime)
                        if (s.invalidationThesisVi.isNotBlank()) put("invalidationThesis", s.invalidationThesisVi)
                        if (s.lastDcaTimeMs > 0L) put("lastDcaMs", s.lastDcaTimeMs)
                        put("plan", JSONObject().apply {
                            put("sl", s.plan.slPct)
                            put("tp", s.plan.tpPct)
                            put("be", s.plan.breakevenMoved)
                            put("beConfirmed", s.plan.breakevenConfirmed)
                            put("pt", s.plan.partialTpTaken)
                            put("scaledStep", s.plan.scaledStep)
                            put("trailAnchor", s.plan.trailingAnchorPrice)
                            put("pyramidCount", s.plan.pyramidCount)
                            put("dcaCount", s.plan.dcaCount)
                            put("mfePct", s.plan.mfePct)
                            put("maePct", s.plan.maePct)
                        })
                    }
                )
            }
            put("slots", slotsJson)
            put("paper", encodePaper(state.paperState))
        }

        tmp.outputStream().use { fos ->
            fos.write(root.toString(2).toByteArray(Charsets.UTF_8))
            fos.flush()
            fos.fd.sync()
        }
        if (!tmp.renameTo(target)) {
            target.writeBytes(tmp.readBytes())
            tmp.delete()
        }
    }

    private fun encodePaper(p: PaperStoreState): JSONObject = JSONObject().apply {
        put("balance", p.realizedBalance.toPlainString())
        put("positions", JSONObject().apply {
            for ((k, v) in p.positions) {
                put(k, JSONArray().apply { put(v.first.toPlainString()); put(v.second.toPlainString()) })
            }
        })
        put("orders", JSONObject(p.ordersByCid))
        put("results", JSONObject().apply { for ((k, v) in p.resultsByCid) put(k, v.toPlainString()) })
        put("cidBySlot", JSONObject(p.cidBySlot))
        put("entryFeeByCid", JSONObject().apply { for ((k, v) in p.entryFeeByCid) put(k, v.toPlainString()) })
        put("totalFeeByCid", JSONObject().apply { for ((k, v) in p.totalFeeByCid) put(k, v.toPlainString()) })
        put("exitPriceByCid", JSONObject().apply { for ((k, v) in p.exitPriceByCid) put(k, v.toPlainString()) })
        put("protections", JSONObject().apply {
            for ((k, o) in p.protections) {
                put(k, JSONObject().apply {
                    put("id", o.id)
                    put("symbol", o.symbol)
                    put("side", o.side.id)
                    put("type", o.type)
                    put("trigger", o.triggerPrice.toPlainString())
                    put("cid", o.clientAlgoId)
                    put("ts", o.createdAtMs)
                    put("qty", o.qty.toPlainString())
                })
            }
        })
    }

    private fun decodePaper(o: JSONObject, fallback: BigDecimal): PaperStoreState {
        val posMap = mutableMapOf<String, Pair<BigDecimal, BigDecimal>>()
        o.optJSONObject("positions")?.let { po ->
            for (k in po.keys()) {
                val arr = po.getJSONArray(k)
                posMap[k] = BigDecimal(arr.getString(0)) to BigDecimal(arr.getString(1))
            }
        }
        val orders = mutableMapOf<String, String>()
        o.optJSONObject("orders")?.let { oo -> for (k in oo.keys()) orders[k] = oo.getString(k) }
        val results = mutableMapOf<String, BigDecimal>()
        o.optJSONObject("results")?.let { ro -> for (k in ro.keys()) results[k] = BigDecimal(ro.getString(k)) }
        val cids = mutableMapOf<String, String>()
        o.optJSONObject("cidBySlot")?.let { co -> for (k in co.keys()) cids[k] = co.getString(k) }
        val fees = mutableMapOf<String, BigDecimal>()
        o.optJSONObject("entryFeeByCid")?.let { fo -> for (k in fo.keys()) fees[k] = BigDecimal(fo.getString(k)) }
        val totalFees = mutableMapOf<String, BigDecimal>()
        o.optJSONObject("totalFeeByCid")?.let { fo -> for (k in fo.keys()) totalFees[k] = BigDecimal(fo.getString(k)) }
        val exitPrices = mutableMapOf<String, BigDecimal>()
        o.optJSONObject("exitPriceByCid")?.let { eo -> for (k in eo.keys()) exitPrices[k] = BigDecimal(eo.getString(k)) }
        val prots = mutableMapOf<String, ProtectionOrder>()
        o.optJSONObject("protections")?.let { pr ->
            for (k in pr.keys()) {
                val p = pr.getJSONObject(k)
                prots[k] = ProtectionOrder(
                    id = p.getString("id"),
                    symbol = p.getString("symbol"),
                    side = PositionSide.valueOf(p.getString("side")),
                    type = p.getString("type"),
                    triggerPrice = BigDecimal(p.getString("trigger")),
                    clientAlgoId = p.getString("cid"),
                    createdAtMs = p.optLong("ts", 0L),
                    qty = p.optString("qty", "0").toBigDecimalOrNull() ?: BigDecimal.ZERO
                )
            }
        }
        return PaperStoreState(
            realizedBalance = BigDecimal(o.optString("balance", fallback.toPlainString())),
            positions = posMap,
            ordersByCid = orders,
            resultsByCid = results,
            cidBySlot = cids,
            entryFeeByCid = fees,
            totalFeeByCid = totalFees,
            exitPriceByCid = exitPrices,
            protections = prots
        )
    }
}
