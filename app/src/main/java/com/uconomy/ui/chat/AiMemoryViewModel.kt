package com.uconomy.ui.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.uconomy.data.ai.MemoryStore
import com.uconomy.ui.common.TransientMessage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class AiMemoryUiState(
    val text: String = "",
    val savedText: String = "",
    val byteCount: Int = 0,
    val canUndo: Boolean = false,
    val message: TransientMessage? = null,
) {
    val dirty: Boolean get() = text != savedText
    val withinLimit: Boolean get() = byteCount <= MemoryStore.MAX_BYTES
    val canSave: Boolean get() = dirty && withinLimit && text.isNotBlank()
}

sealed interface AiMemoryEvent {
    data class TextChanged(val value: String) : AiMemoryEvent
    data object Save : AiMemoryEvent
    data object Undo : AiMemoryEvent
    data object Clear : AiMemoryEvent
    data object ErrorShown : AiMemoryEvent
}

/**
 * AI 记忆页。
 *
 * 记忆是纯文本 markdown，用户可以直接改；保存走 [MemoryStore]，超 4KB 拒绝而不是静默截断。
 * 每次保存前 [MemoryStore] 会留备份，所以这里能提供「撤销」。
 */
class AiMemoryViewModel(private val memory: MemoryStore) : ViewModel() {

    private val _uiState = MutableStateFlow(
        AiMemoryUiState().copy(text = memory.read(), savedText = memory.read(), canUndo = memory.hasBackup())
            .withByteCount(),
    )
    val uiState: StateFlow<AiMemoryUiState> = _uiState.asStateFlow()

    fun onEvent(event: AiMemoryEvent) {
        when (event) {
            is AiMemoryEvent.TextChanged -> _uiState.update {
                it.copy(text = event.value).withByteCount()
            }

            AiMemoryEvent.Save -> save()

            AiMemoryEvent.Undo -> {
                if (!memory.undo()) {
                    _uiState.update { it.copy(message = TransientMessage("没有可撤销的内容")) }
                    return
                }
                val text = memory.read()
                _uiState.update {
                    it.copy(text = text, savedText = text, canUndo = memory.hasBackup())
                        .withByteCount()
                        .copy(message = TransientMessage("已撤销上一次修改"))
                }
            }

            AiMemoryEvent.Clear -> {
                memory.clear()
                _uiState.update {
                    it.copy(
                        text = "",
                        savedText = "",
                        canUndo = false,
                        message = TransientMessage("已清空 AI 记忆"),
                    ).withByteCount()
                }
            }

            AiMemoryEvent.ErrorShown -> _uiState.update { it.copy(message = null) }
        }
    }

    private fun save() {
        val state = _uiState.value
        val result = memory.write(state.text)
        if (result.isFailure) {
            _uiState.update {
                it.copy(message = TransientMessage(result.exceptionOrNull()?.message ?: "保存失败"))
            }
            return
        }
        val saved = memory.read()
        _uiState.update {
            it.copy(
                text = saved,
                savedText = saved,
                canUndo = memory.hasBackup(),
                message = TransientMessage("已保存"),
            ).withByteCount()
        }
    }

    private fun AiMemoryUiState.withByteCount(): AiMemoryUiState =
        copy(byteCount = text.toByteArray(Charsets.UTF_8).size)

    companion object {
        fun factory(memory: MemoryStore): ViewModelProvider.Factory = viewModelFactory {
            initializer { AiMemoryViewModel(memory) }
        }
    }
}
