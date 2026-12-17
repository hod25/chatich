package com.hod.chatarchive

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

object Notify {
    const val RUNNING_ID = 1
    private const val STALE_ID = 2
    private const val STALE_MS = 2 * 24 * 60 * 60 * 1000L

    fun running(context: Context, restoring: Boolean = false): Notification {
        channel(context, "running", tr("גיבוי פעיל", "Backup in progress"), NotificationManager.IMPORTANCE_LOW)
        val title = if (restoring) tr("מעתיק את הגיבוי לטלפון", "Copying the backup to this phone") else tr("מגבה את הצ'אטים", "Backing up your chats")
        return build(context, "running", title, null).setOngoing(true).build()
    }

    /** Only after two days without a good backup, so one night away from home stays quiet. */
    fun warnIfStale(context: Context) {
        val prefs = Prefs(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        if (prefs.lastSuccess == 0L || System.currentTimeMillis() - prefs.lastSuccess < STALE_MS) {
            manager.cancel(STALE_ID)
            return
        }
        channel(context, "problem", tr("בעיה בגיבוי", "Backup problems"), NotificationManager.IMPORTANCE_DEFAULT)
        val why = (prefs.lastError ?: prefs.serverProblem)?.let(Texts::pick) ?: tr("WhatsApp לא יצרה גיבוי חדש.", "WhatsApp has not made a new backup.")
        manager.notify(STALE_ID, build(context, "problem", tr("יומיים בלי גיבוי", "Two days without a backup"), why).build())
    }

    private fun channel(context: Context, id: String, name: String, importance: Int) =
        context.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(id, name, importance))

    private fun build(context: Context, channel: String, title: String, text: String?) =
        Notification.Builder(context, channel).setSmallIcon(R.drawable.ic_archive).setContentTitle(title).setContentText(text)
            .setContentIntent(
                PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            )
}
