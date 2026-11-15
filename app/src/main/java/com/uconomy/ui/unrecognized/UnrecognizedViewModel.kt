package com.uconomy.ui.unrecognized

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.uconomy.data.model.NotificationEvent
import com.uconomy.data.repository.LedgerRepository
import com.uconomy.ui.common.TransientMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class UnrecognizedUiState(
    val events: List<NotificationEvent> = emptyList(),
    val isLoading: Boolean = true,
    val infoMessage: TransientMessage? = null,
    val errorMessage: TransientMessage? = null,
)

sealed interface UnrecognizedEvent {
    data class IgnoreRequested(val eventId: Long) : UnrecognizedEvent
    data object InfoShown : UnrecognizedEvent
    data object ErrorShown : UnrecognizedEvent
}

/**
 * 「无法识别」页：列出命中交易关键字、但拿不到金额（或方向）的通知原文。
 *
 * 这些条目**不是**账单：没有金额就不该出现在列表和统计里，否则用户会看到一堆 0 元记录。
 * 因此它们只保存在 notification_events 表，等用户点「补录」时再变成真正的账单。
 *
 * 补录走新增记账页（预填原文与时间），保存成功后由那边调用 `linkEventToBill`，
 * 事件变成 `parsed` 后自然从本列表消失，不需要本页额外刷新。
 */
class UnrecognizedViewModel(private val repository: LedgerRepository) : ViewModel() {

    private val _uiState = MutableStateFlow(UnrecognizedUiState())
    val uiState: StateFlow<UnrecognizedUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            repository.pendingEvents().collect { events ->
                _uiState.update { it.copy(events = events, isLoading = false) }
            }
        }
    }

    fun onEvent(event: UnrecognizedEvent) {
        when (event) {
            is UnrecognizedEvent.IgnoreRequested -> ignore(event.eventId)
            UnrecognizedEvent.InfoShown -> _uiState.update { it.copy(infoMessage = null) }
            UnrecognizedEvent.ErrorShown -> _uiState.update { it.copy(errorMessage = null) }
        }
    }

    private fun ignore(eventId: Long) {
        viewModelScope.launch {
            try {
                repository.ignoreEvent(eventId)
                _uiState.update { it.copy(infoMessage = TransientMessage("已忽略这条通知")) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _uiState.update { it.copy(errorMessage = TransientMessage(error.message ?: "忽略失败")) }
            }
        }
    }

    companion object {
        fun factory(repository: LedgerRepository): ViewModelProvider.Factory = viewModelFactory {
            initializer { UnrecognizedViewModel(repository) }
        }
    }
}
