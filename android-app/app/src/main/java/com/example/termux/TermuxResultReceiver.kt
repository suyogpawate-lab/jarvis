package com.example.termux

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Receives asynchronous stdout/stderr/exitCode bundles returned by Termux's
 * com.termux.RUN_COMMAND PendingIntent callback.
 */
class TermuxResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val requestId = intent.getIntExtra(EXTRA_REQUEST_ID, -1)
        val label = intent.getStringExtra(EXTRA_REQUEST_LABEL).orEmpty()
        val resultBundle = intent.getBundleExtra(TERMUX_RESULT_BUNDLE)

        val stdout = resultBundle?.getString(RESULT_STDOUT).orEmpty()
        val stderr = resultBundle?.getString(RESULT_STDERR).orEmpty()
        val exitCode = resultBundle?.getInt(RESULT_EXIT_CODE, -1) ?: -1
        val errCode = resultBundle?.getInt(RESULT_ERR_CODE, 0) ?: 0
        val errMsg = resultBundle?.getString(RESULT_ERR_MSG)

        TermuxResultBus.emit(
            TermuxCommandResult(
                requestId = requestId,
                label = label,
                stdout = stdout,
                stderr = stderr,
                exitCode = exitCode,
                internalErrorCode = errCode,
                internalErrorMessage = errMsg
            )
        )
    }

    companion object {
        const val EXTRA_REQUEST_ID = "jarvis_termux_request_id"
        const val EXTRA_REQUEST_LABEL = "jarvis_termux_request_label"
        const val TERMUX_RESULT_BUNDLE = "result"
        const val RESULT_STDOUT = "stdout"
        const val RESULT_STDERR = "stderr"
        const val RESULT_EXIT_CODE = "exitCode"
        const val RESULT_ERR_CODE = "err"
        const val RESULT_ERR_MSG = "errmsg"
    }
}
