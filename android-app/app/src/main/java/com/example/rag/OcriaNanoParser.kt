package com.example.rag

import android.content.Context
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Lazy, single-worker OCRia-nano-1.5 bridge.
 *
 * LiteParse WASM and the model files run locally. The model weights are fetched
 * from the official Hugging Face release on first OCR use and verified by LiteParse.
 * Keeping one WebView alive avoids repeatedly loading the WASM runtime and weights.
 */
internal object OcriaNanoParser {
    private val mutex = Mutex()
    private val callbackLock = Any()
    @Volatile private var webView: WebView? = null
    @Volatile private var pageReady = CompletableDeferred<Unit>()
    private var pending: kotlinx.coroutines.CancellableContinuation<String>? = null

    suspend fun parse(context: Context, bytes: ByteArray): String = mutex.withLock {
        require(bytes.isNotEmpty()) { "Cannot OCR an empty document." }
        val view = withContext(Dispatchers.Main.immediate) { getOrCreateWebView(context) }
        pageReady.await()
        withContext(Dispatchers.Main.immediate) {
            suspendCancellableCoroutine { continuation ->
                synchronized(callbackLock) { pending = continuation }
                continuation.invokeOnCancellation {
                    synchronized(callbackLock) {
                        if (pending === continuation) pending = null
                    }
                }
                val encoded = Base64.encodeToString(bytes, Base64.NO_WRAP)
                view.evaluateJavascript("window.jarvisParseBase64('$encoded')", null)
            }
        }
    }

    private fun getOrCreateWebView(context: Context): WebView {
        webView?.let { return it }
        pageReady = CompletableDeferred()
        val view = WebView(context.applicationContext)
        view.settings.javaScriptEnabled = true
        view.settings.domStorageEnabled = true
        view.settings.allowFileAccess = true
        view.settings.cacheMode = WebSettings.LOAD_DEFAULT
        view.addJavascriptInterface(this, "JarvisOCR")
        view.webViewClient = WebViewClient()
        webView = view
        view.loadUrl("file:///android_asset/ocria/index.html")
        return view
    }

    @JavascriptInterface
    fun onReady() {
        pageReady.complete(Unit)
    }

    @JavascriptInterface
    fun onResult(text: String) {
        deliver { it.resume(text) }
    }

    @JavascriptInterface
    fun onFailure(message: String) {
        val error = IllegalStateException(message.take(500))
        pageReady.completeExceptionally(error)
        deliver { it.resumeWithException(error) }
    }

    private fun deliver(block: (kotlinx.coroutines.CancellableContinuation<String>) -> Unit) {
        val continuation = synchronized(callbackLock) {
            pending.also { pending = null }
        } ?: return
        if (continuation.isActive) block(continuation)
    }
}
