package dev.handypvz

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId

class OzonNotificationService : NotificationListenerService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var lastFetchMs = 0L
    private var lastWbFetchMs = 0L

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        when {
            isOzonPackage(sbn.packageName) -> {
                Log.d(TAG, "ozon notification from ${sbn.packageName}")
                if (System.currentTimeMillis() - lastFetchMs < DEBOUNCE_MS) {
                    Log.d(TAG, "debounced")
                    return
                }
                lastFetchMs = System.currentTimeMillis()
                scope.launch { fetchAndPush() }
            }
            sbn.packageName == WB_APP -> {
                Log.d(TAG, "wb notification from ${sbn.packageName}")
                if (System.currentTimeMillis() - lastWbFetchMs < DEBOUNCE_MS) {
                    Log.d(TAG, "wb debounced")
                    return
                }
                lastWbFetchMs = System.currentTimeMillis()
                scope.launch { refreshWbIfLoggedIn() }
            }
        }
    }

    private suspend fun refreshWbIfLoggedIn() {
        val state = CodeStore.snapshot(applicationContext).wbState
        // "in_transit" must also refresh: an order on its way can become ready, and that is
        // exactly when the WB app posts a "ready for pickup" notification.
        if (state != "ready" && state != "no_order" && state != "in_transit") return
        WbRefreshService.requestRefresh(applicationContext)
        Log.d(TAG, "triggered WB refresh on notification (state=$state)")
    }

    private suspend fun fetchAndPush() {
        val today = LocalDate.now(MSK).toEpochDay()
        when (val result = OzonFetcher(applicationContext).fetch()) {
            is FetchResult.Success -> {
                val appeared = !CodeStore.getHasOrder(applicationContext)
                CodeStore.saveCode(applicationContext, result.code, today)
                WearSync.push(applicationContext, result.code, today)
                if (appeared) Notifier.orderReady(applicationContext)
                Log.d(TAG, "fetched code on notification")
            }
            is FetchResult.NoOrder -> {
                if (CodeStore.markNoOrder(applicationContext)) WearSync.pushNoCode(applicationContext)
                Log.d(TAG, "no order to pick up on notification")
            }
            is FetchResult.CodeUnavailable -> {
                Log.d(TAG, "code unavailable on notification")
            }
            is FetchResult.SessionExpired -> {
                val wasActive = CodeStore.isOzonSessionActive(applicationContext)
                CodeStore.markOzonSessionExpired(applicationContext)
                if (wasActive) Notifier.sessionExpired(applicationContext)
                Log.d(TAG, "session expired on notification (wasActive=$wasActive)")
            }
            is FetchResult.NetworkError -> {
                Log.d(TAG, "network error on notification")
            }
        }
    }

    private fun isOzonPackage(pkg: String): Boolean =
        pkg == OZON_APP || pkg == OZON_FRESH

    companion object {
        private const val TAG = "OzonNotification"
        private const val OZON_APP = "ru.ozon.app.android"
        private const val OZON_FRESH = "ru.ozon.fresh"
        private const val WB_APP = "com.wildberries.ru"
        private const val DEBOUNCE_MS = 60_000L
        private val MSK: ZoneId = ZoneId.of("Europe/Moscow")
    }
}
