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

/** Runs against a WB WebView (never logs the QR or its contents). */
class WbFetcher(private val webView: WebView) {
    suspend fun fetch(reload: Boolean = true): WbFetchResult = withContext(Dispatchers.Main.immediate) {
        if (reload) webView.loadUrl(DELIVERY_URL)
        val outcome = withTimeoutOrNull(15_000L) {
            val observations = WbObservationTracker()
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
                val state = raw?.let(WbCodeExtractor::parseState)
                if (state == null || !state.ready) {
                    observations.observe(null)
                    return@repeat
                }
                if (state.login) {
                    // On an already loaded page there is no redirect to wait for, so bail out early.
                    if (!reload) return@withTimeoutOrNull WbFetchResult.LoginRequired
                }
                observations.observe(
                    WbFetcher.finalResult(state.login, state.hasReady, state.hasInTransit, state.isEmpty, state.hasUnknown),
                    state.hasReady
                )
                if (state.login) return@repeat
                // A QR is only a pickup code when a product is actually ready for handover;
                // otherwise the QR is the personal fallback that WB renders regardless.
                if (state.hasReady && state.qr.isNotEmpty()) {
                    val decoded = withContext(Dispatchers.Default) { WbCodeExtractor.decode(state.qr) }
                    if (decoded != null) return@withTimeoutOrNull WbFetchResult.Success(decoded, state.code)
                }
            }
            observations.result()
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
            hasUnknown: Boolean = false
        ): WbFetchResult = when {
            loginSeen -> WbFetchResult.LoginRequired
            // A ready product was seen but its QR never decoded: keep it ambiguous.
            hasReady -> WbFetchResult.CodeUnavailable
            // An unknown card might also be a pickup; don't clear its saved QR.
            hasUnknown -> WbFetchResult.CodeUnavailable
            hasInTransit -> WbFetchResult.NoOrder(hasInTransit = true)
            isEmpty -> WbFetchResult.NoOrder(hasInTransit = false)
            else -> WbFetchResult.CodeUnavailable
        }
    }
}

/** A transient skeleton/unknown status can recover, but a seen ready order is never cleared. */
internal class WbObservationTracker {
    private var readySeen = false
    private var last: WbFetchResult? = null
    private var consecutive = 0

    fun observe(result: WbFetchResult?, hasReady: Boolean = false) {
        readySeen = readySeen || hasReady
        consecutive = if (result != null && result == last) consecutive + 1 else if (result != null) 1 else 0
        last = result
    }

    fun result(): WbFetchResult = when {
        last == WbFetchResult.LoginRequired && consecutive >= 3 -> WbFetchResult.LoginRequired
        readySeen -> WbFetchResult.CodeUnavailable
        last is WbFetchResult.NoOrder && consecutive >= 3 -> last!!
        else -> WbFetchResult.CodeUnavailable
    }
}
