package dev.handypvz

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * One-shot WB fetch started only by an explicit event (watch request / WB notification). The
 * actual headless fetch lives in [WbHeadlessFetcher]; this service only guards against overlap.
 */
class WbRefreshService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (running) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        running = true
        scope.launch {
            try {
                WbHeadlessFetcher.fetch(this@WbRefreshService)
            } finally {
                running = false
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "WbRefreshService"

        fun requestRefresh(context: Context) {
            try {
                context.startService(Intent(context, WbRefreshService::class.java))
            } catch (e: Exception) {
                Log.d(TAG, "WB refresh not started: $e")
            }
        }
    }
}
