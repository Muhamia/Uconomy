package com.uconomy.ui.categories

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.uconomy.data.model.Category
import com.uconomy.data.repository.LedgerRepository
import com.uconomy.ui.common.TransientMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CategoryManageUiState(
    val isIncomeTab: Boolean = false,
    val expenseCategories: List<Category> = emptyList(),
    val incomeCategories: List<Category> = emptyList(),
    val isLoading: Boolean = true,
    val addDialogVisible: Boolean = false,
    val renameTarget: Category? = null,
    val emojiTarget: Category? = null,
    val deleteTarget: Category? = null,
    val infoMessage: TransientMessage? = null,
    val errorMessage: String? = null,
) {
    val currentCategories: List<Category>
        get() = if (isIncomeTab) incomeCategories else expenseCategories
}

sealed interface CategoryManageEvent {
    data class TabChanged(val isIncome: Boolean) : CategoryManageEvent
    data object AddClicked : CategoryManageEvent
    data object AddDismissed : CategoryManageEvent
    data class AddSubmitted(val name: String, val emoji: String) : CategoryManageEvent
    data class RenameClicked(val category: Category) : CategoryManageEvent
    data object RenameDismissed : CategoryManageEvent
    data class RenameSubmitted(val name: String) : CategoryManageEvent
    data class EmojiClicked(val category: Category) : CategoryManageEvent
    data object EmojiDismissed : CategoryManageEvent
    data class EmojiSubmitted(val emoji: String) : CategoryManageEvent
    data class DeleteClicked(val category: Category) : CategoryManageEvent
    data object DeleteDismissed : CategoryManageEvent
    data object DeleteConfirmed : CategoryManageEvent
    data object InfoShown : CategoryManageEvent
    data object ErrorShown : CategoryManageEvent
}

sealed interface CategoryManageEffect {
    data class CategoryCreated(val name: String) : CategoryManageEffect
}

/**
 * 分类管理：支出/收入两个页签，预设分类与自定义分类一样可以改名、改图标、删除。
 *
 * 新建成功时额外发出 [CategoryManageEffect.CategoryCreated]，供「新增记账 → 自定义」流程回填选中。
 */
class CategoryManageViewModel(private val repository: LedgerRepository) : ViewModel() {

    private val _uiState = MutableStateFlow(CategoryManageUiState())
    val uiState: StateFlow<CategoryManageUiState> = _uiState.asStateFlow()

    private val _effects = Channel<CategoryManageEffect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()

    init {
        viewModelScope.launch {
            combine(
                repository.categories(isIncome = false),
                repository.categories(isIncome = true),
            ) { expense, income -> expense to income }
                .collect { (expense, income) ->
                    _uiState.update {
                        it.copy(
                            expenseCategories = expense,
                            incomeCategories = income,
                            isLoading = false,
                        )
                    }
                }
        }
    }

    fun onEvent(event: CategoryManageEvent) {
        when (event) {
            is CategoryManageEvent.TabChanged -> _uiState.update {
                it.copy(isIncomeTab = event.isIncome)
            }

            CategoryManageEvent.AddClicked -> _uiState.update {
                it.copy(addDialogVisible = true)
            }

            CategoryManageEvent.AddDismissed -> _uiState.update {
                it.copy(addDialogVisible = false, errorMessage = null)
            }

            is CategoryManageEvent.AddSubmitted -> addCategory(event.name, event.emoji)

            is CategoryManageEvent.RenameClicked -> _uiState.update {
                it.copy(renameTarget = event.category)
            }

            CategoryManageEvent.RenameDismissed -> _uiState.update {
                it.copy(renameTarget = null, errorMessage = null)
            }

            is CategoryManageEvent.RenameSubmitted -> renameCategory(event.name)

            is CategoryManageEvent.EmojiClicked -> _uiState.update {
                it.copy(emojiTarget = event.category)
            }

            CategoryManageEvent.EmojiDismissed -> _uiState.update {
                it.copy(emojiTarget = null, errorMessage = null)
            }

            is CategoryManageEvent.EmojiSubmitted -> updateEmoji(event.emoji)

            is CategoryManageEvent.DeleteClicked -> _uiState.update {
                it.copy(deleteTarget = event.category)
            }

            CategoryManageEvent.DeleteDismissed -> _uiState.update {
                it.copy(deleteTarget = null, errorMessage = null)
            }

            CategoryManageEvent.DeleteConfirmed -> deleteCategory()

            CategoryManageEvent.InfoShown -> _uiState.update { it.copy(infoMessage = null) }
            CategoryManageEvent.ErrorShown -> _uiState.update { it.copy(errorMessage = null) }
        }
    }

    private fun addCategory(name: String, emoji: String) {
        val trimmed = name.trim()
        _uiState.update { it.copy(errorMessage = null) }
        viewModelScope.launch {
            try {
                repository.addCategory(trimmed, _uiState.value.isIncomeTab, emoji)
                _uiState.update {
                    it.copy(addDialogVisible = false, infoMessage = TransientMessage("已添加分类「$trimmed」"))
                }
                _effects.send(CategoryManageEffect.CategoryCreated(trimmed))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _uiState.update { it.copy(errorMessage = error.message ?: "新增分类失败") }
            }
        }
    }

    private fun renameCategory(name: String) {
        val target = _uiState.value.renameTarget ?: return
        _uiState.update { it.copy(errorMessage = null) }
        viewModelScope.launch {
            try {
                repository.renameCategory(target.id, name)
                _uiState.update {
                    it.copy(renameTarget = null, infoMessage = TransientMessage("已重命名为「${name.trim()}」"))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _uiState.update { it.copy(errorMessage = error.message ?: "重命名失败") }
            }
        }
    }

    private fun updateEmoji(emoji: String) {
        val target = _uiState.value.emojiTarget ?: return
        _uiState.update { it.copy(errorMessage = null) }
        viewModelScope.launch {
            try {
                repository.updateCategoryEmoji(target.id, emoji)
                _uiState.update {
                    it.copy(emojiTarget = null, infoMessage = TransientMessage("已更新图标"))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _uiState.update { it.copy(errorMessage = error.message ?: "更新图标失败") }
            }
        }
    }

    private fun deleteCategory() {
        val target = _uiState.value.deleteTarget ?: return
        _uiState.update { it.copy(errorMessage = null) }
        viewModelScope.launch {
            try {
                val affected = repository.deleteCategory(target.id)
                val message = if (affected > 0) {
                    "已删除「${target.name}」，$affected 条账单已转为未归类"
                } else {
                    "已删除「${target.name}」"
                }
                _uiState.update {
                    it.copy(deleteTarget = null, infoMessage = TransientMessage(message))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _uiState.update { it.copy(errorMessage = error.message ?: "删除分类失败") }
            }
        }
    }

    companion object {
        fun factory(repository: LedgerRepository): ViewModelProvider.Factory = viewModelFactory {
            initializer { CategoryManageViewModel(repository) }
        }
    }
}
