package com.nexo.binance.feature.logs.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.nexo.binance.core.data.runtime.BotRuntimeManager
import com.nexo.binance.core.designsystem.components.StatusPill
import com.nexo.binance.core.designsystem.i18n.LocalBotStrings
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.designsystem.theme.MonoFontFamily
import com.nexo.binance.core.model.LogLevel
import com.nexo.binance.feature.logs.api.LogsEffect
import com.nexo.binance.feature.logs.api.LogsUiEvent
import com.nexo.binance.feature.logs.api.LogsUiState
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class LogsViewModel(
    private val runtime: BotRuntimeManager
) : ViewModel() {
    private val _state = MutableStateFlow(LogsUiState())
    val state: StateFlow<LogsUiState> = _state.asStateFlow()

    private val _effects = Channel<LogsEffect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()

    private val filterState = MutableStateFlow(Pair<LogLevel?, String>(null, ""))

    init {
        viewModelScope.launch {
            combine(runtime.logsFlow, filterState) { all, (lvl, q) ->
                val filtered = all.filter { ev ->
                    (lvl == null || ev.level == lvl) &&
                        (q.isBlank() || ev.message.contains(q, true) || ev.tag.contains(q, true))
                }
                if (!_state.value.pauseScroll) {
                    _state.value.copy(levelFilter = lvl, query = q, events = filtered, totalCount = all.size)
                } else {
                    _state.value.copy(levelFilter = lvl, query = q, totalCount = all.size)
                }
            }.collect { _state.value = it }
        }
    }

    fun onEvent(event: LogsUiEvent) {
        when (event) {
            is LogsUiEvent.SelectLevel -> filterState.update { it.copy(first = event.level) }
            is LogsUiEvent.UpdateQuery -> filterState.update { it.copy(second = event.query) }
            LogsUiEvent.TogglePauseScroll -> _state.update { it.copy(pauseScroll = !it.pauseScroll) }
            LogsUiEvent.ClearLogs -> viewModelScope.launch { runtime.localStore.clearLogs() }
            LogsUiEvent.ExportLogs -> viewModelScope.launch {
                val txt = runtime.buildLogsText(_state.value.events)
                _effects.send(LogsEffect.ShareText("botft_logs.txt", txt))
            }
        }
    }
}

@Composable
fun LogsScreen(
    viewModel: LogsViewModel,
    onExportText: (String, String) -> Unit
) {
    val s = LocalBotStrings.current
    val st = viewModel.state.collectAsStateWithLifecycle().value
    val fmt = SimpleDateFormat("HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }

    LaunchedEffect(Unit) {
        viewModel.effects.collect { eff ->
            if (eff is LogsEffect.ShareText) onExportText(eff.filename, eff.content)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BotColors.Background)
            .padding(12.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(s.logsTitle, style = MaterialTheme.typography.headlineSmall)
            Row {
                IconButton(onClick = { viewModel.onEvent(LogsUiEvent.TogglePauseScroll) }) {
                    Icon(if (st.pauseScroll) Icons.Filled.PlayArrow else Icons.Filled.Pause, s.pauseScroll, tint = if (st.pauseScroll) BotColors.Warning else BotColors.Accent)
                }
                IconButton(onClick = { viewModel.onEvent(LogsUiEvent.ClearLogs) }) {
                    Icon(Icons.Filled.Delete, s.clear, tint = BotColors.TextSecondary)
                }
                IconButton(onClick = { viewModel.onEvent(LogsUiEvent.ExportLogs) }) {
                    Icon(Icons.Filled.Upload, s.export, tint = BotColors.Accent)
                }
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            LogLevelPill("ALL", st.levelFilter == null, BotColors.Accent) { viewModel.onEvent(LogsUiEvent.SelectLevel(null)) }
            LogLevelPill("INFO", st.levelFilter == LogLevel.INFO, BotColors.Accent) { viewModel.onEvent(LogsUiEvent.SelectLevel(LogLevel.INFO)) }
            LogLevelPill("WARN", st.levelFilter == LogLevel.WARN, BotColors.Warning) { viewModel.onEvent(LogsUiEvent.SelectLevel(LogLevel.WARN)) }
            LogLevelPill("CRITICAL", st.levelFilter == LogLevel.CRITICAL, BotColors.Loss) { viewModel.onEvent(LogsUiEvent.SelectLevel(LogLevel.CRITICAL)) }
        }
        Spacer(Modifier.height(8.dp))

        OutlinedTextField(
            value = st.query,
            onValueChange = { viewModel.onEvent(LogsUiEvent.UpdateQuery(it)) },
            singleLine = true,
            leadingIcon = { Icon(Icons.Filled.Search, null, tint = BotColors.TextMuted, modifier = Modifier.size(18.dp)) },
            placeholder = { Text(s.filterPlaceholder, fontSize = 12.sp) },
            modifier = Modifier.fillMaxWidth(),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = BotColors.Accent,
                unfocusedBorderColor = BotColors.Border,
                focusedContainerColor = BotColors.SurfaceTerminal,
                unfocusedContainerColor = BotColors.SurfaceTerminal
            )
        )
        Spacer(Modifier.height(8.dp))

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(BotColors.SurfaceTerminal)
                .border(1.dp, BotColors.Border, RoundedCornerShape(12.dp))
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items(st.events, key = { it.id }) { ev ->
                val color = when {
                    ev.isTradeEvent -> BotColors.Profit
                    ev.level == LogLevel.CRITICAL -> BotColors.Loss
                    ev.level == LogLevel.WARN -> BotColors.Warning
                    else -> BotColors.Accent
                }
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                    Box(Modifier.width(3.dp).height(26.dp).background(color, RoundedCornerShape(2.dp)))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "[${fmt.format(Date(ev.timestampMs))}]",
                        fontFamily = MonoFontFamily,
                        fontSize = 10.sp,
                        color = BotColors.TextMuted
                    )
                    Spacer(Modifier.width(6.dp))
                    StatusPill(ev.level.name, color)
                    Spacer(Modifier.width(6.dp))
                    Text(ev.message, fontFamily = MonoFontFamily, fontSize = 11.sp, color = BotColors.TextPrimary, modifier = Modifier.weight(1f))
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(BotColors.ProfitSoft)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("● ${s.liveConnected}", fontFamily = MonoFontFamily, fontSize = 11.sp, color = BotColors.Profit)
            Text("${st.totalCount} ${s.eventsSuffix}", fontFamily = MonoFontFamily, fontSize = 11.sp, color = BotColors.TextSecondary)
        }
    }
}

@Composable
private fun LogLevelPill(label: String, active: Boolean, color: androidx.compose.ui.graphics.Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (active) color.copy(alpha = 0.16f) else BotColors.Surface)
            .border(1.dp, if (active) color else BotColors.Border, RoundedCornerShape(50))
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Text(label, fontSize = 10.sp, fontFamily = MonoFontFamily, color = if (active) color else BotColors.TextSecondary)
    }
}
