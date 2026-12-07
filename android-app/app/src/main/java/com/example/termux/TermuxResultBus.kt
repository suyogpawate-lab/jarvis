package com.example.termux

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

data class TermuxCommandResult(
    val requestId: Int,
    val label: String,
    val stdout: String,
    val stderr: String,
    val exitCode: Int,
    val internalErrorCode: Int,
    val internalErrorMessage: String?
) {
    val isSuccess: Boolean get() = exitCode == 0 && internalErrorCode == 0
}

object TermuxResultBus {
    private val _results = MutableSharedFlow<TermuxCommandResult>(
        replay = 0,
        extraBufferCapacity = 64
    )
    val results: SharedFlow<TermuxCommandResult> = _results.asSharedFlow()

    fun emit(result: TermuxCommandResult) {
        _results.tryEmit(result)
    }
}
