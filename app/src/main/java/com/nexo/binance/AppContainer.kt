package com.nexo.binance

import android.content.Context
import com.nexo.binance.core.data.local.AtomicStateStore
import com.nexo.binance.core.data.local.BotDatabase
import com.nexo.binance.core.data.local.BotPreferencesStore
import com.nexo.binance.core.data.local.LocalBotStore
import com.nexo.binance.core.data.network.CryptoNewsAggregator
import com.nexo.binance.core.data.network.GeminiRestClient
import com.nexo.binance.core.data.network.TelegramNotifier
import com.nexo.binance.core.data.runtime.AiSkillLoader
import com.nexo.binance.core.data.runtime.BotRuntimeManager
import com.nexo.binance.core.data.security.SecureCredentialVault

/**
 * Manual dependency container shared by BotForegroundService and MainActivity ViewModels.
 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    init {
        AiSkillLoader.init(appContext)
    }

    val database: BotDatabase by lazy { BotDatabase.get(appContext) }
    val localStore: LocalBotStore by lazy { LocalBotStore(database) }
    val prefs: BotPreferencesStore by lazy { BotPreferencesStore(appContext) }
    val stateStore: AtomicStateStore by lazy { AtomicStateStore(appContext) }
    val vault: SecureCredentialVault by lazy { SecureCredentialVault(appContext) }
    private val metaPrefs by lazy { appContext.getSharedPreferences("botft_runtime_meta", Context.MODE_PRIVATE) }
    val telegram: TelegramNotifier by lazy {
        TelegramNotifier(
            tokenProvider = { vault.telegramToken },
            chatIdProvider = { vault.telegramChatId },
            initialLastUpdateId = metaPrefs.getLong("tg_last_update_id", 0L),
            onLastUpdateIdChanged = { id -> metaPrefs.edit().putLong("tg_last_update_id", id).apply() }
        )
    }
    val geminiClient: GeminiRestClient by lazy {
        val buildConfigKey = BuildConfig.GEMINI_API_KEY
            .takeIf { it.isNotBlank() && it != "MY_GEMINI_API_KEY" }
            .orEmpty()
        GeminiRestClient(
            apiKeyProvider = { vault.geminiApiKey.ifBlank { buildConfigKey } }
        )
    }
    val newsAggregator: CryptoNewsAggregator by lazy { CryptoNewsAggregator(localStore = localStore) }
    val runtime: BotRuntimeManager by lazy {
        BotRuntimeManager(
            prefs = prefs,
            localStore = localStore,
            stateStore = stateStore,
            vault = vault,
            telegram = telegram,
            geminiClient = geminiClient,
            newsAggregator = newsAggregator
        )
    }
}
