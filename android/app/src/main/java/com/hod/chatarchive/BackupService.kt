package com.hod.chatarchive

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.IBinder
import android.os.PowerManager
import kotlin.concurrent.thread

/** "Back up now" and restoring: keeps running, with a notification, when the app is closed. */
class BackupService : Service() {
    @Volatile private var stopped = false
    private var started = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(Notify.RUNNING_ID, Notify.running(this, intent?.data != null), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (started) return START_NOT_STICKY
        started = true
        val lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "chatarchive:backup")
        lock.acquire(6 * 60 * 60 * 1000L)
        thread(name = "backup") {
            try {
                val folder = intent?.data
                if (folder != null) RestoreEngine.run(this, folder, intent.getStringExtra("version").orEmpty()) { stopped }
                else BackupEngine.run(this) { stopped }
            } finally {
                if (lock.isHeld) lock.release()
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    /** Android 15 ends this kind of service after six hours a day; the automatic job continues from there. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopped = true
        stopSelf()
    }

    override fun onDestroy() { stopped = true }

    companion object {
        fun restore(context: Context, folder: Uri, version: String) {
            RestoreEngine.result = null
            RestoreEngine.version = version
            context.startForegroundService(Intent(context, BackupService::class.java).setData(folder).putExtra("version", version))
        }

        fun start(context: Context) { context.startForegroundService(Intent(context, BackupService::class.java)) }
    }
}
