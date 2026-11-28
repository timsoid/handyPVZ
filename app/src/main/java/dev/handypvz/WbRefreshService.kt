package dev.handypvz

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import android.util.Log
import android.webkit.WebView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * One-shot WB fetch in the isolated :wb process. It owns a short-lived hidden WebView (which
 * shares the WB cookie jar with WbActivity) and reports the outcome to WbBridgeService in the
 * main process. Started only by an explicit event (watch request / WB notification), never by a
 * timer or periodic poll.
 */
class WbRefreshService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var bridge: Messenger? = null
    private var bound = false
    private var running = false
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            bridge = Messenger(service)
        }

        override fun onServiceDisconnected(name: ComponentName) {
            bridge = null
        }
    }

    override fun onCreate() {
        super.onCreate()
        bound = bindService(Intent(this, WbBridgeService::class.java), connection, Context.BIND_AUTO_CREATE)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (running) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        running = true
        scope.launch {
            val webView = WebView(this@WbRefreshService).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.userAgentString = WebUa.clean(this)
            }
            try {
                when (val result = WbFetcher(webView).fetch()) {
                    is WbFetchResult.Success -> send(WbBridgeService.SAVE, result.qrData)
                    WbFetchResult.LoginRequired -> send(WbBridgeService.LOGOUT)
                    WbFetchResult.NoOrder -> send(WbBridgeService.NO_ORDER)
                    else -> Unit
                }
            } finally {
                webView.destroy()
                running = false
                if (bound) {
                    unbindService(connection)
                    bound = false
                }
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    private fun send(what: Int, qr: String? = null) {
        val target = bridge ?: return
        try {
            target.send(Message.obtain(null, what).apply {
                if (qr != null) data = Bundle().apply { putString(WbBridgeService.QR, qr) }
            })
        } catch (e: RemoteException) {
            Log.d(TAG, "send failed: $e")
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "WbRefreshService"
    }
}
