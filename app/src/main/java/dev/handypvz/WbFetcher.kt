package dev.handypvz

import android.webkit.WebView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

sealed class WbFetchResult {
    data class Success(val qrData: String, val pickupCode: String) : WbFetchResult()
    object LoginRequired : WbFetchResult()
    data class NoOrder(val hasInTransit: Boolean) : WbFetchResult()
    object CodeUnavailable : WbFetchResult()
}

/** Runs against a WB WebView in its isolated process (never logs the QR or its contents). */
class WbFetcher(private val webView: WebView) {
    suspend fun fetch(reload: Boolean = true): WbFetchResult = withContext(Dispatchers.Main.immediate) {
        if (reload) webView.loadUrl(DELIVERY_URL)
        val outcome = withTimeoutOrNull(15_000L) {
            var loginSeen = false
            var pageLoaded = false
            var hasReady = false
            var hasInTransit = false
            var isEmpty = false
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
                if (state.login) {
                    // On an already loaded page there is no redirect to wait for, so bail out early.
                    if (!reload) return@withTimeoutOrNull WbFetchResult.LoginRequired
                    loginSeen = true
                }
                pageLoaded = pageLoaded || state.ready
                hasReady = hasReady || state.hasReady
                hasInTransit = hasInTransit || state.hasInTransit
                isEmpty = isEmpty || state.isEmpty
                // A QR is only a pickup code when a product is actually ready for handover;
                // otherwise the QR is the personal fallback that WB renders regardless.
                if (state.hasReady && state.qr.isNotEmpty()) {
                    val decoded = withContext(Dispatchers.Default) { WbCodeExtractor.decode(state.qr) }
                    if (decoded != null) return@withTimeoutOrNull WbFetchResult.Success(decoded, state.code)
                }
            }
            finalResult(loginSeen, hasReady, hasInTransit, isEmpty, pageLoaded)
        }
        outcome ?: WbFetchResult.CodeUnavailable
    }

    companion object {
        const val DELIVERY_URL = "https://www.wildberries.ru/lk/myorders/delivery"

        /** Final classification once polling ends without a successful QR decode. */
        internal fun finalResult(
            loginSeen: Boolean,
            hasReady: Boolean,
            hasInTransit: Boolean,
            isEmpty: Boolean,
            pageLoaded: Boolean
        ): WbFetchResult = when {
            loginSeen -> WbFetchResult.LoginRequired
            // A ready product was seen but its QR never decoded: keep it ambiguous.
            hasReady -> WbFetchResult.CodeUnavailable
            hasInTransit -> WbFetchResult.NoOrder(hasInTransit = true)
            isEmpty || pageLoaded -> WbFetchResult.NoOrder(hasInTransit = false)
            else -> WbFetchResult.CodeUnavailable
        }
    }
}
