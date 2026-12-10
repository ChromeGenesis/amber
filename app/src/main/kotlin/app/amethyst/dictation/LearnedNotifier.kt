package app.amethyst.dictation

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import app.amethyst.AmethystApp
import app.amethyst.R
import app.amethyst.core.text.PersonalDictionary
import app.amethyst.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * The ten-second window after a correction is learned: a quiet notification names what
 * was learned ("thread mom" -> "Trademum Insight") with an Undo action. Doing nothing
 * keeps the entry - the notification times out on its own; Undo takes the announced
 * heard forms back out. Without the notification permission the entry is simply kept:
 * learning never depends on being able to show it.
 */
class LearnedNotifier(private val context: Context) {

    private val manager: NotificationManager? get() = context.getSystemService(NotificationManager::class.java)

    fun canNotify(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return manager?.areNotificationsEnabled() == true
    }

    /** Announces [learned] (heard -> preferred pairs); false when notifications are not allowed. */
    fun post(learned: List<Pair<String, String>>): Boolean {
        val manager = manager ?: return false
        if (!canNotify() || learned.isEmpty()) return false
        createChannel(manager)
        val shown = learned.take(2).joinToString("\n") { context.getString(R.string.learned_entry, it.first, it.second) }
        val more = learned.size - 2
        val body = if (more > 0) {
            shown + "\n" + context.resources.getQuantityString(R.plurals.learned_more, more, more)
        } else {
            shown
        }
        val undo = PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            Intent(context, DictionaryUndoReceiver::class.java)
                .setAction(ACTION_UNDO)
                .putExtra(EXTRA_HEARD, learned.map { it.first }.toTypedArray()),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val open = PendingIntent.getActivity(
            context,
            REQUEST_CODE,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle(context.getString(R.string.learned_title))
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setSmallIcon(R.drawable.ic_amber)
            .setContentIntent(open)
            .addAction(R.drawable.ic_amber, context.getString(R.string.learned_undo), undo)
            .setAutoCancel(true)
            .setTimeoutAfter(TIMEOUT_MS.toLong())
            .build()
        return runCatching { manager.notify(NOTIFICATION_ID, notification) }
            .onFailure { Log.w("Amber", "learned notification not posted: ${it.javaClass.simpleName}") }
            .isSuccess
    }

    fun cancel() {
        runCatching { manager?.cancel(NOTIFICATION_ID) }
    }

    private fun createChannel(manager: NotificationManager) {
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.learned_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply { description = context.getString(R.string.learned_channel_description) },
        )
    }

    companion object {
        const val CHANNEL_ID = "amber_dictionary"
        const val NOTIFICATION_ID = 1003
        const val REQUEST_CODE = 1003
        const val ACTION_UNDO = "app.amethyst.UNDO_LEARNED"
        const val EXTRA_HEARD = "heard"
        const val TIMEOUT_MS = 10_000
    }
}

/** The Undo action's other end: takes the announced heard forms back out of the dictionary. */
class DictionaryUndoReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val heard = intent.getStringArrayExtra(LearnedNotifier.EXTRA_HEARD)?.toList().orEmpty()
        if (heard.isEmpty()) return
        val graph = AmethystApp.graph(context)
        CoroutineScope(Dispatchers.IO).launch {
            graph.settingsStore.update {
                it.copy(personalDictionary = PersonalDictionary.withoutHeard(it.personalDictionary, heard))
            }
        }
        LearnedNotifier(context).cancel()
        Log.i("Amber", "dictionary undo: ${heard.size} correction(s) removed")
    }
}
