package dev.handypvz

import android.content.Context
import android.webkit.WebView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Shared headless WB fetch used by both the explicit [WbRefreshService] trigger and the
 * background [WbAutoRefreshWorker]. Owns a short-lived hidden WebView (sharing the WB cookie jar
 * with the visible WB tab) and writes the result to [CodeStore] before pushing a fresh snapshot
 * to the watch. WebView is created and destroyed strictly on the main thread.
 *
 * [notify] is enabled only by the background worker: it turns a state transition (new pickup
 * code, or a session that just died) into a phone notification, without spamming on every poll.
 */
object WbHeadlessFetcher {
    suspend fun fetch(context: Context, notify: Boolean = false): WbFetchResult = withContext(Dispatchers.Main) {
        val webView = WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.userAgentString = WebUa.clean(this)
        }
        try {
            val revision = CodeStore.snapshot(context).revision
            val result = WbFetcher(webView).fetch()
            when (result) {
                is WbFetchResult.Success -> {
                    val previous = CodeStore.snapshot(context)
                    val prevCode = previous.wb?.pickupCode?.takeIf { it.isNotBlank() }
                    val newCode = result.pickupCode.takeIf { it.isNotBlank() }
                    val pickupChanged = prevCode != newCode
                    val isNewOrder = previous.wbState != "ready" || pickupChanged
                    if (CodeStore.saveWb(context, result.qrData, pickupCode = result.pickupCode, expectedRevision = revision)) {
                        WearSync.pushSnapshot(context)
                        if (notify && isNewOrder) Notifier.wbOrderReady(context, result.pickupCode)
                    }
                }
                WbFetchResult.LoginRequired -> {
                    val wasActive = CodeStore.snapshot(context).wbState.let {
                        it == "ready" || it == "no_order" || it == "in_transit"
                    }
                    if (CodeStore.clearWb(context, "login_required", revision)) {
                        WearSync.pushSnapshot(context)
                        if (notify && wasActive) Notifier.wbSessionExpired(context)
                    }
                }
                is WbFetchResult.NoOrder -> {
                    if (CodeStore.clearWb(context, if (result.hasInTransit) "in_transit" else "no_order", revision)) {
                        WearSync.pushSnapshot(context)
                    }
                }
                WbFetchResult.CodeUnavailable -> Unit
            }
            result
        } finally {
            webView.stopLoading()
            webView.destroy()
        }
    }
}
