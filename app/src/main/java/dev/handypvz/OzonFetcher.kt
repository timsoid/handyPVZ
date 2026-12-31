package dev.handypvz

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import java.util.concurrent.atomic.AtomicBoolean

sealed class FetchResult {
    data class Success(val code: String) : FetchResult()
    object SessionExpired : FetchResult()
    object NoOrder : FetchResult()
    object CodeUnavailable : FetchResult()
    object NetworkError : FetchResult()
}

class OzonFetcher(private val context: Context) {

    suspend fun fetch(): FetchResult {
        val result = withTimeoutOrNull(FETCH_TIMEOUT_MS) { fetchInternal() } ?: FetchResult.NetworkError
        if ((result is FetchResult.CodeUnavailable || result is FetchResult.NoOrder) && !OzonAuth.isLoggedIn()) {
            return FetchResult.SessionExpired
        }
        return result
    }

    private suspend fun fetchInternal(): FetchResult = withContext(Dispatchers.Main.immediate) {
        suspendCancellableCoroutine { cont ->
            val webView = WebView(context.applicationContext)
            val settings = webView.settings
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.userAgentString = WebUa.clean(webView)
            settings.cacheMode = WebSettings.LOAD_DEFAULT

            val mainHandler = Handler(Looper.getMainLooper())
            val finished = AtomicBoolean(false)
            var pageFinished = false
            var loginSeen = false
            var challengeSeen = false
            var navigation = 0
            var pollsAfterLoad = 0
            var awaitingPoll = false
            val noOrderConfirmation = OzonNoOrderConfirmation()

            fun destroyOnMain() {
                if (!finished.compareAndSet(false, true)) return
                mainHandler.post {
                    webView.stopLoading()
                    webView.destroy()
                }
            }

            fun finish(result: FetchResult) {
                if (!finished.compareAndSet(false, true)) return
                Log.d(TAG, "fetch completed: ${result.javaClass.simpleName}")
                webView.stopLoading()
                webView.destroy()
                if (cont.isActive) cont.resume(result)
            }

            webView.webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                    navigation++
                    pageFinished = false
                    loginSeen = false
                    challengeSeen = false
                    pollsAfterLoad = 0
                    awaitingPoll = false
                    noOrderConfirmation.observe(null)
                }

                override fun onPageFinished(view: WebView, url: String) {
                    Log.d(TAG, "onPageFinished: $url")
                    pageFinished = true
                }

                override fun onReceivedError(
                    view: WebView,
                    request: WebResourceRequest,
                    error: WebResourceError
                ) {
                    Log.d(
                        TAG,
                        "onReceivedError code=${error.errorCode} desc=${error.description} " +
                            "url=${request.url} main=${request.isForMainFrame}"
                    )
                    if (request.isForMainFrame) finish(FetchResult.NetworkError)
                }

                override fun onReceivedHttpError(
                    view: WebView,
                    request: WebResourceRequest,
                    errorResponse: android.webkit.WebResourceResponse
                ) {
                    Log.d(
                        TAG,
                        "onReceivedHttpError status=${errorResponse.statusCode} " +
                            "url=${request.url} main=${request.isForMainFrame}"
                    )
                    if (request.isForMainFrame) finish(FetchResult.NetworkError)
                }
            }

            CookieManager.getInstance().setAcceptCookie(true)
            webView.loadUrl(ORDER_LIST_URL)

            var attempt = 0
            val tick = object : Runnable {
                override fun run() {
                    if (finished.get()) return
                    if (awaitingPoll) noOrderConfirmation.observe(null)
                    attempt++
                    val requestAttempt = attempt
                    val requestNavigation = navigation
                    val requestedAfterLoad = pageFinished
                    awaitingPoll = true
                    webView.evaluateJavascript(OzonCodeExtractor.JS) { raw ->
                        if (finished.get() || requestNavigation != navigation || requestAttempt != attempt) return@evaluateJavascript
                        awaitingPoll = false
                        val extract = OzonCodeExtractor.parse(raw)
                        noOrderConfirmation.observe(if (requestedAfterLoad) extract else null)
                        when (extract) {
                            is OzonCodeExtractor.Extract.Code ->
                                finish(FetchResult.Success(extract.value))
                            OzonCodeExtractor.Extract.Login -> loginSeen = true
                            OzonCodeExtractor.Extract.Challenge -> challengeSeen = true
                            OzonCodeExtractor.Extract.NoOrder -> Unit
                            OzonCodeExtractor.Extract.None -> Unit
                        }
                    }
                    if (pageFinished) pollsAfterLoad++ else pollsAfterLoad = 0
                    val done = attempt >= MAX_ATTEMPTS ||
                        (loginSeen && !OzonAuth.isLoggedIn()) || challengeSeen ||
                        (pageFinished && pollsAfterLoad >= POLLS_AFTER_LOAD)
                    if (done) {
                        mainHandler.postDelayed({
                            if (!finished.get()) {
                                if (awaitingPoll) noOrderConfirmation.observe(null)
                                finish(
                                    when {
                                        loginSeen && !OzonAuth.isLoggedIn() -> FetchResult.SessionExpired
                                        challengeSeen -> FetchResult.CodeUnavailable
                                        noOrderConfirmation.confirmed() -> FetchResult.NoOrder
                                        else -> FetchResult.CodeUnavailable
                                    }
                                )
                            }
                        }, GRACE_MS)
                    } else {
                        mainHandler.postDelayed(this, POLL_MS)
                    }
                }
            }
            mainHandler.postDelayed(tick, START_DELAY_MS)

            cont.invokeOnCancellation { destroyOnMain() }
        }
    }

    companion object {
        private const val TAG = "OzonFetcher"
        private const val ORDER_LIST_URL = "https://www.ozon.ru/my/orderlist"
        private const val START_DELAY_MS = 2000L
        private const val POLL_MS = 1000L
        // The order list is a heavy SPA; a fixed short window keeps losing to slow loads. Poll
        // until the page finishes (plus several polls for late rendering) or the hard cap.
        private const val MAX_ATTEMPTS = 12
        private const val POLLS_AFTER_LOAD = 6
        private const val GRACE_MS = 500L
        private const val FETCH_TIMEOUT_MS = 16_000L
    }
}
