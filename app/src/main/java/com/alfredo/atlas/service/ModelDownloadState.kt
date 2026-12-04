package com.alfredo.atlas.service

import com.alfredo.atlas.llm.QwenModelPreset
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed class ModelDownloadUiState {
    data object Idle : ModelDownloadUiState()
    data class Downloading(
        val preset: QwenModelPreset,
        val percent: Int,
        val downloadedBytes: Long,
        val totalBytes: Long
    ) : ModelDownloadUiState()
    data class Completed(val fileName: String, val sizeLabel: String) : ModelDownloadUiState()
    data class Failed(val message: String) : ModelDownloadUiState()
}

object ModelDownloadStateHolder {
    private val _state = MutableStateFlow<ModelDownloadUiState>(ModelDownloadUiState.Idle)
    val state: StateFlow<ModelDownloadUiState> = _state.asStateFlow()

    fun update(newState: ModelDownloadUiState) {
        _state.value = newState
    }

    fun resetIfTerminal() {
        val current = _state.value
        if (current is ModelDownloadUiState.Completed || current is ModelDownloadUiState.Failed) {
            _state.value = ModelDownloadUiState.Idle
        }
    }
}
