package app.amethyst.queue

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import app.amethyst.R
import app.amethyst.ui.MainActivity

/** Tells the user a queued dictation finished, and where its words went. */
object QueueNotifier {
    private const val CHANNEL_ID = "amber_queue"
    private const val READY_ID = 2001
    private const val FAILED_ID = 2002

    fun ready(context: Context, text: String, copied: Boolean) {
        val body = if (copied) {
            context.getString(R.string.queue_ready_copied)
        } else {
            context.getString(R.string.queue_ready_body)
        }
        notify(
            context,
            READY_ID,
            context.getString(R.string.queue_ready_title),
            body,
            text,
        )
    }

    fun failed(context: Context, message: String) {
        notify(
            context,
            FAILED_ID,
            context.getString(R.string.queue_failed_title),
            message,
            message,
        )
    }

    private fun notify(context: Context, id: Int, title: String, body: String, full: String) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        createChannel(manager, context)
        val open = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(context, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
        }
        val notification = builder
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(full))
            .setSmallIcon(R.drawable.ic_amber)
            .setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .build()
        runCatching { manager.notify(id, notification) }
    }

    private fun createChannel(manager: NotificationManager, context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.queue_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = context.getString(R.string.queue_channel_description)
                setShowBadge(true)
            },
        )
    }
}
