package com.uconomy.ui.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.uconomy.data.ai.AiPreset
import com.uconomy.data.ai.AiSettings
import com.uconomy.data.ai.ChatClient
import com.uconomy.data.ai.SecretStore
import com.uconomy.ui.common.TransientMessage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AiConfigUiState(
    val baseUrl: String = "",
    val model: String = "",
    /** 识图模型；空串表示复用 [model]。 */
    val visionModel: String = "",
    /** 已保存 Key 的掩码；null 表示还没配。 */
    val keyMasked: String? = null,
    /** 用户正在输入的新 Key；空串表示不修改。 */
    val keyInput: String = "",
    val isTesting: Boolean = false,
    val testMessage: String? = null,
    val testSuccess: Boolean = false,
    val errorMessage: TransientMessage? = null,
) {
    val canTest: Boolean
        get() = !isTesting && baseUrl.isNotBlank() && model.isNotBlank() &&
            (keyInput.isNotBlank() || keyMasked != null)
}

sealed interface AiConfigEvent {
    data class BaseUrlChanged(val value: String) : AiConfigEvent
    data class ModelChanged(val value: String) : AiConfigEvent
    data class VisionModelChanged(val value: String) : AiConfigEvent
    data class KeyChanged(val value: String) : AiConfigEvent
    data class PresetPicked(val preset: AiPreset) : AiConfigEvent
    data object Save : AiConfigEvent
    data object Test : AiConfigEvent
    data object ClearKey : AiConfigEvent
    data object ErrorShown : AiConfigEvent
}

/**
 * API 配置页。
 *
 * 交互约定：输入框改的是本地状态，点「保存」才落盘；
 * 「测试连接」会先保存再发一个最小请求，避免出现「测的是旧地址」。
 */
class AiConfigViewModel(
    private val settings: AiSettings,
    private val secrets: SecretStore,
    private val client: ChatClient,
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        AiConfigUiState(
            baseUrl = settings.current.baseUrl,
            model = settings.current.model,
            visionModel = settings.current.visionModel,
            keyMasked = secrets.masked(),
        ),
    )
    val uiState: StateFlow<AiConfigUiState> = _uiState.asStateFlow()

    fun onEvent(event: AiConfigEvent) {
        when (event) {
            is AiConfigEvent.BaseUrlChanged -> _uiState.update {
                it.copy(baseUrl = event.value, testMessage = null)
            }

            is AiConfigEvent.ModelChanged -> _uiState.update {
                it.copy(model = event.value, testMessage = null)
            }

            is AiConfigEvent.VisionModelChanged -> _uiState.update {
                it.copy(visionModel = event.value, testMessage = null)
            }

            is AiConfigEvent.KeyChanged -> _uiState.update {
                it.copy(keyInput = event.value, testMessage = null)
            }

            is AiConfigEvent.PresetPicked -> _uiState.update {
                it.copy(
                    baseUrl = event.preset.baseUrl,
                    model = event.preset.model,
                    testMessage = null,
                )
            }

            AiConfigEvent.Save -> {
                persist()
                _uiState.update { it.copy(errorMessage = TransientMessage("已保存")) }
            }

            AiConfigEvent.Test -> test()

            AiConfigEvent.ClearKey -> {
                secrets.clear()
                _uiState.update {
                    it.copy(keyInput = "", keyMasked = null, testMessage = "已清除 API Key")
                }
            }

            AiConfigEvent.ErrorShown -> _uiState.update { it.copy(errorMessage = null) }
        }
    }

    private fun persist() {
        val state = _uiState.value
        settings.setBaseUrl(state.baseUrl)
        settings.setModel(state.model)
        settings.setVisionModel(state.visionModel)
        if (state.keyInput.isNotBlank()) {
            secrets.save(state.keyInput)
        }
        _uiState.update {
            it.copy(keyInput = "", keyMasked = secrets.masked())
        }
    }

    private fun test() {
        persist()
        _uiState.update { it.copy(isTesting = true, testMessage = null) }
        viewModelScope.launch {
            val result = client.ping()
            _uiState.update {
                it.copy(
                    isTesting = false,
                    testSuccess = result.isSuccess,
                    testMessage = result.fold(
                        onSuccess = { "连接成功，模型与 Key 可用" },
                        onFailure = { error -> error.message ?: "连接失败" },
                    ),
                )
            }
        }
    }

    companion object {
        fun factory(
            settings: AiSettings,
            secrets: SecretStore,
            client: ChatClient,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { AiConfigViewModel(settings, secrets, client) }
        }
    }
}
