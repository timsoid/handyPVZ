package dev.handypvz

import android.webkit.WebView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

sealed class WbFetchResult {
    data class Success(val qrData: String) : WbFetchResult()
    object LoginRequired : WbFetchResult()
    object NoOrder : WbFetchResult()
    object CodeUnavailable : WbFetchResult()
}

/** Runs against a WB WebView in its isolated process (never logs the QR or its contents). */
class WbFetcher(private val webView: WebView) {
    suspend fun fetch(): WbFetchResult = withContext(Dispatchers.Main.immediate) {
        webView.loadUrl(DELIVERY_URL)
        val outcome = withTimeoutOrNull(15_000L) {
            var loginSeen = false
            var readySeen = false
            repeat(10) {
                delay(1_000L)
                // evaluateJavascript callbacks may never arrive after a redirect.
                val raw = withTimeoutOrNull(800L) {
                    suspendCancellableCoroutine { continuation ->
                        webView.evaluateJavascript(WbCodeExtractor.STATE_JS) { value ->
                            if (continuation.isActive) continuation.resume(value)
                        }
                    }
                }
                val state = raw?.let(WbCodeExtractor::parseState) ?: return@repeat
                loginSeen = loginSeen || state.login
                readySeen = readySeen || state.ready
                if (state.qr.isNotEmpty()) {
                    val decoded = withContext(Dispatchers.Default) { WbCodeExtractor.decode(state.qr) }
                    if (decoded != null) return@withTimeoutOrNull WbFetchResult.Success(decoded)
                }
            }
            when {
                loginSeen -> WbFetchResult.LoginRequired
                // A fully loaded page without a QR and without a login redirect means the user
                // is authorized but has no order to pick up.
                readySeen -> WbFetchResult.NoOrder
                else -> WbFetchResult.CodeUnavailable
            }
        }
        outcome ?: WbFetchResult.CodeUnavailable
    }

    companion object {
        const val DELIVERY_URL = "https://www.wildberries.ru/lk/myorders/delivery"
    }
}
