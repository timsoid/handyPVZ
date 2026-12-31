package dev.handypvz

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.method.LinkMovementMethod
import android.util.Log
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.text.HtmlCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.button.MaterialButtonToggleGroup
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.coroutines.resume

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var wbWebView: WebView
    private lateinit var tabs: MaterialButtonToggleGroup
    private lateinit var statusIcon: ImageView
    private lateinit var loginNote: TextView
    private lateinit var loginWarning: View
    private var refreshing = false
    private var resumed = false
    private var ozonPageLoaded = false
    private var wbPageLoaded = false
    private var ozonDetectJob: Job? = null
    private var wbDetectJob: Job? = null
    private lateinit var resultText: TextView
    private lateinit var batteryDesc: TextView
    private lateinit var batteryButton: Button
    private lateinit var notifDesc: TextView
    private lateinit var notifButton: Button
    private lateinit var ordersButton: Button
    private lateinit var refreshButton: Button
    private lateinit var logoutButton: Button
    private lateinit var panelController: PanelController
    private lateinit var watchVersionView: WatchVersionStatusView
    private lateinit var watchConnectionView: WatchConnectionView
    private lateinit var updateBanner: TextView
    private var currentTab: Tab = Tab.OZON
    private var wbLoaded = false
    private var wbMainFrameError = false
    private var wbFetchJob: Job? = null

    private enum class Tab { OZON, WB }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        webView = findViewById(R.id.webView)
        wbWebView = findViewById(R.id.wbWebView)
        resultText = findViewById(R.id.resultText)
        statusIcon = findViewById(R.id.statusIcon)
        loginNote = findViewById(R.id.loginNote)
        loginWarning = findViewById(R.id.loginWarning)
        batteryDesc = findViewById(R.id.batteryDesc)
        batteryButton = findViewById(R.id.batteryButton)
        notifDesc = findViewById(R.id.notifDesc)
        notifDesc.movementMethod = LinkMovementMethod.getInstance()
        notifDesc.text = Links.routeLinks(
            this,
            HtmlCompat.fromHtml(getString(R.string.notif_access_desc), HtmlCompat.FROM_HTML_MODE_LEGACY)
        )
        notifButton = findViewById(R.id.notifButton)
        ordersButton = findViewById(R.id.ordersButton)
        refreshButton = findViewById(R.id.refreshButton)
        logoutButton = findViewById(R.id.logoutButton)
        val donateButton = findViewById<Button>(R.id.donateButton)
        val helpButton = findViewById<Button>(R.id.helpButton)
        val installWatchButton = findViewById<Button>(R.id.installWatchButton)
        panelController = PanelController(this)
        watchVersionView = WatchVersionStatusView(
            this,
            findViewById(R.id.watchVersionStatus),
            onlyWhenUpdateRequired = true
        ) {
            panelController.setWatchUpdateRequired(it)
        }.also { it.start() }
        watchConnectionView = WatchConnectionView(this, findViewById(R.id.watchConnectionStatus)).also { it.start() }

        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)
        cookieManager.setAcceptThirdPartyCookies(wbWebView, true)

        // Ozon WebView
        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.userAgentString = WebUa.clean(webView)
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        webView.webChromeClient = object : WebChromeClient() {
            override fun onReceivedTitle(view: WebView?, title: String?) {
                Log.d(TAG, "webview title: $title")
            }
        }
        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                Log.d(TAG, "onPageStarted: $url")
                ozonPageLoaded = false
                ozonDetectJob?.cancel()
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (view.url != url) return
                ozonPageLoaded = true
                if (!refreshing) renderStoredStatus()
                detectOzon()
            }

            override fun onReceivedHttpError(
                view: WebView,
                request: WebResourceRequest,
                errorResponse: WebResourceResponse
            ) {
                Log.d(TAG, "http error ${errorResponse.statusCode} for ${request.url}")
            }
        }

        // WB WebView (same process; shares the cookie jar, so logout clears only WB domains).
        wbWebView.settings.javaScriptEnabled = true
        wbWebView.settings.domStorageEnabled = true
        wbWebView.settings.userAgentString = WebUa.clean(wbWebView)
        wbWebView.webChromeClient = WebChromeClient()
        wbWebView.addJavascriptInterface(object {
            @android.webkit.JavascriptInterface
            fun onQrChanged() {
                runOnUiThread { detectWb() }
            }
        }, "WbBridge")
        wbWebView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                wbMainFrameError = false
                wbPageLoaded = false
                wbDetectJob?.cancel()
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (view.url != url) return
                wbPageLoaded = true
                // The user may have just logged in (or out): re-evaluate without reloading.
                detectWb()
                // Re-read the QR when the modal opens/changes, without a manual refresh.
                if (isMarketplacePage(url, "www.wildberries.ru", "/lk/myorders/delivery")) {
                    view.evaluateJavascript(WbCodeExtractor.OBSERVE_JS, null)
                }
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) wbMainFrameError = true
            }
        }

        ordersButton.setOnClickListener {
            if (currentTab == Tab.WB) {
                ensureWbLoaded()
                wbWebView.loadUrl(WbFetcher.DELIVERY_URL)
            } else {
                webView.loadUrl(ORDER_LIST_URL)
            }
        }
        refreshButton.setOnClickListener {
            if (currentTab == Tab.WB) refreshWb() else refreshOzon(notify = true)
        }
        logoutButton.setOnClickListener {
            val wb = currentTab == Tab.WB
            MaterialAlertDialogBuilder(this, R.style.ThemeOverlay_HandyPVZ_Dialog)
                .setTitle(if (wb) R.string.logout_wb_title else R.string.logout_dialog_title)
                .setMessage(if (wb) R.string.logout_wb_message else R.string.logout_dialog_message)
                .setNegativeButton(R.string.logout_dialog_cancel, null)
                .setPositiveButton(R.string.logout_dialog_confirm) { _, _ ->
                    if (wb) clearWbSession() else clearOzonSession()
                }
                .show()
        }

        donateButton.setOnClickListener { Links.open(this, DONATE_URL) }
        helpButton.setOnClickListener { showHelp() }
        installWatchButton.setOnClickListener { WatchInstallSheet(this).show() }
        updateBanner = findViewById(R.id.updateBanner)
        updateBanner.setOnClickListener { (updateBanner.tag as? String)?.let { Links.open(this, it) } }

        // Keep the panel content clear of the gesture/navigation bar
        val bottomPanel = findViewById<View>(R.id.bottomPanel)
        val panelBottomPadding = bottomPanel.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(bottomPanel) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.updatePadding(bottom = panelBottomPadding + bars.bottom)
            insets
        }

        tabs = findViewById(R.id.marketplaceTabs)
        val tabsTopPadding = tabs.paddingTop
        ViewCompat.setOnApplyWindowInsetsListener(tabs) { view, insets ->
            view.updatePadding(top = tabsTopPadding + insets.getInsets(WindowInsetsCompat.Type.systemBars()).top)
            insets
        }
        findViewById<View>(R.id.tabWb).visibility = View.VISIBLE
        tabs.addOnButtonCheckedListener { _, buttonId, checked ->
            if (!checked) return@addOnButtonCheckedListener
            applyTab(if (buttonId == R.id.tabWb) Tab.WB else Tab.OZON)
        }
        tabs.check(R.id.tabOzon)

        requestNotificationPermissionIfNeeded()
        batteryButton.setOnClickListener { requestBatteryExemption() }
        notifButton.setOnClickListener { openNotificationAccessSettings() }

        if (savedInstanceState == null) {
            webView.loadUrl(ORDER_LIST_URL)
        }

    }

    private fun applyTab(tab: Tab) {
        currentTab = tab
        val ozon = tab == Tab.OZON
        webView.visibility = if (ozon) View.VISIBLE else View.GONE
        wbWebView.visibility = if (ozon) View.GONE else View.VISIBLE
        loginNote.setText(if (ozon) R.string.login_note else R.string.wb_login_note)
        logoutButton.setText(if (ozon) R.string.btn_logout else R.string.btn_logout_wb)
        if (ozon) {
            wbDetectJob?.cancel()
            refreshStoredStatus()
            detectOzon()
        } else {
            ozonDetectJob?.cancel()
            loginWarning.visibility = View.GONE
            statusIcon.setImageResource(R.drawable.ic_box)
            ensureWbLoaded()
            refreshWbStatus()
            detectWb()
        }
        updateBatteryUi()
        updateNotificationUi()
    }

    private fun ensureWbLoaded() {
        if (wbLoaded) return
        wbLoaded = true
        wbWebView.loadUrl(WbFetcher.DELIVERY_URL)
    }

    private fun refreshWbStatus() {
        lifecycleScope.launch {
            val snapshot = CodeStore.snapshot(this@MainActivity)
            showWbState(snapshot)
        }
    }

    private fun refreshWb() {
        if (wbFetchJob?.isActive == true) return
        wbDetectJob?.cancel()
        ensureWbLoaded()
        refreshButton.isEnabled = false
        resultText.setTextColor(getColor(R.color.status_warn))
        resultText.setText(R.string.status_refreshing)
        wbFetchJob = lifecycleScope.launch {
            val revision = CodeStore.snapshot(this@MainActivity).revision
            val result = WbFetcher(wbWebView).fetch(reload = true)
            refreshButton.isEnabled = true
            applyWbResultToUi(applyWbResult(result, revision))
        }
    }

    private fun detectWb() {
        if (!resumed || currentTab != Tab.WB || !wbPageLoaded || wbMainFrameError ||
            !isMarketplacePage(wbWebView.url, "www.wildberries.ru", "/lk/myorders/delivery") ||
            wbFetchJob?.isActive == true || wbDetectJob?.isActive == true) return
        wbDetectJob = lifecycleScope.launch {
            val revision = CodeStore.snapshot(this@MainActivity).revision
            val result = WbFetcher(wbWebView).fetch(reload = false)
            if (!isMarketplacePage(wbWebView.url, "www.wildberries.ru", "/lk/myorders/delivery")) return@launch
            // Missing or undecodable QR is ambiguous, and should not replace a stored status.
            if (result !is WbFetchResult.CodeUnavailable) applyWbResultToUi(applyWbResult(result, revision))
        }
    }

    private suspend fun applyWbResult(result: WbFetchResult, revision: Long): Int? {
        return when {
            result is WbFetchResult.Success -> {
                val previous = CodeStore.snapshot(this)
                val stored = previous.wb
                if (previous.wbState != "ready" || stored == null || stored.qrData != result.qrData ||
                    stored.pickupCode.orEmpty() != result.pickupCode || stored.isStale()) {
                    if (CodeStore.saveWb(this, result.qrData, pickupCode = result.pickupCode, expectedRevision = revision)) {
                        WearSync.pushSnapshot(this)
                    }
                }
                WbAutoRefreshScheduler.schedule(this)
                null
            }
            wbMainFrameError -> R.string.wb_network_error
            result is WbFetchResult.LoginRequired -> {
                if (CodeStore.clearWb(this, "login_required", revision)) WearSync.pushSnapshot(this)
                null
            }
            result is WbFetchResult.NoOrder -> {
                if (CodeStore.clearWb(this, if (result.hasInTransit) "in_transit" else "no_order", revision)) {
                    WearSync.pushSnapshot(this)
                }
                null
            }
            else -> R.string.wb_fetch_failed
        }
    }

    private fun applyWbResultToUi(errorText: Int?) {
        if (currentTab != Tab.WB) return
        if (errorText != null) {
            resultText.setTextColor(getColor(R.color.status_err))
            resultText.text = getString(errorText)
        } else {
            refreshWbStatus()
        }
    }

    private fun showWbState(snapshot: CodeSnapshot) {
        val state = snapshot.wbState
        statusIcon.setImageResource(R.drawable.ic_box)
        loginWarning.visibility = View.GONE
        when (state) {
            "ready" -> {
                loginNote.visibility = View.GONE
                val wb = snapshot.wb
                val code = wb?.pickupCode?.takeIf { it.isNotBlank() }
                val date = wb?.let(::wbDate)
                val stale = wb?.isStale() ?: false
                resultText.text = if (code != null && date != null) {
                    getString(R.string.status_code, code, date) +
                        if (stale) getString(R.string.status_stale) else ""
                } else {
                    getString(R.string.wb_ready)
                }
                resultText.setTextColor(getColor(if (stale) R.color.status_warn else R.color.status_ok))
            }
            "no_order", "in_transit" -> {
                loginNote.setText(R.string.status_logged_in_orders)
                loginNote.visibility = View.VISIBLE
                resultText.setTextColor(getColor(R.color.status_idle))
                resultText.setText(R.string.wb_no_orders)
            }
            "login_required" -> {
                loginNote.setText(R.string.wb_login_note)
                loginNote.visibility = View.VISIBLE
                resultText.setTextColor(getColor(R.color.status_warn))
                resultText.setText(R.string.wb_login_required)
            }
            else -> {
                loginNote.setText(R.string.wb_login_note)
                loginNote.visibility = View.VISIBLE
                resultText.setTextColor(getColor(R.color.status_warn))
                resultText.setText(R.string.wb_no_code)
            }
        }
    }

    private fun wbDate(wb: StoredWbCode): String? {
        val dateMs = wb.expiresAt ?: wb.savedAt ?: return null
        return java.time.Instant.ofEpochMilli(dateMs).atZone(MSK)
            .format(DateTimeFormatter.ofPattern("dd.MM.yyyy"))
    }

    private fun refreshOzon(notify: Boolean) {
        if (refreshing) return
        ozonDetectJob?.cancel()
        refreshing = true
        setLoginRequired(false)
        resultText.setTextColor(getColor(R.color.status_warn))
        resultText.text = getString(R.string.status_refreshing)
        lifecycleScope.launch {
            val today = LocalDate.now(MSK).toEpochDay()
            val result = OzonFetcher(this@MainActivity).fetch()
            refreshing = false
            when (result) {
                is FetchResult.Success -> {
                    CodeStore.saveCode(this@MainActivity, result.code, today)
                    WearSync.push(this@MainActivity, result.code, today)
                    if (currentTab == Tab.OZON) {
                        showState(StoredCode(result.code, today), hasOrder = true, loggedIn = true)
                    }
                }
                is FetchResult.NoOrder -> {
                    if (CodeStore.markNoOrder(this@MainActivity)) WearSync.pushNoCode(this@MainActivity)
                    if (currentTab == Tab.OZON) renderStoredStatus()
                }
                is FetchResult.CodeUnavailable -> {
                    val snapshot = CodeStore.snapshot(this@MainActivity)
                    if (currentTab == Tab.OZON) {
                        if (snapshot.ozonState == "ready" && snapshot.ozonHasOrder &&
                            snapshot.ozon?.epochDay == today) {
                            showState(snapshot.ozon, true, ozonState = snapshot.ozonState)
                        } else {
                            resultText.setTextColor(getColor(R.color.status_warn))
                            resultText.text = getString(R.string.status_code_unavailable)
                        }
                    }
                }
                is FetchResult.SessionExpired -> {
                    val wasActive = CodeStore.isOzonSessionActive(this@MainActivity)
                    CodeStore.markOzonSessionExpired(this@MainActivity)
                    if (currentTab == Tab.OZON) showLoginRequired()
                    if (notify && wasActive) Notifier.sessionExpired(this@MainActivity)
                }
                else -> {
                    if (currentTab == Tab.OZON) {
                        resultText.setTextColor(getColor(R.color.status_err))
                        resultText.text = getString(R.string.result_missing)
                    }
                    if (notify) Notifier.fetchFailed(this@MainActivity)
                }
            }
            detectOzon()
        }
    }

    /** Inspect only the already loaded order page; never reload it or create another WebView. */
    private fun detectOzon() {
        if (!resumed || currentTab != Tab.OZON || !ozonPageLoaded || refreshing ||
            !isMarketplacePage(webView.url, "www.ozon.ru", "/my/orderlist") ||
            ozonDetectJob?.isActive == true) return
        ozonDetectJob = lifecycleScope.launch {
            val confirmation = OzonNoOrderConfirmation()
            for ((index, waitMs) in longArrayOf(0L, 1_000L, 1_500L, 2_500L, 2_000L).withIndex()) {
                delay(waitMs)
                if (!resumed || currentTab != Tab.OZON || !ozonPageLoaded || refreshing ||
                    !isMarketplacePage(webView.url, "www.ozon.ru", "/my/orderlist")) return@launch
                val raw = withTimeoutOrNull(800L) {
                    suspendCancellableCoroutine<String> { continuation ->
                        webView.evaluateJavascript(OzonCodeExtractor.JS) {
                            if (continuation.isActive) continuation.resume(it)
                        }
                    }
                }
                if (raw == null) {
                    confirmation.observe(null)
                    continue
                }
                if (!isMarketplacePage(webView.url, "www.ozon.ru", "/my/orderlist")) return@launch
                val result = OzonCodeExtractor.parse(raw)
                if (result is OzonCodeExtractor.Extract.Code) {
                    val today = LocalDate.now(MSK).toEpochDay()
                    if (CodeStore.saveObservedCode(this@MainActivity, result.value, today)) {
                        // Also sends the legacy message for watches that do not support snapshots.
                        WearSync.push(this@MainActivity, result.value, today)
                    }
                    if (currentTab == Tab.OZON) showState(StoredCode(result.value, today), true, loggedIn = true)
                    return@launch
                }
                confirmation.observe(result)
                if (index >= 3 && confirmation.confirmed() && OzonAuth.isLoggedIn()) {
                    if (CodeStore.markNoOrder(this@MainActivity)) WearSync.pushNoCode(this@MainActivity)
                    if (currentTab == Tab.OZON) renderStoredStatus()
                    return@launch
                }
            }
        }
    }

    private fun isMarketplacePage(url: String?, host: String, path: String): Boolean {
        val uri = url?.let(Uri::parse) ?: return false
        return uri.scheme == "https" && uri.host.equals(host, ignoreCase = true) &&
            (uri.path == path || uri.path == "$path/")
    }

    /** Debug-only: fake a pickup order in both marketplaces and push it to the watch. */
    private fun injectTestCodes() {
        val today = LocalDate.now(MSK).toEpochDay()
        val ozonCode = TEST_OZON_CODE
        val wbQr = TEST_WB_QR
        lifecycleScope.launch {
            CodeStore.saveCode(this@MainActivity, ozonCode, today)
            CodeStore.saveWb(this@MainActivity, wbQr, pickupCode = "123456")
            WearSync.pushSnapshot(this@MainActivity)
            resultText.setTextColor(getColor(R.color.status_ok))
            resultText.text = getString(R.string.test_injected, ozonCode)
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (currentTab == Tab.WB) {
            refreshWbStatus()
            detectWb()
        } else {
            refreshStoredStatus()
            detectOzon()
        }
        updateBatteryUi()
        updateNotificationUi()
        panelController.sync()
        WearSync.requestWatchVersion(this)
        watchConnectionView.refresh()
        checkForUpdate()
    }

    override fun onPause() {
        resumed = false
        ozonDetectJob?.cancel()
        wbDetectJob?.cancel()
        super.onPause()
    }

    private fun checkForUpdate() {
        lifecycleScope.launch {
            UpdateChecker.check(this@MainActivity)?.let { update ->
                updateBanner.text = getString(R.string.update_available, update.version)
                updateBanner.tag = update.url
                updateBanner.visibility = View.VISIBLE
            }
        }
    }

    private fun showHelp() {
        val dialog = BottomSheetDialog(this, R.style.ThemeOverlay_HandyPVZ_BottomSheet)
        val content = layoutInflater.inflate(R.layout.sheet_help, null)
        content.findViewById<View>(R.id.helpGithub).setOnClickListener { Links.open(this, GITHUB_URL) }
        content.findViewById<View>(R.id.helpTelegram).setOnClickListener { Links.open(this, TELEGRAM_GROUP_URL) }
        content.findViewById<View>(R.id.helpTestCodes).setOnClickListener {
            dialog.dismiss()
            injectTestCodes()
        }
        content.findViewById<TextView>(R.id.helpVersion).text =
            getString(R.string.help_version, BuildConfig.VERSION_NAME)
        dialog.setContentView(content)
        dialog.behavior.apply {
            state = BottomSheetBehavior.STATE_EXPANDED
            skipCollapsed = true
        }
        dialog.show()
    }

    private fun clearOzonSession() {
        ozonDetectJob?.cancel()
        ozonPageLoaded = false
        webView.stopLoading()
        clearMarketplaceCookies(OZON_COOKIE_HOSTS, OZON_COOKIE_DOMAIN)
        clearWebStorage(webView)
        webView.clearHistory()
        webView.clearCache(true)
        lifecycleScope.launch {
            CodeStore.clearOrder(this@MainActivity)
            WearSync.pushNoCode(this@MainActivity)
            if (currentTab == Tab.OZON) {
                resultText.setTextColor(getColor(R.color.status_warn))
                resultText.text = getString(R.string.status_session_cleared)
            }
            webView.loadUrl(ORDER_LIST_URL)
        }
    }

    private fun clearWbSession() {
        wbFetchJob?.cancel()
        wbDetectJob?.cancel()
        wbPageLoaded = false
        refreshButton.isEnabled = false
        wbWebView.stopLoading()
        clearMarketplaceCookies(WB_COOKIE_HOSTS, WB_COOKIE_DOMAIN)
        clearWebStorage(wbWebView)
        wbWebView.clearHistory()
        wbWebView.clearCache(true)
        lifecycleScope.launch {
            CodeStore.clearWb(this@MainActivity, "login_required")
            WearSync.pushSnapshot(this@MainActivity)
            refreshButton.isEnabled = true
            if (currentTab == Tab.WB) {
                resultText.setTextColor(getColor(R.color.status_warn))
                resultText.text = getString(R.string.wb_session_cleared)
            }
            wbWebView.loadUrl(WbFetcher.DELIVERY_URL)
        }
    }

    /**
     * CookieManager.getCookie() returns only name=value pairs (no Domain attribute), so expire each
     * known cookie name both as a host-only cookie and with an explicit Domain for every relevant
     * marketplace host (including the leading-dot root form).
     */
    private fun clearMarketplaceCookies(hosts: List<String>, rootDomain: String) {
        val cm = CookieManager.getInstance()
        val names = linkedSetOf<String>()
        for (host in hosts + rootDomain) {
            val raw = cm.getCookie("https://$host/").orEmpty()
            for (pair in raw.split(';')) {
                val name = pair.substringBefore('=').trim()
                if (name.isNotEmpty()) names += name
            }
        }
        for (name in names) {
            for (host in hosts + rootDomain) {
                val url = "https://$host/"
                cm.setCookie(url, "$name=; Max-Age=0; Path=/")
                cm.setCookie(url, "$name=; Max-Age=0; Path=/; Domain=$host")
            }
            cm.setCookie("https://$rootDomain/", "$name=; Max-Age=0; Path=/; Domain=.$rootDomain")
        }
        cm.flush()
    }

    private fun clearWebStorage(view: WebView) {
        view.evaluateJavascript("localStorage.clear(); sessionStorage.clear();", null)
    }

    private fun isBatteryExempt(): Boolean {
        val pm = getSystemService(PowerManager::class.java)
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun updateBatteryUi() {
        val exempt = isBatteryExempt()
        val ozon = currentTab == Tab.OZON
        batteryDesc.visibility = if (ozon && !exempt) View.VISIBLE else View.GONE
        batteryButton.visibility = if (ozon && !exempt) View.VISIBLE else View.GONE
    }

    private fun requestBatteryExemption() {
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:$packageName")
        }
        try {
            startActivity(intent)
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun refreshStoredStatus() {
        lifecycleScope.launch {
            val snapshot = CodeStore.snapshot(this@MainActivity)
            if (currentTab == Tab.OZON && !refreshing) {
                showState(snapshot.ozon, snapshot.ozonHasOrder, ozonState = snapshot.ozonState)
            }
            if (snapshot.ozon != null && snapshot.ozonHasOrder) {
                WearSync.push(this@MainActivity, snapshot.ozon.code, snapshot.ozon.epochDay)
            } else if (snapshot.ozonState == "no_order") {
                WearSync.pushNoCode(this@MainActivity)
            } else {
                WearSync.pushSnapshot(this@MainActivity)
            }
        }
    }

    private fun renderStoredStatus() {
        lifecycleScope.launch {
            val snapshot = CodeStore.snapshot(this@MainActivity)
            if (currentTab == Tab.OZON && !refreshing) {
                showState(snapshot.ozon, snapshot.ozonHasOrder, ozonState = snapshot.ozonState)
            }
        }
    }

    private fun setLoginRequired(required: Boolean) {
        loginNote.visibility = if (required) View.VISIBLE else View.GONE
        loginWarning.visibility = if (required) View.VISIBLE else View.GONE
        statusIcon.setImageResource(if (required) R.drawable.ic_account else R.drawable.ic_box)
    }

    private fun showLoginRequired() {
        setLoginRequired(true)
        resultText.setTextColor(getColor(R.color.status_warn))
        resultText.text = getString(R.string.status_login_required)
    }

    private fun showNoOrders() {
        resultText.setTextColor(getColor(R.color.status_idle))
        resultText.text = getString(R.string.status_no_orders)
        loginNote.setText(R.string.status_logged_in_orders)
        loginNote.visibility = View.VISIBLE
    }

    private fun showState(
        stored: StoredCode?,
        hasOrder: Boolean,
        loggedIn: Boolean = OzonAuth.isLoggedIn(),
        ozonState: String = if (hasOrder) "ready" else "unknown"
    ) {
        if (!loggedIn) {
            showLoginRequired()
            return
        }
        setLoginRequired(false)
        if (stored == null) {
            if (ozonState == "no_order") {
                showNoOrders()
            } else {
                resultText.setTextColor(getColor(R.color.status_warn))
                resultText.text = getString(R.string.status_no_code)
            }
            return
        }
        if (!hasOrder) {
            if (ozonState == "no_order") {
                showNoOrders()
            } else {
                resultText.setTextColor(getColor(R.color.status_idle))
                resultText.text = getString(R.string.status_code_unavailable)
            }
            return
        }
        val date = LocalDate.ofEpochDay(stored.epochDay)
            .format(DateTimeFormatter.ofPattern("dd.MM.yyyy"))
        val stale = stored.epochDay != LocalDate.now(MSK).toEpochDay()
        resultText.text = getString(R.string.status_code, stored.code, date) +
            if (stale) getString(R.string.status_stale) else ""
        resultText.setTextColor(
            getColor(if (stale) R.color.status_warn else R.color.status_ok)
        )
    }

    private fun isNotificationAccessGranted(): Boolean {
        val flat = Settings.Secure.getString(
            contentResolver,
            "enabled_notification_listeners"
        ) ?: return false
        val component = ComponentName(this, OzonNotificationService::class.java).flattenToString()
        return flat.split(':').any { it == component }
    }

    private fun updateNotificationUi() {
        val granted = isNotificationAccessGranted()
        val ozon = currentTab == Tab.OZON
        notifDesc.visibility = if (ozon && !granted) View.VISIBLE else View.GONE
        notifButton.visibility = if (ozon && !granted) View.VISIBLE else View.GONE
    }

    private fun openNotificationAccessSettings() {
        startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val ozon = Bundle().also { webView.saveState(it) }
        outState.putBundle(KEY_OZON_STATE, ozon)
        if (wbLoaded) {
            val wb = Bundle().also { wbWebView.saveState(it) }
            outState.putBundle(KEY_WB_STATE, wb)
        }
        outState.putBoolean(KEY_WB_LOADED, wbLoaded)
        outState.putString(KEY_TAB, currentTab.name)
    }

    override fun onDestroy() {
        watchVersionView.stop()
        watchConnectionView.stop()
        wbFetchJob?.cancel()
        wbDetectJob?.cancel()
        ozonDetectJob?.cancel()
        webView.destroy()
        wbWebView.destroy()
        super.onDestroy()
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        super.onRestoreInstanceState(savedInstanceState)
        savedInstanceState.getBundle(KEY_OZON_STATE)?.let { webView.restoreState(it) }
        wbLoaded = savedInstanceState.getBoolean(KEY_WB_LOADED, false)
        if (wbLoaded) {
            savedInstanceState.getBundle(KEY_WB_STATE)?.let { wbWebView.restoreState(it) }
        }
        val tab = savedInstanceState.getString(KEY_TAB)
            ?.let { runCatching { Tab.valueOf(it) }.getOrNull() } ?: Tab.OZON
        tabs.check(if (tab == Tab.WB) R.id.tabWb else R.id.tabOzon)
    }

    companion object {
        private const val TAG = "MainActivity"
        private const val ORDER_LIST_URL = "https://www.ozon.ru/my/orderlist"
        private const val GITHUB_URL = "https://github.com/timsoid/handyPVZ"
        private const val TELEGRAM_GROUP_URL = "https://t.me/+jZOjtFSWPWpiODYy"
        private const val DONATE_URL = "https://pay.cloudtips.ru/p/eabd1029"
        private const val TEST_OZON_CODE = "12345678*1234"
        private const val TEST_WB_QR = "https://wb.ru/pickup/test-123456789"
        private const val KEY_OZON_STATE = "ozon_web_state"
        private const val KEY_WB_STATE = "wb_web_state"
        private const val KEY_WB_LOADED = "wb_loaded"
        private const val KEY_TAB = "tab"
        private val MSK: ZoneId = ZoneId.of("Europe/Moscow")
        private val OZON_COOKIE_HOSTS = listOf("www.ozon.ru", "id.ozon.ru")
        private const val OZON_COOKIE_DOMAIN = "ozon.ru"
        private val WB_COOKIE_HOSTS = listOf("www.wildberries.ru")
        private const val WB_COOKIE_DOMAIN = "wildberries.ru"
    }
}
