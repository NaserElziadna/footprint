package io.github.naserelziadna.footprint

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import io.github.naserelziadna.footprint.core.CheckStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Shows the progress notification while a search runs. The search itself lives in [AppState]. */
class SearchService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observer: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Running search", NotificationManager.IMPORTANCE_LOW),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            appState.stopSearch()
            return START_NOT_STICKY
        }
        // Always required after startForegroundService(), even when the search has already ended.
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        ServiceCompat.startForeground(this, NOTIFICATION, notification(appState.search.value), type)
        observer?.cancel()
        observer = scope.launch {
            appState.search.collect { state ->
                if (!state.running) {
                    ServiceCompat.stopForeground(this@SearchService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    stopSelf()
                } else {
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification(state))
                    delay(1000) // Android drops notifications that update too often
                }
            }
        }
        return START_NOT_STICKY
    }

    /** Android 15+ limits how long a data-sync service may run. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        AppLog.w("Android ended the background time limit")
        appState.stopSearch()
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(state: SearchState) = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle("Searching ${shownName(state.username)}")
        .setContentText("${state.count(CheckStatus.Found)} found · ${state.message}")
        .setProgress(state.total, state.checks, state.total == 0)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setContentIntent(
            PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE),
        )
        .addAction(
            0, "Stop",
            PendingIntent.getService(
                this, 1, Intent(this, SearchService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
            ),
        )
        .build()

    private companion object {
        const val CHANNEL = "search"
        const val NOTIFICATION = 1
        const val ACTION_STOP = "stop"
    }
}
