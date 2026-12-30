package com.nexo.binance.core.data.runtime

import com.nexo.binance.core.data.local.BotPreferencesStore
import com.nexo.binance.core.data.network.AiCopilotService
import com.nexo.binance.core.data.network.OpenAiCompatProvider
import com.nexo.binance.core.data.security.SecureCredentialVault
import com.nexo.binance.core.engine.FundingArbitrageScanner
import com.nexo.binance.core.engine.GridBotPlanner
import com.nexo.binance.core.engine.ShadowPaperArena
import com.nexo.binance.core.engine.TradingViewWebhookParser
import com.nexo.binance.core.model.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Facade holding AI Control Center, Copilot Chat, Co-Pilot Approval Cards,
 * Virtual Scorecard, Custom Rules, Multi-LLM Fallback, Funding Arb, Grid Planner,
 * Webhook receiver, and Shadow Paper Arena so BotRuntimeManager stays lean (<500 lines).
 */
class AiControlFacade(
    private val scope: CoroutineScope,
    private val prefs: BotPreferencesStore,
    private val vault: SecureCredentialVault,
    private val onLog: (LogLevel, String, String, Boolean) -> Unit
) {
    val biasCache = AiContextBiasCache()
    val scorecard = AiScorecardTracker()
    val approvals = AiApprovalQueue()
    val arena = ShadowPaperArena()

    private val _overlayPrefs = MutableStateFlow(AiOverlayPreferences())
    val overlayPrefs: StateFlow<AiOverlayPreferences> = _overlayPrefs.asStateFlow()

    private val _customRules = MutableStateFlow<List<AiCustomRule>>(emptyList())
    val customRules: StateFlow<List<AiCustomRule>> = _customRules.asStateFlow()

    private val _chatMessages = MutableStateFlow<List<AiChatMessage>>(emptyList())
    val chatMessages: StateFlow<List<AiChatMessage>> = _chatMessages.asStateFlow()

    private val _isChatSending = MutableStateFlow(false)
    val isChatSending: StateFlow<Boolean> = _isChatSending.asStateFlow()

    private val _fundingArb = MutableStateFlow<List<FundingArbitrageOpportunity>>(emptyList())
    val fundingArb: StateFlow<List<FundingArbitrageOpportunity>> = _fundingArb.asStateFlow()

    private val _arenaBoard = MutableStateFlow<List<ArenaParticipantStats>>(arena.leaderboard())
    val arenaBoard: StateFlow<List<ArenaParticipantStats>> = _arenaBoard.asStateFlow()

    private val _liqAlerts = MutableStateFlow<List<LiquidationAlert>>(emptyList())
    val liqAlerts: StateFlow<List<LiquidationAlert>> = _liqAlerts.asStateFlow()

    private val _recentWebhooks = MutableStateFlow<List<WebhookSignal>>(emptyList())
    val recentWebhooks: StateFlow<List<WebhookSignal>> = _recentWebhooks.asStateFlow()

    val fallbackProvider = OpenAiCompatProvider(
        providerGetter = { _overlayPrefs.value.fallbackProvider },
        modelGetter = { _overlayPrefs.value.fallbackModel },
        apiKeyGetter = { vault.fallbackApiKey }
    )

    val copilot = AiCopilotService(
        geminiApiKeyProvider = { vault.geminiApiKey },
        geminiModelProvider = { activeGeminiModel },
        fallbackProvider = fallbackProvider
    )

    @Volatile var activeGeminiModel: String = ""
    @Volatile var activeScreenName: String = "Dashboard"
    @Volatile var activeSymbol: String = "BTCUSDT"

    private val webhookServer = LocalWebhookServer(
        scope = scope,
        onSignal = { sig ->
            _recentWebhooks.value = (listOf(sig) + _recentWebhooks.value).take(10)
            onLog(LogLevel.INFO, "HOOK", "Nhận webhook ${sig.source}: ${sig.symbol} ${sig.side.id} [${sig.strategy.shortCode}]", false)
        },
        onLog = { lvl, tag, msg -> onLog(lvl, tag, msg, false) }
    )

    init {
        scorecard.setPersistenceCallback { json ->
            scope.launch { prefs.saveScorecardJson(json) }
        }
        scope.launch {
            scorecard.importJson(prefs.loadScorecardJson())
        }
        scope.launch {
            prefs.aiOverlayPrefsFlow.collect { next ->
                val prev = _overlayPrefs.value
                _overlayPrefs.value = next
                if (next.webhookEnabled && (!prev.webhookEnabled || prev.webhookPort != next.webhookPort)) {
                    if (vault.webhookToken.isBlank()) {
                        onLog(LogLevel.WARN, "HOOK", "Không thể bật webhook khi chưa đặt token bảo mật", false)
                    } else {
                        webhookServer.start(next.webhookPort) { vault.webhookToken }
                    }
                } else if (!next.webhookEnabled && prev.webhookEnabled) {
                    webhookServer.stop()
                }
            }
        }
        scope.launch { prefs.customRulesFlow.collect { _customRules.value = it } }
    }

    fun updateOverlayPrefs(transform: (AiOverlayPreferences) -> AiOverlayPreferences) {
        val next = transform(_overlayPrefs.value)
        _overlayPrefs.value = next
        scope.launch { prefs.saveAiOverlayPrefs(next) }
    }

    fun addCustomRule(text: String) {
        val clean = text.trim()
        if (clean.isBlank()) return
        val next = _customRules.value + AiCustomRule(id = UUID.randomUUID().toString().take(8), textVi = clean, enabled = true)
        _customRules.value = next
        scope.launch { prefs.saveCustomRules(next) }
    }

    fun toggleCustomRule(id: String) {
        val next = _customRules.value.map { if (it.id == id) it.copy(enabled = !it.enabled) else it }
        _customRules.value = next
        scope.launch { prefs.saveCustomRules(next) }
    }

    fun deleteCustomRule(id: String) {
        val next = _customRules.value.filterNot { it.id == id }
        _customRules.value = next
        scope.launch { prefs.saveCustomRules(next) }
    }

    fun setFallbackApiKey(key: String) { vault.fallbackApiKey = key.trim() }
    fun hasFallbackApiKey(): Boolean = vault.hasSecret(SecureCredentialVault.KEY_FALLBACK_AI_API)
    fun setWebhookToken(token: String) {
        val clean = token.trim()
        vault.webhookToken = clean
        val cur = _overlayPrefs.value
        if (cur.webhookEnabled) {
            if (clean.isBlank()) webhookServer.stop()
            else webhookServer.start(cur.webhookPort) { vault.webhookToken }
        }
    }

    fun testWebhookPayload(rawJson: String): Result<WebhookSignal> =
        TradingViewWebhookParser.parseAndValidate(rawJson, vault.webhookToken).onSuccess { sig ->
            _recentWebhooks.value = (listOf(sig) + _recentWebhooks.value).take(10)
            onLog(LogLevel.INFO, "HOOK", "Test webhook OK: ${sig.symbol} ${sig.side.id} [${sig.strategy.shortCode}]", false)
        }

    fun buildGridPreview(symbol: String, price: Double, atrPct: Double?, marginUsdt: Double, leverage: Int, mode: GridMode, grids: Int): Result<GridBotPlan> {
        val (lo, hi) = GridBotPlanner.suggestedRange(price, atrPct)
        return GridBotPlanner.buildPlan(symbol, price, lo, hi, grids, marginUsdt, leverage, mode)
    }

    fun refreshFundingArb(snaps: List<SymbolMarketSnapshot>, orderflowMap: Map<String, OrderflowSnapshot>) {
        val liveFunding = snaps.mapNotNull { s -> s.fundingRate?.let { s.symbol to it } }.toMap()
        _fundingArb.value = FundingArbitrageScanner.scan(liveFunding, orderflowMap)
    }

    fun recordClosedTradeForArena(record: ClosedTradeRecord) {
        arena.observeClosedTrade(record)
        _arenaBoard.value = arena.leaderboard()
    }

    fun updateLiquidationAlerts(alerts: List<LiquidationAlert>) {
        _liqAlerts.value = alerts
    }

    @Volatile var learningContextProvider: (suspend (String, String, String) -> String)? = null

    fun buildArenaSummary(): String {
        val board = _arenaBoard.value.filter { it.trades > 0 }
        if (board.isEmpty()) return ""
        return "SHADOW_ARENA: " + board.take(4).joinToString(" | ") {
            "${it.labelVi}: ${it.trades}T WR=${it.winRatePct.toInt()}% PnL=${"%+.1f".format(it.netPnlUsdt)}$ DD=${"%.1f".format(it.maxDrawdownPct)}%"
        }
    }

    fun sendCopilotQuestion(
        question: String,
        cfg: BotConfig,
        snap: LiveRuntimeSnapshot,
        openSlots: List<PositionSlot>,
        recentLogs: List<LogEvent>
    ) {
        val clean = question.trim()
        if (clean.isBlank() || _isChatSending.value) return
        val userMsg = AiChatMessage(System.currentTimeMillis(), isUser = true, text = clean, timestampMs = System.currentTimeMillis())
        _chatMessages.value = (_chatMessages.value + userMsg).takeLast(30)
        _isChatSending.value = true
        scope.launch {
            val activeSym = activeSymbol.takeIf { s ->
                s.isNotBlank() && snap.marketSnapshots.any { it.symbol == s }
            } ?: cfg.symbols.firstOrNull() ?: "BTCUSDT"
            val mktSnap = snap.marketSnapshots.firstOrNull { it.symbol == activeSym }
            val dayStart = snap.engineState.dayStartEquity.toDouble().coerceAtLeast(1.0)
            val dayPnlPct = (snap.equity - dayStart) / dayStart * 100.0
            val peak = snap.engineState.peakEquity.toDouble().coerceAtLeast(1.0)
            val ddPct = ((peak - snap.equity) / peak * 100.0).coerceAtLeast(0.0)
            val learningCtx = runCatching {
                learningContextProvider?.invoke(activeSym, scorecard.buildPromptFeedbackSummary(), buildArenaSummary()).orEmpty()
            }.getOrDefault("")
            val res = copilot.ask(
                question = clean,
                cfg = cfg,
                statusLabel = snap.status.name,
                equity = snap.equity,
                upnl = snap.unrealizedPnl,
                dayPnlPct = dayPnlPct,
                drawdownPct = ddPct,
                consecutiveLosses = snap.engineState.consecutiveLosses,
                cooldownStr = if (snap.engineState.cooldownUntilMs > System.currentTimeMillis()) "ACTIVE" else "NONE",
                haltReason = snap.engineState.haltReason.orEmpty(),
                newsGate = snap.aiNewsGate,
                activeScreen = activeScreenName,
                activeSymbol = activeSym,
                snapshot = mktSnap,
                openSlots = openSlots,
                recentLogs = recentLogs,
                persona = _overlayPrefs.value.persona,
                customRules = _customRules.value,
                learningContext = learningCtx,
                recentCandles = snap.analyzedBySymbol[activeSym].orEmpty().takeLast(8),
                allSnapshots = snap.marketSnapshots
            )
            res.onSuccess { (provider, reply) ->
                _chatMessages.value = (_chatMessages.value + AiChatMessage(
                    id = System.currentTimeMillis(), isUser = false, text = reply, timestampMs = System.currentTimeMillis(), providerTag = provider
                )).takeLast(30)
            }.onFailure { err ->
                _chatMessages.value = (_chatMessages.value + AiChatMessage(
                    id = System.currentTimeMillis(), isUser = false, text = "Lỗi hỏi AI: ${err.message}", timestampMs = System.currentTimeMillis(), providerTag = "ERR"
                )).takeLast(30)
            }
            _isChatSending.value = false
        }
    }

    fun buildPersonaRulesPrompt(): String =
        buildPersonaRulesInstruction(_overlayPrefs.value.persona, _customRules.value)

    suspend fun runFallbackJson(systemInst: String, prompt: String, maxTokens: Int): Result<Pair<String, String>> =
        if (fallbackProvider.isConfigured()) {
            fallbackProvider.chatCompletion(systemInst, prompt, maxTokens, jsonMode = true)
        } else {
            Result.failure(IllegalStateException("Fallback provider chưa cấu hình"))
        }

    fun clearChat() { _chatMessages.value = emptyList() }
    fun stop() { webhookServer.stop() }
}
