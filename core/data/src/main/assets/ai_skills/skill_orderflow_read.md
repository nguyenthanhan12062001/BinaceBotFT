# skill_orderflow_read — Derivatives & Microstructure
Read real Binance USDT-M telemetry (ignore missing fields, never invent values):
- Open Interest (OI) vs Price:
  - Price UP + OI UP = fresh long conviction (valid breakout).
  - Price UP + OI DOWN = short-covering squeeze (weak chase risk).
  - Price DOWN + OI UP = fresh shorts (trend pressure).
  - Price DOWN + OI DOWN = long flush (possible stabilization after sweep).
- Taker Buy/Sell Ratio: >1.15 buyer aggression; <0.85 seller aggression; divergence vs candle close flags exhaustion.
- Top Trader Long/Short Ratio: >2.2 crowded long (squeeze risk down); <0.65 crowded short (squeeze risk up).
- Funding vs 7d avg: extreme funding (>+0.05% or >2x avg) penalizes chasing same side.
- Liquidation flow (`forceOrder`, 1m/5m USD): large cascade against entry side -> SKIP or cut riskScale 0.5x; exhausted flush turning back -> cautious mean-reversion ok.
- Spread / BookTicker: widen risk caution if spread >0.08% or thin book.
