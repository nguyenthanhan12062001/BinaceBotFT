package com.nexo.binance

import com.nexo.binance.core.data.network.AiCopilotService
import com.nexo.binance.core.data.network.OpenAiCompatProvider
import com.nexo.binance.core.model.AdaptiveRegime
import com.nexo.binance.core.model.AiFallbackProvider
import com.nexo.binance.core.model.AiPersona
import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.Candle
import com.nexo.binance.core.model.SymbolMarketSnapshot
import org.junit.Assert.assertTrue
import org.junit.Test

class CopilotContextTest {

    @Test
    fun buildDynamicContextIncludesFormingRangeRecentBarsAndWatchlist() {
        val svc = AiCopilotService(
            geminiApiKeyProvider = { "" },
            geminiModelProvider = { "" },
            fallbackProvider = OpenAiCompatProvider({ AiFallbackProvider.NONE }, { "" }, { "" })
        )
        val snap = SymbolMarketSnapshot(
            symbol = "SOLUSDT",
            price = 185.5,
            changePct = 4.25,
            nextCandleCloseMs = 1_000_000L,
            trendDirection = null,
            trendSlopeOk = false,
            adx = 24.5,
            rsi = 62.0,
            atrPct = 0.0026,
            atrRegimeLabel = "OK",
            sparkline = listOf(180.0, 185.5),
            strategySignals = emptyMap(),
            consensusCount = 0,
            skipHint = "SIGNAL READY",
            adaptiveRegime = AdaptiveRegime.CLEAN_TREND,
            formingRangePct = 0.0085
        )
        val bars = listOf(
            AnalyzedCandle(Candle(0L, 180.0, 182.0, 179.5, 181.5, 500.0, 299_999L), null, null, null, null, null, null, null, null, null, null, null, null),
            AnalyzedCandle(Candle(300_000L, 181.5, 186.0, 181.0, 185.5, 900.0, 599_999L), null, null, null, null, null, null, null, null, null, null, null, null)
        )
        val prompt = svc.buildDynamicContextBlock(
            question = "Sao thị trường biến động mà bot chưa vào?",
            cfg = BotConfig(signalInterval = "5m", intrabarEntryEnabled = true),
            statusLabel = "RUNNING",
            equity = 2000.0,
            upnl = 0.0,
            dayPnlPct = 0.0,
            drawdownPct = 0.0,
            consecutiveLosses = 0,
            cooldownStr = "NONE",
            haltReason = "",
            newsGate = null,
            activeScreen = "chart",
            activeSymbol = "SOLUSDT",
            snapshot = snap,
            openSlots = emptyList(),
            recentLogs = emptyList(),
            persona = AiPersona.BALANCED,
            customRules = emptyList(),
            recentCandles = bars,
            allSnapshots = listOf(snap)
        )
        assertTrue(prompt.contains("IntrabarEntry=true"))
        assertTrue(prompt.contains("Change=4.25%"))
        assertTrue(prompt.contains("FormingRange=0.85%"))
        assertTrue(prompt.contains("Recent 5m Candles (SOLUSDT):"))
        assertTrue(prompt.contains("6-bar High-Low Span="))
        assertTrue(prompt.contains("Watchlist Overview:"))
        assertTrue(prompt.contains("SOLUSDT: px=185.50"))
    }
}
