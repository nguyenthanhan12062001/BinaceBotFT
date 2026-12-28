package com.nexo.binance

import android.content.Context
import com.nexo.binance.core.data.local.AtomicStateStore
import com.nexo.binance.core.data.local.BotDatabase
import com.nexo.binance.core.data.local.BotPreferencesStore
import com.nexo.binance.core.data.local.LocalBotStore
import com.nexo.binance.core.data.network.TelegramNotifier
import com.nexo.binance.core.data.runtime.BotRuntimeManager
import com.nexo.binance.core.data.security.SecureCredentialVault

/**
 * Manual dependency container shared by BotForegroundService and MainActivity ViewModels.
 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val database: BotDatabase by lazy { BotDatabase.get(appContext) }
    val localStore: LocalBotStore by lazy { LocalBotStore(database) }
    val prefs: BotPreferencesStore by lazy { BotPreferencesStore(appContext) }
    val stateStore: AtomicStateStore by lazy { AtomicStateStore(appContext) }
    val vault: SecureCredentialVault by lazy { SecureCredentialVault(appContext) }
    val telegram: TelegramNotifier by lazy {
        TelegramNotifier(
            tokenProvider = { vault.telegramToken },
            chatIdProvider = { vault.telegramChatId }
        )
    }
    val runtime: BotRuntimeManager by lazy {
        BotRuntimeManager(
            prefs = prefs,
            localStore = localStore,
            stateStore = stateStore,
            vault = vault,
            telegram = telegram
        )
    }
}
