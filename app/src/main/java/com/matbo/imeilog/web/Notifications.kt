package com.matbo.imeilog.web

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationManagerCompat

/**
 * Real Android notifications for what the web app would have shown as a web notification, such as a
 * new join request. Tapping one opens the app on the same page.
 */
object Notifications {

    const val CHANNEL = "devicelog"
    private const val CHANNEL_NAME = "DeviceLog"

    /** Carried on the tap intent so the read row can name the notification that was opened. */
    const val EXTRA_TAG = "notif_tag"

    /** A tap on a notification is a read: same id, read=true. */
    fun logOpened(context: Context, tag: String) {
        val id = tag.ifBlank { "devicelog" }
        EventLog.add(context, "notif.row", "notif", "id=" + id + " | time=" + System.currentTimeMillis() + " | read=true")
    }

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(CHANNEL) != null) return
        val channel = NotificationChannel(CHANNEL, CHANNEL_NAME, NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "طلبات الانضمام وتنبيهات الفريق"
            enableVibration(true)
        }
        manager.createNotificationChannel(channel)
    }

    fun show(context: Context, title: String, body: String, tag: String) {
        ensureChannel(context)
        val id = tag.ifBlank { "devicelog" }
        // notif.row: the notification exists, with the moment it was posted and read=false. The tap
        // writes the same id with read=true, so "posted and never opened" is visible in the log.
        EventLog.add(context, "notif.row", "notif", "id=" + id + " | time=" + System.currentTimeMillis() + " | read=false")
        val open = Intent(context, WebShellActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            // The tag travels with the tap, so the read row names the same notification the post row did.
            putExtra(EXTRA_TAG, id)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        val pending = PendingIntent.getActivity(context, id.hashCode(), open, flags)
        val text = body.ifBlank { title }
        val notification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(context, CHANNEL)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
        }.apply {
            setContentTitle(title.ifBlank { CHANNEL_NAME })
            setContentText(text)
            setSmallIcon(android.R.drawable.stat_notify_chat)
            setAutoCancel(true)
            setContentIntent(pending)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                @Suppress("DEPRECATION")
                setPriority(Notification.PRIORITY_DEFAULT)
            }
        }.build()
        runCatching {
            NotificationManagerCompat.from(context).notify(id, 1, notification)
        }
    }
}
