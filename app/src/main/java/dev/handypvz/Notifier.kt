package dev.handypvz

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

object Notifier {

    private const val PROBLEMS_CHANNEL_ID = "handypvz_problems"
    private const val ORDERS_CHANNEL_ID = "handypvz_orders"
    private const val PROBLEMS_NOTIF_ID = 1001
    private const val ORDERS_NOTIF_ID = 1002

    fun createChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        val problems = NotificationChannel(
            PROBLEMS_CHANNEL_ID,
            context.getString(R.string.notif_channel),
            NotificationManager.IMPORTANCE_HIGH
        )
        problems.description = context.getString(R.string.notif_channel_desc)
        val orders = NotificationChannel(
            ORDERS_CHANNEL_ID,
            context.getString(R.string.notif_orders_channel),
            NotificationManager.IMPORTANCE_HIGH
        )
        orders.description = context.getString(R.string.notif_orders_channel_desc)
        manager.createNotificationChannel(problems)
        manager.createNotificationChannel(orders)
    }

    fun sessionExpired(context: Context) =
        show(
            context, PROBLEMS_CHANNEL_ID, PROBLEMS_NOTIF_ID,
            context.getString(R.string.notif_session_title),
            context.getString(R.string.notif_session_text)
        )

    fun wbSessionExpired(context: Context) =
        show(
            context, PROBLEMS_CHANNEL_ID, PROBLEMS_NOTIF_ID,
            context.getString(R.string.notif_wb_session_title),
            context.getString(R.string.notif_wb_session_text)
        )

    fun fetchFailed(context: Context) =
        show(
            context, PROBLEMS_CHANNEL_ID, PROBLEMS_NOTIF_ID,
            context.getString(R.string.notif_fail_title),
            context.getString(R.string.notif_fail_text)
        )

    fun orderReady(context: Context) =
        show(
            context, ORDERS_CHANNEL_ID, ORDERS_NOTIF_ID,
            context.getString(R.string.notif_order_title),
            context.getString(R.string.notif_order_text)
        )

    fun wbOrderReady(context: Context, pickupCode: String?) {
        val text = pickupCode?.takeIf { it.isNotBlank() }
            ?.let { context.getString(R.string.notif_wb_order_text_code, it) }
            ?: context.getString(R.string.notif_wb_order_text)
        show(
            context, ORDERS_CHANNEL_ID, ORDERS_NOTIF_ID,
            context.getString(R.string.notif_wb_order_title),
            text
        )
    }

    private fun show(context: Context, channelId: String, notifId: Int, title: String, text: String) {
        val intent = Intent(context, MainActivity::class.java)
        val pi = PendingIntent.getActivity(
            context, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_stat_barcode)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(notifId, notification)
        } catch (_: SecurityException) {
        }
    }
}
