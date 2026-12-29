package com.nexo.binance

import com.nexo.binance.core.data.network.BinanceAccountReader
import com.nexo.binance.core.model.PositionSide
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.math.BigDecimal

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class BinanceAccountReaderTest {

    @Test
    fun parseAccountOverview_separatesWalletBalanceAndUnrealizedPnl() {
        val raw = """
            {
              "totalWalletBalance": "5014.33000000",
              "totalUnrealizedProfit": "47.60000000",
              "totalMarginBalance": "5061.93000000"
            }
        """.trimIndent()
        val overview = BinanceAccountReader.parseAccountOverview(raw)
        assertNotNull(overview)
        assertEquals(5061.93, overview!!.totalEquityUsdt, 0.001)
        assertEquals(5014.33, overview.walletBalanceUsdt, 0.001)
        assertEquals(47.60, overview.unrealizedPnlUsdt, 0.001)
    }

    @Test
    fun parsePositionsMap_includesOutOfWatchlistAndOneWayBothPositions() {
        val raw = """
            [
              {"symbol":"BTCUSDT","positionSide":"BOTH","positionAmt":"-0.0925","entryPrice":"49169.92","markPrice":"49137.20","unRealizedProfit":"3.02","leverage":"2"},
              {"symbol":"LINKUSDT","positionSide":"SHORT","positionAmt":"-147.30","entryPrice":"7.557","markPrice":"7.698","unRealizedProfit":"-21.35","leverage":"3"},
              {"symbol":"NEARUSDT","positionSide":"LONG","positionAmt":"500.0","entryPrice":"2.10","markPrice":"2.23","unRealizedProfit":"65.93","leverage":"3"},
              {"symbol":"ETHUSDT","positionSide":"BOTH","positionAmt":"0.000","entryPrice":"0.0","markPrice":"3000.0","unRealizedProfit":"0.0","leverage":"3"}
            ]
        """.trimIndent()
        val posMap = BinanceAccountReader.parsePositionsMap(raw)
        assertEquals(3, posMap.size)
        assertEquals(0, BigDecimal("0.0925").compareTo(posMap["BTCUSDT" to PositionSide.SHORT]!!.first))
        assertEquals(0, BigDecimal("147.30").compareTo(posMap["LINKUSDT" to PositionSide.SHORT]!!.first))
        assertEquals(0, BigDecimal("500.0").compareTo(posMap["NEARUSDT" to PositionSide.LONG]!!.first))

        val snapshots = BinanceAccountReader.parsePositionSnapshots(raw)
        assertEquals(3, snapshots.size)
        assertEquals(2, snapshots.first { it.symbol == "BTCUSDT" }.leverage)
        assertEquals(65.93, snapshots.first { it.symbol == "NEARUSDT" }.unrealizedPnl, 0.001)
    }
}
