package com.nexo.binance.core.data.network

import com.nexo.binance.core.common.DecimalMath
import com.nexo.binance.core.engine.AnalyticsCalculator
import com.nexo.binance.core.engine.SizingUtils
import com.nexo.binance.core.model.AiRegimeProposal
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.ClosedTradeRecord
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.PositionSlot
import com.nexo.binance.core.model.SymbolMarketSnapshot
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * HTML card and interactive keyboard builder for BotFT Telegram notifications & commands.
 */
object TelegramCardFormatter {
    private val dateTimeFmt = SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.getDefault())
    private val dayKeyFmt = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())

    fun escapeHtml(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")

    private fun fmtLocalTime(ms: Long): String = synchronized(dateTimeFmt) { dateTimeFmt.format(Date(ms)) }
    private fun fmtDayKey(ms: Long): String = synchronized(dayKeyFmt) { dayKeyFmt.format(Date(ms)) }

    fun positionActionButtons(slotKey: String): List<List<Pair<String, String>>> = listOf(
        listOf(
            "🛡 Dời BE" to "be:$slotKey",
            "✂️ Chốt 50%" to "pt:$slotKey",
            "🚨 Đóng lệnh" to "cl:$slotKey"
        )
    )

    fun multiPositionActionButtons(openSlots: List<PositionSlot>): List<List<Pair<String, String>>> =
        openSlots.take(4).map { slot ->
            val shortSym = slot.symbol.removeSuffix("USDT").removeSuffix("USDC").take(6)
            listOf(
                "🛡 $shortSym BE" to "be:${slot.key}",
                "✂️ $shortSym 50%" to "pt:${slot.key}",
                "🚨 $shortSym Đóng" to "cl:${slot.key}"
            )
        }

    fun tunerActionButtons(cardId: String): List<List<Pair<String, String>>> = listOf(
        listOf(
            "✅ Áp dụng ngay" to "ta:$cardId",
            "❌ Giữ nguyên" to "tr:$cardId"
        )
    )

    fun diagnosticActionButtons(fixLabelVi: String, fixToken: String): List<List<Pair<String, String>>> = listOf(
        listOf(
            "🛠 $fixLabelVi" to fixToken,
            "❌ Bỏ qua" to "df:ignore"
        )
    )

    fun formatEntryCard(slot: PositionSlot, cfg: BotConfig, nowMs: Long = System.currentTimeMillis()): String {
        val sideIcon = if (slot.side == PositionSide.LONG) "🟢" else "🔴"
        val entry = slot.entryPrice.toDouble()
        val sl = slot.stopPrice?.toDouble()
        val tp = slot.targetPrice?.toDouble()
        val slPct = if (entry > 0.0 && sl != null && sl > 0.0) abs(entry - sl) / entry * 100.0 else slot.plan.slPct * 100.0
        val tpPct = if (entry > 0.0 && tp != null && tp > 0.0) abs(tp - entry) / entry * 100.0 else slot.plan.tpPct * 100.0
        val rr = if (slPct > 0.0) tpPct / slPct else 0.0
        val convStr = slot.convictionScore?.let { "$it/100" } ?: "-"
        val regimeStr = escapeHtml(slot.regime.ifBlank { "ADAPTIVE" })
        val aiNote = slot.aiEntryNote.ifBlank { "Tín hiệu đạt chuẩn" }

        return buildString {
            appendLine("$sideIcon <b>MỞ LỆNH ${slot.side.id} • ${escapeHtml(slot.symbol)}</b> [<code>${slot.strategy.shortCode}</code>]")
            appendLine("━━━━━━━━━━━━━━━━━━")
            appendLine("• <b>Giá vào:</b> <code>${DecimalMath.formatPrice(entry)}</code> | <b>KL:</b> <code>${DecimalMath.formatQty(slot.qty)}</code> (${cfg.leverage}x)")
            appendLine("• <b>SL:</b> <code>${sl?.let(DecimalMath::formatPrice) ?: "-"}</code> (-${fmt2(slPct)}%) | <b>TP:</b> <code>${tp?.let(DecimalMath::formatPrice) ?: "-"}</code> (+${fmt2(tpPct)}%)")
            appendLine("• <b>Rủi ro:</b> <code>${DecimalMath.formatPlain(slot.riskUsdt)} USDT</code> (<b>R:R 1:${fmt2(rr)}</b>)")
            appendLine("• <b>Ngữ cảnh:</b> <code>$regimeStr</code> • Conviction <code>$convStr</code>")
            appendLine("• <b>AI / Bộ lọc:</b> <code>${DecimalMath.formatPlain(slot.riskMult)}x</code> — ${escapeHtml(aiNote)}")
            append("🕒 ${fmtLocalTime(nowMs)}")
        }.trimEnd()
    }

    fun formatCloseCard(
        rec: ClosedTradeRecord,
        todayTrades: List<ClosedTradeRecord>,
        equity: Double,
        leverage: Int = 1
    ): String {
        val headerTag = when {
            rec.netPnl > 0.005 -> "✅ <b>ĐÓNG LỆNH (LÃI)"
            rec.netPnl < -0.005 -> "❌ <b>ĐÓNG LỆNH (LỖ)"
            else -> "⚪ <b>ĐÓNG LỆNH (HÒA)"
        }
        val dir = if (rec.side == PositionSide.LONG) 1.0 else -1.0
        val movePct = if (rec.entryPrice > 0.0 && rec.exitPrice > 0.0) {
            ((rec.exitPrice / rec.entryPrice) - 1.0) * dir * 100.0
        } else 0.0
        val notional = rec.entryPrice * rec.qty
        val estMargin = if (leverage > 0 && notional > 0.0) notional / leverage.toDouble() else 0.0
        val roePct = if (estMargin > 0.0) (rec.netPnl / estMargin) * 100.0 else 0.0
        val estRisk = if (rec.slPct > 0.0 && notional > 0.0) {
            notional * rec.slPct
        } else 0.0
        val rMultStr = if (estRisk > 0.0) String.format(Locale.US, "%+.2fR", rec.netPnl / estRisk) else "-"
        val totalFees = rec.feeUsdt + rec.fundingUsdt
        val holdMinutes = ((rec.closeTimeMs - rec.openTimeMs).coerceAtLeast(0L) / 60_000L)

        val todayKey = fmtDayKey(rec.closeTimeMs)
        val todayFiltered = todayTrades.filter { fmtDayKey(it.closeTimeMs) == todayKey }
        val todayList = if (todayFiltered.any { it.id == rec.id }) todayFiltered else todayFiltered + rec
        val todayNet = todayList.sumOf { it.netPnl }
        val wins = todayList.count { it.netPnl > 0.005 }
        val losses = todayList.count { it.netPnl <= 0.005 }

        return buildString {
            appendLine("$headerTag • ${escapeHtml(rec.symbol)} ${rec.side.id}</b> [<code>${rec.strategy.shortCode}</code>]")
            appendLine("━━━━━━━━━━━━━━━━━━")
            appendLine("• <b>Vào → Ra:</b> <code>${DecimalMath.formatPrice(rec.entryPrice)}</code> → <code>${if (rec.exitPrice > 0) DecimalMath.formatPrice(rec.exitPrice) else "-"}</code> (<b>${DecimalMath.formatPct(movePct, signed = true)}</b>)")
            appendLine("• <b>Lãi ròng:</b> <b>${DecimalMath.formatUsdt(rec.netPnl, signed = true)} USDT</b> (<code>$rMultStr</code> | ROE ${DecimalMath.formatPct(roePct, signed = true)})")
            appendLine("• <b>Phí + Funding:</b> <code>-${fmt2(totalFees)} USDT</code> | <b>Giữ:</b> ${holdMinutes} phút")
            appendLine("• <b>MFE / MAE:</b> <code>+${fmt2(rec.mfePct)}%</code> / <code>-${fmt2(rec.maePct)}%</code> | <b>Lý do:</b> <code>${escapeHtml(rec.exitReason)}</code>")
            appendLine("📊 <b>Hôm nay:</b> ${DecimalMath.formatUsdt(todayNet, signed = true)} USDT (${wins}W / ${losses}L • Equity: ${fmt2(equity)} $)")
            append("🕒 ${fmtLocalTime(rec.closeTimeMs)}")
        }.trimEnd()
    }

    fun formatSilentDigest(
        nowMs: Long,
        windowLabel: String,
        statusLabel: String,
        wsConnected: Boolean,
        equity: Double,
        openSlots: List<PositionSlot>,
        snapshots: List<SymbolMarketSnapshot>,
        cfg: BotConfig,
        skipSummary: String,
        todayTrades: List<ClosedTradeRecord>
    ): String {
        val topSnap = snapshots.firstOrNull { it.symbol == "BTCUSDT" } ?: snapshots.firstOrNull()
        val feeFloorPct = SizingUtils.minAtrForFee(cfg) * 100.0
        val todayNet = todayTrades.sumOf { it.netPnl }
        val icon = if (openSlots.isEmpty() && todayTrades.isEmpty()) "🌙" else "📡"

        return buildString {
            appendLine("$icon <b>BÁO CÁO ĐỊNH KỲ ($windowLabel)</b>")
            appendLine("━━━━━━━━━━━━━━━━━━")
            appendLine("• <b>Trạng thái:</b> <code>${escapeHtml(statusLabel)}</code> (${if (wsConnected) "WS OK" else "WS Fallback"}) • Equity: <code>${fmt2(equity)} $</code>")
            appendLine("• <b>Hôm nay:</b> ${todayTrades.size} lệnh (${DecimalMath.formatUsdt(todayNet, signed = true)} $) | <b>Đang mở:</b> ${openSlots.size} vị thế")
            if (topSnap != null) {
                val atrPct = (topSnap.atrPct ?: 0.0) * 100.0
                appendLine("• <b>Thị trường:</b> ${escapeHtml(topSnap.symbol)} <code>${escapeHtml(topSnap.atrRegimeLabel)}</code> (ATR ${fmt2(atrPct)}% vs sàn phí ${fmt2(feeFloorPct)}%)")
            }
            if (openSlots.isNotEmpty()) {
                openSlots.take(4).forEach { slot ->
                    appendLine("  └ <code>${slot.symbol} ${slot.side.id}</code> uPnL: <b>${DecimalMath.formatUsdt(slot.unrealizedPnl.toDouble(), signed = true)} $</b> (${DecimalMath.formatPct(slot.unrealizedPnlPct, signed = true)})")
                }
            }
            appendLine("• <b>Lý do skip chính:</b> ${escapeHtml(skipSummary.ifBlank { "Không có" })}")
            append("🕒 ${fmtLocalTime(nowMs)}")
        }.trimEnd()
    }

    fun formatPositionsHtml(openSlots: List<PositionSlot>, nowMs: Long = System.currentTimeMillis()): String {
        if (openSlots.isEmpty()) {
            return "📌 <b>VỊ THẾ ĐANG MỞ</b>\nHiện không có vị thế nào đang mở.\n🕒 ${fmtLocalTime(nowMs)}"
        }
        return buildString {
            appendLine("📌 <b>VỊ THẾ ĐANG MỞ (${openSlots.size})</b>")
            appendLine("━━━━━━━━━━━━━━━━━━")
            openSlots.take(6).forEach { s ->
                val entry = s.entryPrice.toDouble()
                val mark = s.markPrice.toDouble()
                val sl = s.stopPrice?.toDouble()?.let(DecimalMath::formatPrice) ?: "-"
                val tp = s.targetPrice?.toDouble()?.let(DecimalMath::formatPrice) ?: "-"
                val distSl = if (mark > 0.0 && s.stopPrice != null) ((s.stopPrice!!.toDouble() - mark) / mark) * 100.0 else 0.0
                val distTp = if (mark > 0.0 && s.targetPrice != null) ((s.targetPrice!!.toDouble() - mark) / mark) * 100.0 else 0.0
                appendLine("• <b>${escapeHtml(s.symbol)} ${s.side.id}</b> [<code>${s.strategy.shortCode}</code>] KL <code>${DecimalMath.formatQty(s.qty)}</code>")
                appendLine("  Vào <code>${DecimalMath.formatPrice(entry)}</code> → <code>${DecimalMath.formatPrice(mark)}</code> | <b>${DecimalMath.formatUsdt(s.unrealizedPnl.toDouble(), signed = true)} $</b> (${DecimalMath.formatPct(s.unrealizedPnlPct, signed = true)})")
                appendLine("  SL <code>$sl</code> (${DecimalMath.formatPct(distSl, signed = true)}) | TP <code>$tp</code> (${DecimalMath.formatPct(distTp, signed = true)})")
            }
            append("🕒 ${fmtLocalTime(nowMs)}")
        }.trimEnd()
    }

    fun formatPnlHtml(trades: List<ClosedTradeRecord>, startBalance: Double, nowMs: Long = System.currentTimeMillis()): String {
        val todayKey = fmtDayKey(nowMs)
        val weekAgo = nowMs - 7L * 86_400_000L
        val todayTrades = trades.filter { fmtDayKey(it.closeTimeMs) == todayKey }
        val weekTrades = trades.filter { it.closeTimeMs >= weekAgo }
        val allStats = AnalyticsCalculator.compute(trades, startBalance)
        val todayNet = todayTrades.sumOf { it.netPnl }
        val weekNet = weekTrades.sumOf { it.netPnl }
        val byStrat = trades.groupBy { it.strategy }.entries
            .sortedByDescending { it.value.sumOf { r -> r.netPnl } }
            .take(5)

        return buildString {
            appendLine("📊 <b>THỐNG KÊ HIỆU SUẤT PNL</b>")
            appendLine("━━━━━━━━━━━━━━━━━━")
            appendLine("• <b>Hôm nay:</b> <b>${DecimalMath.formatUsdt(todayNet, signed = true)} USDT</b> (${todayTrades.size} lệnh)")
            appendLine("• <b>7 ngày qua:</b> <b>${DecimalMath.formatUsdt(weekNet, signed = true)} USDT</b> (${weekTrades.size} lệnh)")
            appendLine("• <b>Tổng thể:</b> ${allStats.totalTrades} lệnh | WR <code>${fmt1(allStats.winRatePct)}%</code> | PF <code>${fmt2(allStats.profitFactor)}</code> | Ròng <b>${DecimalMath.formatUsdt(allStats.netPnl, signed = true)} USDT</b>")
            if (byStrat.isNotEmpty()) {
                appendLine("<b>Theo chiến lược:</b>")
                byStrat.forEach { (st, list) ->
                    val net = list.sumOf { it.netPnl }
                    val wr = if (list.isNotEmpty()) list.count { it.netPnl > 0.0 } * 100.0 / list.size else 0.0
                    appendLine("  • <code>${st.shortCode}</code>: ${DecimalMath.formatUsdt(net, signed = true)} $ (${list.size} lệnh, WR ${fmt1(wr)}%)")
                }
            }
            append("🕒 ${fmtLocalTime(nowMs)}")
        }.trimEnd()
    }

    fun formatSkipHtml(skipSummary: String, nowMs: Long = System.currentTimeMillis()): String = buildString {
        appendLine("🔍 <b>LÝ DO BỎ QUA KÈO (GẦN ĐÂY)</b>")
        appendLine("━━━━━━━━━━━━━━━━━━")
        appendLine(escapeHtml(skipSummary.ifBlank { "Chưa ghi nhận tín hiệu bị bỏ qua." }))
        append("🕒 ${fmtLocalTime(nowMs)}")
    }.trimEnd()

    fun formatTunerProposalCard(prop: AiRegimeProposal): String = buildString {
        appendLine("🧠 <b>AI AUTO-TUNER ĐỀ XUẤT CẤU HÌNH</b>")
        appendLine("━━━━━━━━━━━━━━━━━━")
        appendLine("• <b>Regime:</b> <code>${escapeHtml(prop.regimeLabel)}</code>")
        prop.targetPreset?.let { appendLine("• <b>Preset:</b> <code>${it.name}</code>") }
        appendLine("• <b>Khung:</b> <code>${escapeHtml(prop.targetInterval)}</code> | <b>Chiến lược:</b> <code>${prop.targetStrategies.joinToString { it.shortCode }}</code>")
        appendLine("• <b>Maker:</b> <code>${if (prop.useMakerFee) "ON" else "OFF"}</code> | <b>OOS PF:</b> <code>${prop.verifiedPf?.let(::fmt2) ?: "-"}</code> (${prop.verifiedTrades} lệnh)")
        append("• <b>Lý do:</b> ${escapeHtml(prop.reasonVi)}")
    }.trimEnd()

    fun formatDiagnosticCard(diagnosisVi: String, skipBreakdown: String): String = buildString {
        appendLine("🩺 <b>AI BÁC SĨ KÈO (&gt;4H CHƯA CÓ LỆNH)</b>")
        appendLine("━━━━━━━━━━━━━━━━━━")
        appendLine("• <b>Chẩn đoán:</b> ${escapeHtml(diagnosisVi)}")
        append("• <b>Phân bổ skip:</b> <code>${escapeHtml(skipBreakdown)}</code>")
    }.trimEnd()

    fun formatStatusHtml(
        header: String,
        nowMs: Long,
        uptimeH: Double,
        statusLabel: String,
        equity: Double,
        realizedBalance: Double,
        unrealizedPnl: Double,
        openSlots: List<PositionSlot>,
        wsConnected: Boolean,
        todayCount: Int,
        todayWins: Int,
        todayLosses: Int,
        todayNet: Double,
        totalTrades: Int,
        winRatePct: Double,
        profitFactor: Double,
        netPnl: Double,
        recent: List<ClosedTradeRecord>,
        hasTodayTrades: Boolean
    ): String = buildString {
        appendLine("<b>${escapeHtml(header)}</b> | <code>${escapeHtml(statusLabel)}</code>")
        appendLine("━━━━━━━━━━━━━━━━━━")
        appendLine("• <b>Kết nối:</b> <code>${if (wsConnected) "WS OK" else "WS Fallback"}</code> | <b>Uptime:</b> <code>${fmt1(uptimeH)}h</code>")
        appendLine("• <b>Equity:</b> <b>${DecimalMath.formatUsdt(equity)} USDT</b> | <b>Số dư:</b> <code>${DecimalMath.formatUsdt(realizedBalance)}</code> | <b>uPnL:</b> <code>${DecimalMath.formatUsdt(unrealizedPnl, signed = true)} USDT</code>")
        if (openSlots.isEmpty()) {
            appendLine("• <b>Đang giữ:</b> Không có vị thế mở")
        } else {
            appendLine("• <b>Đang giữ (${openSlots.size}):</b>")
            openSlots.take(6).forEach { slot ->
                val entry = slot.entryPrice.toDouble()
                val mark = slot.markPrice.toDouble()
                val upnl = slot.unrealizedPnl.toDouble()
                val slStr = slot.stopPrice?.toDouble()?.let { DecimalMath.formatPrice(it) } ?: "-"
                val tpStr = slot.targetPrice?.toDouble()?.let { DecimalMath.formatPrice(it) } ?: "-"
                appendLine("  └ <b>${escapeHtml(slot.symbol)} ${slot.side.id}</b> [<code>${slot.strategy.shortCode}</code>] KL <code>${DecimalMath.formatQty(slot.qty)}</code> | ${DecimalMath.formatPrice(entry)} → ${DecimalMath.formatPrice(mark)} | <b>${DecimalMath.formatUsdt(upnl, signed = true)} $</b> (${DecimalMath.formatPct(slot.unrealizedPnlPct, signed = true)}) | SL:<code>$slStr</code> TP:<code>$tpStr</code>")
            }
            if (openSlots.size > 6) appendLine("  ...và ${openSlots.size - 6} vị thế khác")
        }
        appendLine("• <b>Hôm nay:</b> $todayCount lệnh (${todayWins}T/${todayLosses}B) | <b>${DecimalMath.formatUsdt(todayNet, signed = true)} USDT</b>")
        appendLine("• <b>Tổng:</b> $totalTrades lệnh | WR <code>${fmt1(winRatePct)}%</code> | PF <code>${fmt2(profitFactor)}</code> | Ròng <b>${DecimalMath.formatUsdt(netPnl, signed = true)} USDT</b>")
        if (recent.isNotEmpty()) {
            appendLine(if (hasTodayTrades) "<b>🧾 Lệnh hôm nay:</b>" else "<b>🧾 Lệnh gần nhất:</b>")
            recent.forEach { t ->
                val icon = if (t.netPnl > 0.005) "✅" else if (t.netPnl < -0.005) "❌" else "⚪"
                val exitStr = if (t.exitPrice > 0.0) DecimalMath.formatPrice(t.exitPrice) else "-"
                appendLine("  $icon <code>${escapeHtml(t.symbol)} ${t.side.id}</code> [${t.strategy.shortCode}] ${DecimalMath.formatPrice(t.entryPrice)} → $exitStr | <b>${DecimalMath.formatUsdt(t.netPnl, signed = true)} $</b>")
            }
        }
        append("🕒 ${fmtLocalTime(nowMs)}")
    }.trimEnd()

    fun formatDailySummaryHtml(
        prevDay: String,
        nowMs: Long,
        equity: Double,
        openCount: Int,
        prevDayCount: Int,
        prevWins: Int,
        prevLosses: Int,
        prevNet: Double,
        totalTrades: Int,
        winRatePct: Double,
        profitFactor: Double,
        netPnl: Double,
        maxDrawdownPct: Double,
        topSkips: String
    ): String = buildString {
        appendLine("📊 <b>TỔNG KẾT NGÀY ${escapeHtml(prevDay)} (UTC)</b>")
        appendLine("━━━━━━━━━━━━━━━━━━")
        appendLine("• <b>Equity:</b> <code>${fmt2(equity)} USDT</code> | <b>Vị thế mở:</b> <code>$openCount</code>")
        appendLine("• <b>Trong ngày:</b> $prevDayCount lệnh (${prevWins}T/${prevLosses}B) | <b>${DecimalMath.formatUsdt(prevNet, signed = true)} USDT</b>")
        appendLine("• <b>Tích lũy:</b> $totalTrades lệnh | WR <code>${fmt1(winRatePct)}%</code> | PF <code>${fmt2(profitFactor)}</code>")
        appendLine("• <b>PnL ròng:</b> <b>${DecimalMath.formatUsdt(netPnl, signed = true)} USDT</b> | <b>DD:</b> <code>-${fmt1(maxDrawdownPct)}%</code>")
        appendLine("• <b>Bỏ qua nhiều nhất:</b> ${escapeHtml(topSkips)}")
        append("🕒 ${fmtLocalTime(nowMs)}")
    }.trimEnd()

    fun formatEventHtml(message: String, nowMs: Long = System.currentTimeMillis()): String {
        val clean = escapeHtml(message)
        return buildString {
            appendLine("🔔 <b>BotFT Thông báo</b>")
            appendLine(clean)
            if ("🕒" !in message) append("🕒 ${fmtLocalTime(nowMs)}")
        }.trimEnd()
    }

    fun formatHelpHtml(nowMs: Long = System.currentTimeMillis()): String = buildString {
        appendLine("📖 <b>HƯỚNG DẪN LỆNH BOTFT TELEGRAM</b>")
        appendLine("━━━━━━━━━━━━━━━━━━")
        appendLine("<b>Theo dõi &amp; Báo cáo:</b>")
        appendLine("• <code>/status</code> — Trạng thái bot, Equity, vị thế &amp; lệnh gần nhất")
        appendLine("• <code>/positions</code> — Chi tiết vị thế đang mở (kèm nút BE / 50% / Đóng)")
        appendLine("• <code>/pnl</code> — Thống kê PnL hôm nay, 7 ngày &amp; theo chiến lược")
        appendLine("• <code>/skip</code> — Top lý do bộ lọc bỏ qua kèo gần đây")
        appendLine()
        appendLine("<b>Điều khiển nhanh:</b>")
        appendLine("• <code>/preset &lt;tên&gt;</code> — Đổi nhanh preset cấu hình")
        appendLine("  └ <code>smart_scalp_5m</code>, <code>smart_overnight</code>, <code>growth_runner</code>, <code>conservative</code>, <code>small_capital</code>, <code>anti_crowd</code>, <code>smart_money</code>, <code>btc_beta</code>")
        appendLine("• <code>/pause</code> — Tạm dừng mở lệnh mới (giữ nguyên SL/TP)")
        appendLine("• <code>/resume</code> — Mở lại tín hiệu vào lệnh")
        appendLine("• <code>/closeall</code> — Đóng khẩn cấp toàn bộ vị thế đang mở")
        appendLine("• <code>/help</code> — Xem lại hướng dẫn này")
        appendLine()
        appendLine("<b>Nút bấm tương tác dưới thẻ lệnh:</b>")
        appendLine("• 🛡 <b>Dời BE</b> • ✂️ <b>Chốt 50%</b> • 🚨 <b>Đóng lệnh</b>")
        appendLine("• ✅ <b>Áp dụng Tuner</b> • 🛠 <b>1-Tap Fix Bác sĩ Kèo</b>")
        append("🕒 ${fmtLocalTime(nowMs)}")
    }.trimEnd()

    private fun fmt2(v: Double): String = String.format(Locale.US, "%.2f", v)
    private fun fmt1(v: Double): String = String.format(Locale.US, "%.1f", v)
}
